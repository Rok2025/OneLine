package cn.rok.oneline.standalone

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.IOException
import java.util.concurrent.FutureTask

// Permission is checked by MainActivity before recording. Only the relay needs an AAC/M4A file.
internal class PcmRecorder(private val file: File) {
    @Volatile private var stopping = false
    private lateinit var recorder: AudioRecord
    private val capture = FutureTask {
        val buffer = ByteArray(4800)
        var written = 0
        file.outputStream().use { output ->
            while (!stopping && written < MAX_PCM) {
                val n = recorder.read(buffer, 0, minOf(buffer.size, MAX_PCM - written))
                if (n <= 0) {
                    if (stopping) break
                    throw IOException("AudioRecord stopped")
                }
                output.write(buffer, 0, n)
                written += n
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channel, encoding)
        check(minimum > 0)
        recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, channel, encoding, maxOf(19200, minimum * 2))
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            Thread(capture, "OneLine-PCM").start()
        } catch (error: RuntimeException) {
            recorder.release()
            throw error
        }
    }

    fun stop(): Boolean {
        stopping = true
        return try {
            recorder.stop()
            capture.get(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            file.length() >= SAMPLE_RATE / 5
        } catch (_: Exception) {
            false
        } finally {
            recorder.release()
        }
    }
}
