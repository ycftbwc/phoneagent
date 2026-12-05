package dev.phoneagent.app.data

import android.content.Context
import dev.phoneagent.app.gemini.ChatRole
import dev.phoneagent.app.gemini.ToolTraceItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class SavedToolTrace(
    val name: String,
    val backend: String,
    val summary: String,
    val ok: Boolean,
) {
    fun toTraceItem(): ToolTraceItem = ToolTraceItem(name = name, backend = backend, summary = summary, ok = ok)

    companion object {
        fun fromTraceItem(item: ToolTraceItem): SavedToolTrace =
            SavedToolTrace(name = item.name, backend = item.backend, summary = item.summary, ok = item.ok)
    }
}

@Serializable
data class SavedChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String,
    val modelUsed: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
    val traces: List<SavedToolTrace> = emptyList(),
    val hasAttachment: Boolean = false,
    val attachmentLabel: String? = null,
)

@Serializable
data class ChatSessionRecord(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val source: String = "chat",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val messages: List<SavedChatMessage> = emptyList(),
)

@Serializable
private data class ChatHistorySnapshot(
    val activeSessionId: String? = null,
    val sessions: List<ChatSessionRecord> = emptyList(),
)

class ChatHistoryStore(context: Context? = null) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val file: File? = context?.let { File(it.filesDir, HISTORY_FILE) }

    private val _sessions = MutableStateFlow<List<ChatSessionRecord>>(emptyList())
    val sessions: StateFlow<List<ChatSessionRecord>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    init {
        val loaded = loadFromDisk()
        _sessions.value = loaded.sessions.sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)
        _activeSessionId.value = loaded.activeSessionId
            ?.takeIf { id -> _sessions.value.any { it.id == id } }
            ?: _sessions.value.firstOrNull()?.id
    }

    @Synchronized
    fun activeSession(): ChatSessionRecord? {
        val id = _activeSessionId.value ?: return null
        return _sessions.value.firstOrNull { it.id == id }
    }

    @Synchronized
    fun createNewSession(title: String = "New chat", source: String = "chat"): ChatSessionRecord {
        val record = ChatSessionRecord(
            title = title.trim().ifBlank { "New chat" },
            source = source,
            updatedAtMs = System.currentTimeMillis(),
        )
        _sessions.value = (listOf(record) + _sessions.value).take(MAX_SESSIONS)
        _activeSessionId.value = record.id
        persistAsync()
        return record
    }

    @Synchronized
    fun selectSession(sessionId: String): ChatSessionRecord? {
        val found = _sessions.value.firstOrNull { it.id == sessionId } ?: return null
        _activeSessionId.value = found.id
        persistAsync()
        return found
    }

    @Synchronized
    fun saveActiveMessages(messages: List<SavedChatMessage>, source: String = "chat") {
        val currentId = _activeSessionId.value ?: createNewSession(
            title = inferTitle(messages),
            source = source,
        ).id
        val existing = _sessions.value.firstOrNull { it.id == currentId }
        val newTitle = if (existing == null || existing.title == "New chat" || existing.title == "Voice Live") {
            inferTitle(messages).ifBlank { existing?.title ?: "New chat" }
        } else {
            existing.title
        }
        val updatedRecord = ChatSessionRecord(
            id = currentId,
            title = newTitle,
            source = existing?.source ?: source,
            updatedAtMs = System.currentTimeMillis(),
            messages = messages.takeLast(MAX_MESSAGES_PER_SESSION),
        )
        val remaining = _sessions.value.filterNot { it.id == currentId }
        _sessions.value = (listOf(updatedRecord) + remaining).sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)
        persistAsync()
    }

    @Synchronized
    fun appendToSessionOrNew(
        newMessages: List<SavedChatMessage>,
        source: String = "voice",
        defaultTitle: String = "Voice Live",
    ) {
        if (newMessages.isEmpty()) return
        val current = activeSession()
        if (current == null || current.messages.isEmpty()) {
            val created = createNewSession(title = inferTitle(newMessages).ifBlank { defaultTitle }, source = source)
            saveActiveMessages(newMessages, source = source)
            _activeSessionId.value = created.id
        } else {
            saveActiveMessages(current.messages + newMessages, source = current.source)
        }
    }

    @Synchronized
    fun deleteSession(sessionId: String): Boolean {
        val before = _sessions.value
        val after = before.filterNot { it.id == sessionId }
        if (after.size == before.size) return false
        _sessions.value = after
        if (_activeSessionId.value == sessionId) {
            _activeSessionId.value = after.firstOrNull()?.id
        }
        persistAsync()
        return true
    }

    @Synchronized
    fun searchChats(query: String, limit: Int = 10): List<Pair<ChatSessionRecord, SavedChatMessage>> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        val hits = mutableListOf<Pair<ChatSessionRecord, SavedChatMessage>>()
        for (session in _sessions.value) {
            for (msg in session.messages.asReversed()) {
                if (msg.text.lowercase().contains(needle) || session.title.lowercase().contains(needle)) {
                    hits += session to msg
                    if (hits.size >= limit) return hits
                }
            }
        }
        return hits
    }

    private fun inferTitle(messages: List<SavedChatMessage>): String {
        val firstUser = messages.firstOrNull { it.role == ChatRole.USER && it.text.isNotBlank() }?.text
            ?: return "New chat"
        return firstUser.trim().replace("\n", " ").take(46)
    }

    private fun loadFromDisk(): ChatHistorySnapshot {
        val f = file ?: return ChatHistorySnapshot()
        if (!f.exists()) return ChatHistorySnapshot()
        return runCatching {
            json.decodeFromString<ChatHistorySnapshot>(f.readText(Charsets.UTF_8))
        }.getOrDefault(ChatHistorySnapshot())
    }

    private fun persistAsync() {
        val f = file ?: return
        val snap = ChatHistorySnapshot(
            activeSessionId = _activeSessionId.value,
            sessions = _sessions.value,
        )
        ioScope.launch {
            runCatching {
                val parent = f.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val tmp = File(parent, "${f.name}.tmp")
                tmp.writeText(json.encodeToString(snap), Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    f.writeText(json.encodeToString(snap), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private companion object {
        const val HISTORY_FILE = "chat_history.json"
        const val MAX_SESSIONS = 40
        const val MAX_MESSAGES_PER_SESSION = 120
    }
}
