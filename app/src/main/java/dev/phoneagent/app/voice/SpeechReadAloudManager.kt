package dev.phoneagent.app.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class SpeechReadAloudManager(context: Context) {
    private val appContext = context.applicationContext

    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

    @Volatile
    private var ready = false

    @Volatile
    private var tts: TextToSpeech? = null

    private fun ensureInit(onReady: (TextToSpeech) -> Unit) {
        val current = tts
        if (current != null && ready) {
            onReady(current)
            return
        }
        if (current == null) {
            lateinit var engine: TextToSpeech
            engine = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    engine.language = Locale.getDefault()
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _speakingMessageId.value = utteranceId
                        }

                        override fun onDone(utteranceId: String?) {
                            if (_speakingMessageId.value == utteranceId) {
                                _speakingMessageId.value = null
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            if (_speakingMessageId.value == utteranceId) {
                                _speakingMessageId.value = null
                            }
                        }
                    })
                    onReady(engine)
                }
            }
            tts = engine
        }
    }

    fun speak(messageId: String, text: String, speechRate: Float = 1.0f) {
        val clean = sanitizeSpeechText(text)
        if (clean.isEmpty()) return

        if (_speakingMessageId.value == messageId) {
            stop()
            return
        }

        ensureInit { engine ->
            engine.setSpeechRate(speechRate.coerceIn(0.6f, 2.0f))
            _speakingMessageId.value = messageId
            engine.speak(clean.take(3900), TextToSpeech.QUEUE_FLUSH, null, messageId)
        }
    }

    fun enqueueAnnouncement(
        text: String,
        respectCallState: Boolean = true,
        speechRate: Float = 1.0f,
    ) {
        val clean = sanitizeSpeechText(text)
        if (clean.isEmpty()) return

        if (respectCallState) {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val mode = audioManager?.mode
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
                return
            }
        }

        val utteranceId = "announce_${System.currentTimeMillis()}"
        ensureInit { engine ->
            engine.setSpeechRate(speechRate.coerceIn(0.6f, 2.0f))
            engine.speak(clean.take(3900), TextToSpeech.QUEUE_ADD, null, utteranceId)
        }
    }

    fun isHeadphonesOrBluetoothConnected(): Boolean =
        isHeadphonesOrBluetoothConnected(appContext)

    private fun sanitizeSpeechText(text: String): String = text
        .replace(Regex("""```[\s\S]*?```"""), " code block ")
        .replace(Regex("""[*_`#>\[\]()]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    fun stop() {
        _speakingMessageId.value = null
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    companion object {
        fun isHeadphonesOrBluetoothConnected(context: Context): Boolean {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            return outputs.any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> true
                    else -> false
                }
            }
        }
    }
}
