package cn.rok.oneline

import android.app.Application
import android.media.AudioManager
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.edit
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
    val serverAddress: String,
    val phase: Phase = Phase.Ready,
    val recordingSeconds: Int = 0,
    val text: PracticeText? = null,
    val isPlaying: Boolean = false,
    val error: String? = null,
    val canRetry: Boolean = false,
    val received: Boolean = false,
)

internal class PracticeViewModel(private val application: Application) : AndroidViewModel(application) {
    private data class Recording(val recorder: MediaRecorder, val file: File, val startedAt: Long)
    private data class Pending(val file: File, val requestId: String)

    private val preferences = application.getSharedPreferences("oneline", Application.MODE_PRIVATE)
    val deviceToken: String get() = preferences.getString("device_token", "").orEmpty()
    private val mutableState = MutableStateFlow(PracticeState(preferences.getString("server", "") ?: ""))
    val state = mutableState.asStateFlow()
    private val connection = MutableStateFlow(ConnectionStatus.Unconfigured)
    val connectionStatus = connection.asStateFlow()
    private var connectionJob: Job? = null
    private val api = PracticeApi()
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

    fun saveConnection(value: String, token: String): Boolean {
        val url = parseServerAddress(value) ?: return false
        val credential = token.trim()
        if ((url.isHttps || credential.isNotEmpty()) &&
            (credential.length < 24 || credential.any { it.code !in 33..126 })
        ) return false
        val address = url.toString().trimEnd('/')
        preferences.edit {
            putString("server", address)
            putString("device_token", credential)
        }
        mutableState.update { it.copy(serverAddress = address) }
        refreshConnection()
        return true
    }

    fun screenStarted() {
        visible = true
        refreshConnection()
    }

    fun refreshConnection() {
        connectionJob?.cancel()
        if (!visible) return
        val address = parseServerAddress(state.value.serverAddress)
        if (address == null) {
            connection.value = ConnectionStatus.Unconfigured
            return
        }
        connection.value = ConnectionStatus.Checking
        connectionJob = viewModelScope.launch {
            while (true) {
                connection.value = api.checkConnection(address)
                delay(15_000)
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
        showError("请在系统设置中允许 OneLine 使用麦克风。")
    }

    @MainThread
    fun startRecording(): Boolean {
        val previous = state.value
        if (!visible || previous.phase == Phase.Processing || currentRecording != null) return false
        if (parseServerAddress(previous.serverAddress) == null) return false

        stopPlayback()
        replyAudio?.delete()
        replyAudio = null
        pending?.file?.delete()
        pending = null
        val file: File
        try {
            file = File.createTempFile("oneline-", ".m4a", application.cacheDir)
        } catch (_: IOException) {
            showError("无法创建录音文件，请重试。")
            return false
        }

        val recorder = try {
            newRecorder()
        } catch (_: RuntimeException) {
            file.delete()
            showError("无法开启麦克风，请检查权限。")
            return false
        }
        try {
            recorder.apply {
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
            recorder.release()
            file.delete()
            showError("无法录音，请检查麦克风权限后重试。")
            return false
        }

        currentRecording = Recording(recorder, file, SystemClock.elapsedRealtime())
        mutableState.update { PracticeState(serverAddress = it.serverAddress, phase = Phase.Recording) }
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
        mutableState.update { PracticeState(serverAddress = it.serverAddress) }
    }

    fun retry() {
        if (state.value.phase != Phase.Error || !state.value.canRetry) return
        val upload = pending ?: return
        submit(upload.copy(requestId = UUID.randomUUID().toString()), SystemClock.elapsedRealtime())
    }

    fun replay() {
        if (state.value.phase != Phase.Result) return
        submittedAt = null
        playReply()
    }

    private fun submit(upload: Pending, pressedAt: Long) {
        pending = upload
        val address = parseServerAddress(state.value.serverAddress)
        if (address == null) {
            showError("请先填写 Mac 的服务地址。", retryable = true)
            return
        }
        mutableState.update { PracticeState(serverAddress = it.serverAddress, phase = Phase.Processing) }
        val credential = deviceToken
        viewModelScope.launch {
            val receipt = launch { awaitReceipt(address, credential, upload.requestId) }
            try {
                val reply = api.practice(address, credential, upload.requestId, upload.file)
                receipt.cancel()
                val wav = File.createTempFile("oneline-", ".wav", application.cacheDir)
                try {
                    wav.writeBytes(reply.audioWav)
                } catch (error: IOException) {
                    wav.delete()
                    throw error
                }
                upload.file.delete()
                pending = null
                replyAudio = wav
                mutableState.update {
                    PracticeState(it.serverAddress, Phase.Result, text = PracticeText(reply.originalText, reply.recommendedText))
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
                receipt.cancel()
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
            PracticeState(it.serverAddress, Phase.Error, error = message, canRetry = retryable)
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
        return try {
            recording.recorder.stop()
            true
        } catch (_: RuntimeException) {
            false
        } finally {
            recording.recorder.release()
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
        mutableState.update { it.copy(error = null) }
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
        player.release()
        replyAudio?.delete()
        pending?.file?.delete()
        super.onCleared()
    }

    private companion object {
        const val TAG = "OneLine"
        const val MAX_SECONDS = 20
        const val MIN_RECORDING_MS = 350
    }
}
