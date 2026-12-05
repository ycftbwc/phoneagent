package dev.phoneagent.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

enum class AuditOutcome {
    ALLOWED,
    DENIED_BY_USER,
    BLOCKED_POLICY,
    FAILED,
}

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

class AuditLogStore(private val maxEntries: Int = 250) {
    private val _entries = MutableStateFlow<List<AuditEntry>>(emptyList())
    val entries: StateFlow<List<AuditEntry>> = _entries.asStateFlow()

    fun record(entry: AuditEntry) {
        _entries.update { current ->
            (listOf(entry) + current).take(maxEntries)
        }
    }

    fun clear() {
        _entries.value = emptyList()
    }
}
