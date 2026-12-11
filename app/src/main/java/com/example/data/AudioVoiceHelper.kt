package com.example.data

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

object AudioVoiceHelper {

    private const val TAG = "AudioVoiceHelper"

    private var mediaRecorder: MediaRecorder? = null
    private var currentRecordingFile: File? = null

    private var mediaPlayer: MediaPlayer? = null
    private val _playingMessageId = MutableStateFlow<String?>(null)
    val playingMessageId: StateFlow<String?> = _playingMessageId.asStateFlow()

    fun startRecording(context: Context): Boolean {
        stopRecording(discard = true)
        return try {
            val audioDir = File(context.filesDir, "voice_notes").apply {
                if (!exists()) mkdirs()
            }
            val outFile = File(audioDir, "voice_${UUID.randomUUID()}.m4a")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16000)
                setAudioEncodingBitRate(64000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            mediaRecorder = recorder
            currentRecordingFile = outFile
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording: ${e.message}", e)
            currentRecordingFile = null
            false
        }
    }

    fun stopRecording(discard: Boolean = false): String? {
        val recorder = mediaRecorder ?: return null
        mediaRecorder = null
        val file = currentRecordingFile
        currentRecordingFile = null

        return try {
            recorder.stop()
            recorder.release()
            if (discard) {
                file?.delete()
                null
            } else {
                file?.takeIf { it.exists() && it.length() > 0 }?.absolutePath
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping recorder: ${e.message}")
            try {
                recorder.release()
            } catch (_: Exception) {}
            file?.delete()
            null
        }
    }

    fun togglePlayback(messageId: String, filePath: String?) {
        if (filePath.isNullOrBlank()) return
        if (_playingMessageId.value == messageId) {
            stopPlayback()
            return
        }
        stopPlayback()
        try {
            val file = File(filePath)
            if (!file.exists()) return
            val player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener {
                    stopPlayback()
                }
                start()
            }
            mediaPlayer = player
            _playingMessageId.value = messageId
        } catch (e: Exception) {
            Log.e(TAG, "Failed playing voice note: ${e.message}", e)
            stopPlayback()
        }
    }

    fun stopPlayback() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
        _playingMessageId.value = null
    }
}
