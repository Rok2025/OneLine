package cn.rok.oneline.standalone

import android.app.Application
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl

internal enum class Phase { Ready, Recording, Processing, Result, Error }

internal data class PracticeText(val original: String, val recommended: String) {
    val isAlreadyNatural: Boolean
        get() = comparableWords(original) == comparableWords(recommended)
}

private fun comparableWords(text: String): String = text.lowercase(Locale.ROOT)
    .replace('’', '\'')
    .replace(Regex("[^\\p{L}\\p{N}']+"), " ")
    .trim()

internal data class PracticeState(
    val mode: Mode?,
    val phase: Phase = Phase.Ready,
    val recordingSeconds: Int = 0,
    val text: PracticeText? = null,
    val isPlaying: Boolean = false,
    val error: String? = null,
    val canRetry: Boolean = false,
    val received: Boolean = false,
    val probeError: String? = null,
)

internal class PracticeViewModel(private val application: Application) : AndroidViewModel(application) {
    private data class Recording(val recorder: MediaRecorder?, val pcm: PcmRecorder?, val file: File, val startedAt: Long)
    private data class Pending(val file: File, val requestId: String)

    val profiles = Profiles(application)
    private var active = runCatching { profiles.load(profiles.selected) }.getOrNull()
    private val mutableState = MutableStateFlow(PracticeState(active?.mode))
    private val history = History(application)
    suspend fun recent() = withContext(Dispatchers.IO) { history.recent() }
    val state = mutableState.asStateFlow()
    private val connection = MutableStateFlow(ConnectionStatus.Unconfigured)
    val connectionStatus = connection.asStateFlow()
    private var connectionJob: Job? = null
    private val api = PracticeApi()
    private val realtime = RealtimeClient()
    private val access = RealtimeAccess(api::fetchSecret)
    private val player = ExoPlayer.Builder(application).build().apply {
        setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
            true,
        )
        addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                mutableState.update { it.copy(isPlaying = isPlaying) }
                val startedAt = submittedAt
                if (isPlaying && startedAt != null) {
                    Log.i(TAG, "practice request=$playbackRequest playback_start_ms=${SystemClock.elapsedRealtime() - startedAt}")
                    submittedAt = null
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                submittedAt = null
                mutableState.update { it.copy(isPlaying = false, error = "播放失败，可以点重听。") }
            }
        })
    }
    private var currentRecording: Recording? = null
    private var timer: Job? = null
    private var pending: Pending? = null
    private var replyAudio: File? = null
    private var visible = false
    private var submittedAt: Long? = null
    private var playbackRequest: String? = null

    fun saveConnection(mode: Mode, address: String, secret: String): String? {
        val saved = profiles.address(mode)
        val reuse = secret.isBlank() && profiles.saved(mode) && saved == address.trim().trimEnd('/')
        val profile = try {
            if (reuse) profiles.load(mode) else Profile.parse(mode, address, secret)
        } catch (_: Exception) {
            return "无法读取原凭证，请重新输入。"
        } ?: return when (mode) {
            Mode.Direct -> "请输入有效的 OpenAI API Key。"
            Mode.Token -> "请输入 HTTPS 站点地址及至少 24 位设备授权码。"
            Mode.Mac -> "请检查 Mac 地址和设备令牌，HTTPS 需要至少 24 位令牌。"
        }
        try {
            profiles.save(profile)
        } catch (_: Exception) {
            return "无法加密保存凭证，请检查设备安全设置。"
        }
        changeProfile(profile)
        return null
    }

    fun forget(mode: Mode) {
        profiles.clear(mode)
        if (active?.mode == mode) changeProfile(null)
    }

    private fun changeProfile(profile: Profile?) {
        connectionJob?.cancel()
        access.clear()
        active = profile
        stopPlayback()
        replyAudio?.delete()
        replyAudio = null
        pending?.file?.delete()
        pending = null
        mutableState.value = PracticeState(profile?.mode)
        refreshConnection()
    }

    fun screenStarted() {
        visible = true
        refreshConnection()
    }

    fun refreshConnection(test: Boolean = false) {
        connectionJob?.cancel()
        val profile = active
        if (!visible || profile == null) {
            connection.value = ConnectionStatus.Unconfigured
            return
        }
        if (profile.mode != Mode.Mac && !test) {
            connection.value = ConnectionStatus.Configured
            return
        }
        mutableState.update { it.copy(probeError = null) }
        connection.value = ConnectionStatus.Checking
        connectionJob = viewModelScope.launch {
            if (profile.mode == Mode.Mac) {
                while (true) {
                    connection.value = api.checkConnection(requireNotNull(profile.address))
                    delay(15_000)
                }
            }
            try {
                access.use(profile) { realtime.run(it, null) }
                connection.value = ConnectionStatus.Reachable
            } catch (error: PracticeFailure) {
                connection.value = ConnectionStatus.Unreachable
                mutableState.update { it.copy(probeError = error.userMessage) }
            } catch (_: IOException) {
                connection.value = ConnectionStatus.Unreachable
            }
        }
    }

    fun screenStopped() {
        visible = false
        connectionJob?.cancel()
        cancelRecording()
        submittedAt = null
        stopPlayback()
    }

    fun reportPermissionDenied() {
        showError("请在系统设置中允许 ${application.getString(R.string.app_name)} 使用麦克风。")
    }

    @MainThread
    fun startRecording(): Boolean {
        val previous = state.value
        if (!visible || previous.phase == Phase.Processing || currentRecording != null) return false
        val profile = active ?: return false
        if (profile.mode != Mode.Mac) refreshConnection()

        stopPlayback()
        replyAudio?.delete()
        replyAudio = null
        pending?.file?.delete()
        pending = null
        val file: File
        try {
            val suffix = if (profile.mode == Mode.Mac) ".m4a" else ".pcm"
            file = File.createTempFile("oneline-", suffix, application.cacheDir)
        } catch (_: IOException) {
            showError("无法创建录音文件，请重试。")
            return false
        }

        val recorder = try {
            if (profile.mode == Mode.Mac) newRecorder() else null
        } catch (_: RuntimeException) {
            file.delete()
            showError("无法开启麦克风，请检查权限。")
            return false
        }
        val pcm = if (recorder == null) PcmRecorder(file) else null
        try {
            pcm?.start()
            recorder?.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(64_000)
                setOutputFile(file.absolutePath)
                setOnErrorListener { source, _, _ ->
                    if (currentRecording?.recorder === source) {
                        cancelRecording()
                        showError("录音中断，请重新录一句。")
                    }
                }
                prepare()
                start()
            }
        } catch (_: Exception) {
            recorder?.release()
            file.delete()
            showError("无法录音，请检查麦克风权限和设备采样率。")
            return false
        }

        currentRecording = Recording(recorder, pcm, file, SystemClock.elapsedRealtime())
        mutableState.update { PracticeState(it.mode, phase = Phase.Recording) }
        timer = viewModelScope.launch {
            repeat(MAX_SECONDS) { second ->
                delay(1_000)
                mutableState.update { it.copy(recordingSeconds = second + 1) }
            }
            finishRecording()
        }
        return true
    }

    @MainThread
    fun finishRecording() {
        val releasedAt = SystemClock.elapsedRealtime()
        val recording = takeRecording() ?: return
        val recorded = releaseRecording(recording)
        if (!recorded || releasedAt - recording.startedAt < MIN_RECORDING_MS || recording.file.length() == 0L) {
            recording.file.delete()
            showError("录音太短，请按住说完一句再松手。")
            return
        }
        val upload = Pending(recording.file, UUID.randomUUID().toString())
        pending = upload
        submit(upload, releasedAt)
    }

    @MainThread
    fun cancelRecording() {
        val recording = takeRecording() ?: return
        releaseRecording(recording)
        recording.file.delete()
        mutableState.update { PracticeState(it.mode) }
    }

    fun retry() {
        if (state.value.phase != Phase.Error || !state.value.canRetry) return
        val upload = pending ?: return
        if (active?.mode != Mode.Mac) refreshConnection()
        submit(upload.copy(requestId = UUID.randomUUID().toString()), SystemClock.elapsedRealtime())
    }

    fun replay() {
        if (state.value.phase != Phase.Result) return
        submittedAt = null
        playReply()
    }

    private fun submit(upload: Pending, pressedAt: Long) {
        pending = upload
        val profile = active ?: return
        mutableState.value = PracticeState(profile.mode, Phase.Processing)
        viewModelScope.launch {
            val receipt = if (profile.mode == Mode.Mac) {
                launch { awaitReceipt(requireNotNull(profile.address), profile.secret, upload.requestId) }
            } else null
            try {
                val reply = when (profile.mode) {
                    Mode.Mac -> api.practice(requireNotNull(profile.address), profile.secret, upload.requestId, upload.file)
                    Mode.Direct, Mode.Token -> {
                        val pcm = withContext(Dispatchers.IO) { upload.file.readBytes() }
                        val response = access.use(profile) { realtime.run(it, pcm) }
                        connection.value = ConnectionStatus.Reachable
                        requireNotNull(response)
                    }
                }
                receipt?.cancel()
                val wav = File.createTempFile("oneline-", ".wav", application.cacheDir)
                try {
                    wav.writeBytes(reply.audioWav)
                } catch (error: IOException) {
                    wav.delete()
                    throw error
                }
                val saved = withContext(Dispatchers.IO) {
                    runCatching { history.save(upload.requestId, reply) }.isSuccess
                }
                upload.file.delete()
                pending = null
                replyAudio = wav
                mutableState.update {
                    PracticeState(it.mode, Phase.Result, text = PracticeText(reply.originalText, reply.recommendedText),
                        error = if (saved) null else "未能保存本机练习记录。")
                }
                if (visible) {
                    submittedAt = pressedAt
                    playbackRequest = upload.requestId
                    playReply()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: PracticeFailure) {
                if (!error.retryable) {
                    upload.file.delete()
                    pending = null
                }
                showError(error.userMessage, retryable = error.retryable)
            } catch (_: IOException) {
                showError("连接或缓存音频时出错，请重试。", retryable = true)
            } finally {
                receipt?.cancel()
            }
        }
    }

    private suspend fun awaitReceipt(address: HttpUrl, credential: String, requestId: String) {
        while (true) {
            delay(650)
            val received = try {
                api.receipt(address, credential, requestId)
            } catch (_: PracticeFailure) {
                false
            } catch (_: IOException) {
                false
            }
            when (received) {
                null -> return
                false -> continue
                true -> break
            }
        }
        if (state.value.phase != Phase.Processing) return
        mutableState.update { it.copy(received = true) }
        Log.i(TAG, "practice request=$requestId receipt_confirmed")
        if (!visible) return
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 22) }.getOrNull() ?: return
        try {
            if (runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 100) }.getOrDefault(false)) delay(150)
        } finally {
            tone.release()
        }
    }

    private fun showError(message: String, retryable: Boolean = false) {
        mutableState.update {
            PracticeState(it.mode, Phase.Error, error = message, canRetry = retryable)
        }
    }

    private fun takeRecording(): Recording? {
        val recording = currentRecording ?: return null
        currentRecording = null
        timer?.cancel()
        timer = null
        return recording
    }

    private fun releaseRecording(recording: Recording): Boolean {
        recording.pcm?.let { return it.stop() }
        val recorder = requireNotNull(recording.recorder)
        return try {
            recorder.stop()
            true
        } catch (_: RuntimeException) {
            false
        } finally {
            recorder.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun newRecorder() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(application)
    } else {
        MediaRecorder()
    }

    private fun playReply() {
        val file = replyAudio ?: return
        player.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file)))
        player.prepare()
        player.play()
    }

    private fun stopPlayback() {
        player.stop()
        player.clearMediaItems()
    }

    override fun onCleared() {
        cancelRecording()
        access.clear()
        history.close()
        player.release()
        replyAudio?.delete()
        pending?.file?.delete()
        super.onCleared()
    }

    private companion object {
        const val TAG = "OneLineStandalone"
        const val MAX_SECONDS = 20
        const val MIN_RECORDING_MS = 350
    }
}
