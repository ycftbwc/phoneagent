package dev.phoneagent.app.security

import dev.phoneagent.app.data.SecurityMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ConfirmationRequest(
    val id: String,
    val actionName: String,
    val commandOrDetail: String,
    val riskLevel: RiskLevel,
    val reason: String,
    val backendLabel: String,
)

enum class ConfirmationDecision {
    ALLOW_ONCE,
    ALLOW_SESSION,
    DENY,
}

class ConfirmationGate(
    private val onPromptEnqueued: ((ConfirmationRequest) -> Unit)? = null,
) {

    private data class PendingEntry(
        val request: ConfirmationRequest,
        val sessionKey: String,
        val deferred: CompletableDeferred<ConfirmationDecision>,
    )

    private val lock = Any()
    private val pendingEntries = LinkedHashMap<String, PendingEntry>()
    private val _pendingRequests = MutableStateFlow<List<ConfirmationRequest>>(emptyList())
    val pendingRequests: StateFlow<List<ConfirmationRequest>> = _pendingRequests.asStateFlow()

    private val sessionApprovedKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun clearSessionApprovals() {
        sessionApprovedKeys.clear()
    }

    suspend fun checkAndAwait(
        actionName: String,
        detail: String,
        assessment: RiskAssessment,
        securityMode: SecurityMode,
        backendLabel: String,
        agentMarkedRisky: Boolean = false,
        agentRiskReason: String? = null,
    ): ConfirmationDecision {
        when (securityMode) {
            SecurityMode.DISABLED -> {
                return ConfirmationDecision.ALLOW_ONCE
            }

            SecurityMode.ASK_RISKY -> {
                if ((assessment.isWhitelisted || assessment.level == RiskLevel.SAFE) && !agentMarkedRisky) {
                    return ConfirmationDecision.ALLOW_ONCE
                }
            }

            SecurityMode.AUTO_AGENT -> {
                if ((assessment.isWhitelisted || assessment.level == RiskLevel.SAFE) && !agentMarkedRisky) {
                    return ConfirmationDecision.ALLOW_ONCE
                }
                if (assessment.level != RiskLevel.CRITICAL && !agentMarkedRisky) {
                    return ConfirmationDecision.ALLOW_ONCE
                }
            }
        }

        val sessionKey = buildSessionKey(actionName, detail)
        if (sessionApprovedKeys.contains(sessionKey)) {
            return ConfirmationDecision.ALLOW_ONCE
        }

        val id = UUID.randomUUID().toString()
        val effectiveReason = if (agentMarkedRisky && !agentRiskReason.isNullOrBlank()) {
            agentRiskReason
        } else {
            assessment.reason
        }
        val effectiveLevel = if (agentMarkedRisky && assessment.level == RiskLevel.SAFE) {
            RiskLevel.MODERATE
        } else {
            assessment.level
        }

        val request = ConfirmationRequest(
            id = id,
            actionName = actionName,
            commandOrDetail = detail,
            riskLevel = effectiveLevel,
            reason = effectiveReason,
            backendLabel = backendLabel,
        )
        val deferred = CompletableDeferred<ConfirmationDecision>()

        synchronized(lock) {
            pendingEntries[id] = PendingEntry(
                request = request,
                sessionKey = sessionKey,
                deferred = deferred,
            )
            _pendingRequests.value = pendingEntries.values.map { it.request }
        }
        onPromptEnqueued?.invoke(request)

        return try {
            deferred.await()
        } finally {
            removePendingIfPresent(id)
        }
    }

    fun resolve(requestId: String, decision: ConfirmationDecision) {
        val entry = synchronized(lock) {
            val removed = pendingEntries.remove(requestId)
            if (removed != null) {
                _pendingRequests.value = pendingEntries.values.map { it.request }
            }
            removed
        } ?: return

        if (decision == ConfirmationDecision.ALLOW_SESSION) {
            sessionApprovedKeys.add(entry.sessionKey)
        }
        entry.deferred.complete(decision)
    }

    fun denyAllPending() {
        val entries = synchronized(lock) {
            val copy = pendingEntries.values.toList()
            pendingEntries.clear()
            _pendingRequests.value = emptyList()
            copy
        }
        for (entry in entries) {
            entry.deferred.complete(ConfirmationDecision.DENY)
        }
    }

    private fun removePendingIfPresent(requestId: String) {
        synchronized(lock) {
            if (pendingEntries.remove(requestId) != null) {
                _pendingRequests.value = pendingEntries.values.map { it.request }
            }
        }
    }

    private fun buildSessionKey(actionName: String, detail: String): String =
        "${actionName.trim().lowercase()}::${detail.trim().replace(Regex("\\s+"), " ")}"
}
