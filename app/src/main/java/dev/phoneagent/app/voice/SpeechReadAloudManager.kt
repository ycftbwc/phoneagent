package dev.phoneagent.app.voice

import android.content.Context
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
        val clean = text
            .replace(Regex("""```[\s\S]*?```"""), " code block ")
            .replace(Regex("""[*_`#>\[\]()]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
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
}
