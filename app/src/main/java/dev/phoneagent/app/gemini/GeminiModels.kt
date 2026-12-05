package dev.phoneagent.app.gemini

enum class ChatRole {
    USER,
    ASSISTANT,
    TOOL,
    SYSTEM,
}

data class ToolTraceItem(
    val name: String,
    val backend: String,
    val summary: String,
    val ok: Boolean,
)

data class ChatTurnResult(
    val text: String,
    val toolTraces: List<ToolTraceItem>,
    val modelUsed: String,
)

data class ImageAttachment(
    val bytes: ByteArray,
    val mimeType: String = "image/jpeg",
    val fileName: String = "",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageAttachment) return false
        return mimeType == other.mimeType && fileName == other.fileName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + fileName.hashCode()
        return result
    }
}

data class ChatMessage(
    val role: ChatRole,
    val text: String,
    val image: ImageAttachment? = null,
    val attachments: List<ImageAttachment> = emptyList(),
)

sealed interface LiveVoiceEvent {
    data object Connected : LiveVoiceEvent
    data object SetupComplete : LiveVoiceEvent

    data class AudioOutputChunk(val pcm24kMono: ByteArray) : LiveVoiceEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioOutputChunk) return false
            return pcm24kMono.contentEquals(other.pcm24kMono)
        }

        override fun hashCode(): Int = pcm24kMono.contentHashCode()
    }

    data class InputTranscript(val text: String, val isInterim: Boolean = false) : LiveVoiceEvent
    data class OutputTranscript(val text: String) : LiveVoiceEvent
    data class InteractionStatusChanged(val status: String) : LiveVoiceEvent
    data class ToolActivity(val name: String, val summary: String, val ok: Boolean) : LiveVoiceEvent
    data object Interrupted : LiveVoiceEvent
    data object TurnComplete : LiveVoiceEvent
    data class Error(val message: String) : LiveVoiceEvent
    data class Disconnected(val reason: String) : LiveVoiceEvent
}

class GeminiApiException(
    message: String,
    val statusCode: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

internal fun redactApiKey(text: String?, apiKey: String): String {
    if (text.isNullOrEmpty()) return ""
    val trimmed = apiKey.trim()
    if (trimmed.isEmpty()) return text
    return text.replace(trimmed, "[REDACTED]")
}
