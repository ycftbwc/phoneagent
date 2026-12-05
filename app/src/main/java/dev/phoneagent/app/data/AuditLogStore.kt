package dev.phoneagent.app.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
enum class AuditOutcome {
    ALLOWED,
    DENIED_BY_USER,
    BLOCKED_POLICY,
    FAILED,
}

@Serializable
data class AuditEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val actionName: String,
    val detail: String,
    val backend: String,
    val riskLevel: String,
    val outcome: AuditOutcome,
    val resultSummary: String,
)

class AuditLogStore(
    context: Context? = null,
    private val maxEntries: Int = 250,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(1)
    )

    private val storageFile: File? = context?.let { File(it.filesDir, AUDIT_FILE_NAME) }

    private val _entries = MutableStateFlow(loadFromDisk())
    val entries: StateFlow<List<AuditEntry>> = _entries.asStateFlow()

    fun record(entry: AuditEntry) {
        var snapshot: List<AuditEntry> = emptyList()
        _entries.update { current ->
            snapshot = (listOf(entry) + current).take(maxEntries)
            snapshot
        }
        persistAsync(snapshot)
    }

    fun clear() {
        _entries.value = emptyList()
        persistAsync(emptyList())
    }

    private fun loadFromDisk(): List<AuditEntry> {
        val file = storageFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) emptyList()
            else json.decodeFromString<List<AuditEntry>>(raw).take(maxEntries)
        }.getOrDefault(emptyList())
    }

    private fun persistAsync(snapshot: List<AuditEntry>) {
        val file = storageFile ?: return
        ioScope.launch {
            runCatching {
                val parent = file.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val tmp = File(parent, "${file.name}.tmp")
                tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private companion object {
        const val AUDIT_FILE_NAME = "audit_log.json"
    }
}
