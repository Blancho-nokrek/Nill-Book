package com.example.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

object OnlineVoiceCallEngine {
    private const val TAG = "OnlineVoiceCallEngine"
    private const val SAMPLE_RATE = 8000
    private const val CHUNK_SAMPLES = 2400 // 300ms @ 8kHz (~3.2 KB Base64)

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var toneJob: Job? = null
    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var activeRingtone: Ringtone? = null
    private var audioTrack: AudioTrack? = null
    private var incomingAudioQueue: Channel<ByteArray>? = null

    @Volatile
    private var isMutedState: Boolean = false

    fun setMuted(muted: Boolean) {
        isMutedState = muted
    }

    fun startRingbackTone() {
        stopTones()
        toneJob = engineScope.launch {
            var generator: ToneGenerator? = null
            try {
                generator = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 65)
                while (isActive) {
                    generator.startTone(ToneGenerator.TONE_SUP_RINGTONE, 1400)
                    delay(3200L)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Ringback tone unavailable: ${e.message}")
            } finally {
                try {
                    generator?.stopTone()
                    generator?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun startIncomingRingtone(context: Context) {
        stopTones()
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val rt = RingtoneManager.getRingtone(context.applicationContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                rt?.isLooping = true
            }
            rt?.play()
            activeRingtone = rt
        } catch (e: Exception) {
            Log.w(TAG, "Incoming ringtone failed: ${e.message}")
        }
    }

    fun playDisconnectTone() {
        stopTones()
        engineScope.launch {
            var gen: ToneGenerator? = null
            try {
                gen = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70)
                gen.startTone(ToneGenerator.TONE_PROP_BEEP2, 350)
                delay(420L)
            } catch (_: Exception) {
            } finally {
                try {
                    gen?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun stopTones() {
        toneJob?.cancel()
        toneJob = null
        try {
            activeRingtone?.stop()
        } catch (_: Exception) {
        }
        activeRingtone = null
    }

    fun setSpeakerphone(context: Context, speakerOn: Boolean) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetType = if (speakerOn) {
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                val device = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
                if (device != null) {
                    am.setCommunicationDevice(device)
                    return
                }
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = speakerOn
        } catch (e: Exception) {
            Log.w(TAG, "Failed setting speakerphone: ${e.message}")
        }
    }

    fun startAudioStream(
        context: Context,
        speakerOn: Boolean,
        muted: Boolean,
        onEncodedChunk: (seq: Int, audioBase64: String) -> Unit
    ) {
        stopAudioStream(context)
        stopTones()
        isMutedState = muted

        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.mode = AudioManager.MODE_IN_COMMUNICATION
            setSpeakerphone(context, speakerOn)
        } catch (_: Exception) {
        }

        val queue = Channel<ByteArray>(capacity = 32)
        incomingAudioQueue = queue

        // Playback loop
        val minPlayBytes = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_SAMPLES * 2)

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minPlayBytes * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { it.play() }
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack init failed: ${e.message}")
            null
        }
        audioTrack = track

        playbackJob = engineScope.launch {
            val pcmOut = ShortArray(CHUNK_SAMPLES)
            try {
                for (encodedBytes in queue) {
                    val t = audioTrack ?: break
                    val len = encodedBytes.size
                    val out = if (len == pcmOut.size) pcmOut else ShortArray(len)
                    for (i in 0 until len) {
                        out[i] = muLawToLinear(encodedBytes[i])
                    }
                    t.write(out, 0, len)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Playback stopped: ${e.message}")
            }
        }

        // Mic capture loop (if RECORD_AUDIO granted)
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            Log.w(TAG, "RECORD_AUDIO not granted — playing remote voice only")
            return
        }

        captureJob = engineScope.launch {
            val minRecBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CHUNK_SAMPLES * 2)

            var recorder: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                @Suppress("MissingPermission")
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minRecBytes * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    return@launch
                }
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                }
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                }
                recorder.startRecording()

                val pcmBuf = ShortArray(CHUNK_SAMPLES)
                val muLawBuf = ByteArray(CHUNK_SAMPLES)
                var seq = 0

                while (isActive) {
                    var filled = 0
                    while (filled < CHUNK_SAMPLES && isActive) {
                        val read = recorder.read(pcmBuf, filled, CHUNK_SAMPLES - filled)
                        if (read <= 0) break
                        filled += read
                    }
                    if (!isActive || filled <= 0) break

                    if (isMutedState) {
                        continue
                    }

                    // Send frame if there is speech or every 4th packet as gentle silence keepalive
                    var peak = 0
                    for (i in 0 until filled) {
                        val v = abs(pcmBuf[i].toInt())
                        if (v > peak) peak = v
                        muLawBuf[i] = linearToMuLaw(pcmBuf[i])
                    }
                    if (peak > 140 || seq % 4 == 0) {
                        val b64 = Base64.encodeToString(muLawBuf, 0, filled, Base64.NO_WRAP)
                        onEncodedChunk(seq++, b64)
                    } else {
                        seq++
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord capture error: ${e.message}")
            } finally {
                try {
                    aec?.release()
                    ns?.release()
                    recorder?.stop()
                    recorder?.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun playRemoteChunk(audioBase64: String) {
        if (audioBase64.isBlank()) return
        try {
            val bytes = Base64.decode(audioBase64, Base64.DEFAULT)
            if (bytes.isNotEmpty()) {
                incomingAudioQueue?.trySend(bytes)
            }
        } catch (_: Exception) {
        }
    }

    fun stopAudioStream(context: Context? = null) {
        captureJob?.cancel()
        captureJob = null
        playbackJob?.cancel()
        playbackJob = null
        incomingAudioQueue?.close()
        incomingAudioQueue = null
        try {
            audioTrack?.stop()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
        if (context != null) {
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    am?.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    am?.isSpeakerphoneOn = false
                }
                am?.mode = AudioManager.MODE_NORMAL
            } catch (_: Exception) {
            }
        }
    }

    fun stopAll(context: Context? = null) {
        stopTones()
        stopAudioStream(context)
    }

    // Standard ITU-T G.711 mu-law PCM16 <-> 8-bit codec
    private fun linearToMuLaw(sample: Short): Byte {
        val bias = 0x84
        val clip = 32635
        var pcm = sample.toInt()
        val sign = (pcm shr 8) and 0x80
        if (sign != 0) pcm = -pcm
        if (pcm > clip) pcm = clip
        pcm += bias

        var exponent = 7
        var expMask = 0x4000
        while ((pcm and expMask) == 0 && exponent > 0) {
            exponent--
            expMask = expMask shr 1
        }
        val mantissa = (pcm shr (exponent + 3)) and 0x0F
        val muLaw = (sign or (exponent shl 4) or mantissa).inv()
        return muLaw.toByte()
    }

    private fun muLawToLinear(muLawByte: Byte): Short {
        val u = muLawByte.toInt().inv() and 0xFF
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        var sample = ((mantissa shl 3) + 0x84) shl exponent
        sample -= 0x84
        return (if (sign != 0) -sample else sample).toShort()
    }
}
