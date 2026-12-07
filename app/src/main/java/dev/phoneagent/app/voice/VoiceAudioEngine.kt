package dev.phoneagent.app.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import dev.phoneagent.app.data.VoiceInputMode
import dev.phoneagent.app.data.VoiceOutputRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Bidirectional 16 kHz PCM capture + 24 kHz PCM playback engine for Gemini Live.
 * Includes hardware AEC/NS, commuter bus/metro RMS VAD gating, PTT, and barge-in flush.
 */
class VoiceAudioEngine(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private val pttPressed = AtomicBoolean(false)

    @Volatile
    private var inputMode: VoiceInputMode = VoiceInputMode.HANDS_FREE

    @Volatile
    private var outputRoute: VoiceOutputRoute = VoiceOutputRoute.AUTO

    @Volatile
    private var busNoiseGuard: Boolean = true

    @Volatile
    private var vadHangoverMs: Long = VAD_HANGOVER_MS

    private var captureJob: Job? = null
    private var playbackJob: Job? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    private val playbackQueue = ConcurrentLinkedQueue<ByteArray>()

    @Volatile
    private var lastSpeechMs = 0L

    fun updateOptions(
        inputMode: VoiceInputMode,
        outputRoute: VoiceOutputRoute,
        busNoiseGuard: Boolean,
        vadHangoverMs: Long = VAD_HANGOVER_MS,
    ) {
        val routeChanged = this.outputRoute != outputRoute
        this.inputMode = inputMode
        this.outputRoute = outputRoute
        this.busNoiseGuard = busNoiseGuard
        this.vadHangoverMs = vadHangoverMs.coerceIn(450L, 3500L)
        if (running.get() && routeChanged) {
            applyAudioRouting(outputRoute)
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted.set(isMuted)
    }

    fun setPushToTalkPressed(pressed: Boolean) {
        pttPressed.set(pressed)
    }

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        onInputChunk: (ByteArray) -> Unit,
        onMicLevel: (Float) -> Unit = {},
    ) {
        if (!running.compareAndSet(false, true)) return
        applyAudioRouting(outputRoute)

        val minInBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(INPUT_CHUNK_BYTES * 4)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minInBuf,
        )
        audioRecord = record

        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = runCatching {
                NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        val track = buildAudioTrack(outputRoute)
        audioTrack = track

        record.startRecording()
        track.play()

        captureJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(INPUT_CHUNK_BYTES)
            while (isActive && running.get()) {
                val read = record.read(buf, 0, buf.size)
                if (read <= 0) continue
                val chunk = buf.copyOf(read)
                val rms = computePcmRms(chunk)
                onMicLevel((rms / 8000f).coerceIn(0f, 1f))

                if (muted.get()) continue
                val shouldSend = when (inputMode) {
                    VoiceInputMode.PUSH_TO_TALK -> pttPressed.get()
                    VoiceInputMode.HANDS_FREE -> {
                        if (!busNoiseGuard) {
                            true
                        } else {
                            val now = System.currentTimeMillis()
                            if (rms >= BUS_VAD_RMS_THRESHOLD) {
                                lastSpeechMs = now
                                true
                            } else {
                                (now - lastSpeechMs) <= vadHangoverMs
                            }
                        }
                    }
                }
                if (shouldSend) {
                    onInputChunk(chunk)
                }
            }
        }

        playbackJob = scope.launch(Dispatchers.IO) {
            while (isActive && running.get()) {
                val chunk = playbackQueue.poll()
                if (chunk == null) {
                    Thread.sleep(10)
                    continue
                }
                val safe = applySoftLimiter(chunk)
                audioTrack?.write(safe, 0, safe.size, AudioTrack.WRITE_BLOCKING)
            }
        }
    }

    fun enqueuePlayback(pcm24kMono: ByteArray) {
        if (!running.get() || pcm24kMono.isEmpty()) return
        if (playbackQueue.size > MAX_PLAYBACK_CHUNKS) {
            playbackQueue.poll()
        }
        playbackQueue.offer(pcm24kMono)
    }

    fun flushOutput() {
        playbackQueue.clear()
        runCatching {
            audioTrack?.let { track ->
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        captureJob?.cancel()
        playbackJob?.cancel()
        captureJob = null
        playbackJob = null
        playbackQueue.clear()

        runCatching { aec?.release() }
        runCatching { ns?.release() }
        aec = null
        ns = null

        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null

        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null

        runCatching {
            audioManager.mode = AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
        }
    }

    private fun buildAudioTrack(route: VoiceOutputRoute): AudioTrack {
        val minOutBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(OUTPUT_SAMPLE_RATE / 5 * 2)

        val usage = when (route) {
            VoiceOutputRoute.SPEAKER -> AudioAttributes.USAGE_MEDIA
            VoiceOutputRoute.AUTO -> AudioAttributes.USAGE_VOICE_COMMUNICATION
        }
        val contentType = AudioAttributes.CONTENT_TYPE_SPEECH

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(contentType)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minOutBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun applyAudioRouting(route: VoiceOutputRoute) {
        runCatching {
            when (route) {
                VoiceOutputRoute.SPEAKER -> {
                    audioManager.mode = AudioManager.MODE_NORMAL
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = true
                }
                VoiceOutputRoute.AUTO -> {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = false
                }
            }
        }
    }

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val INPUT_CHUNK_BYTES = 3200 // 100 ms @ 16 kHz mono s16le
        private const val BUS_VAD_RMS_THRESHOLD = 420f
        private const val VAD_HANGOVER_MS = 550L
        private const val MAX_PLAYBACK_CHUNKS = 2400

        fun computePcmRms(pcm: ByteArray): Float {
            val samples = pcm.size / 2
            if (samples <= 0) return 0f
            var sumSq = 0.0
            var idx = 0
            while (idx + 1 < pcm.size) {
                val sample = ((pcm[idx].toInt() and 0xFF) or (pcm[idx + 1].toInt() shl 8)).toShort().toInt()
                sumSq += sample.toDouble() * sample.toDouble()
                idx += 2
            }
            return sqrt(sumSq / samples).toFloat()
        }

        private fun applySoftLimiter(pcm: ByteArray): ByteArray {
            val out = pcm.copyOf()
            val threshold = 0.85
            val knee = 0.14
            val scale = 32767.0
            var idx = 0
            while (idx + 1 < out.size) {
                val sample = ((out[idx].toInt() and 0xFF) or (out[idx + 1].toInt() shl 8)).toShort().toInt()
                val x = sample / scale
                val ax = abs(x)
                if (ax > threshold) {
                    val limited = (if (x >= 0) 1.0 else -1.0) * (threshold + knee * tanh((ax - threshold) / knee))
                    val clamped = (limited * scale).roundToInt().coerceIn(-32767, 32767)
                    out[idx] = (clamped and 0xFF).toByte()
                    out[idx + 1] = ((clamped shr 8) and 0xFF).toByte()
                }
                idx += 2
            }
            return out
        }
    }
}
