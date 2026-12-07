package dev.phoneagent.app.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.phoneagent.app.service.ReminderReceiver
import dev.phoneagent.app.service.ScheduledActionScheduler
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
data class NoteItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val content: String,
    val listName: String = "general",
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ReminderItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val triggerAtMs: Long,
    val completed: Boolean = false,
    val category: String = "general",
)

@Serializable
data class UserProfileCard(
    val displayName: String = "",
    val pronunciation: String = "",
    val homeAddress: String = "",
    val workAddress: String = "",
    val schoolAddress: String = "",
    val emergencyContact: String = "",
    val relationships: Map<String, String> = emptyMap(),
)

@Serializable
data class VocalShortcutItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val phrase: String,
    val actionType: String = "prompt", // prompt, routine, launch_app, tool
    val target: String,
    val enabled: Boolean = true,
)

@Serializable
data class WebMonitorItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val url: String,
    val keyword: String = "",
    val lastHash: String = "",
    val lastSnippet: String = "",
    val lastCheckedMs: Long = 0L,
    val changedAtMs: Long? = null,
    val enabled: Boolean = true,
)

@Serializable
data class NamedTimerItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val label: String,
    val totalMs: Long,
    val remainingMs: Long,
    val running: Boolean = true,
    val targetEndEpochMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ParkedCarRecord(
    val latitude: Double,
    val longitude: Double,
    val addressLabel: String = "",
    val note: String = "",
    val savedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class RoutineItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val instructions: String,
)

@Serializable
data class SavedMemoryItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val fact: String,
    val category: String = "preference",
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class GemPersona(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val description: String,
    val instructions: String,
    val builtIn: Boolean = false,
)

@Serializable
data class ScheduledActionItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val prompt: String,
    val cadence: String = "daily", // once, hourly, daily, weekly
    val enabled: Boolean = true,
    val lastRunAtMs: Long? = null,
    val lastResultSummary: String? = null,
)

@Serializable
data class CanvasDocItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val format: String = "markdown", // markdown, html, code, text
    val content: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class AssistantMemorySnapshot(
    val notes: List<NoteItem> = emptyList(),
    val reminders: List<ReminderItem> = emptyList(),
    val routines: List<RoutineItem> = defaultRoutines(),
    val savedMemories: List<SavedMemoryItem> = emptyList(),
    val gems: List<GemPersona> = defaultGems(),
    val activeGemId: String = "default",
    val scheduledActions: List<ScheduledActionItem> = emptyList(),
    val canvasDocs: List<CanvasDocItem> = emptyList(),
    val userProfile: UserProfileCard = UserProfileCard(),
    val vocalShortcuts: List<VocalShortcutItem> = emptyList(),
    val webMonitors: List<WebMonitorItem> = emptyList(),
    val namedTimers: List<NamedTimerItem> = emptyList(),
    val parkedCar: ParkedCarRecord? = null,
) {
    companion object {
        fun defaultRoutines(): List<RoutineItem> = listOf(
            RoutineItem(
                id = "commute",
                name = "Commute Mode",
                instructions = "Set Do Not Disturb to priority, set media volume to 60%, check battery and network status, and summarize my upcoming calendar events and notifications.",
            ),
            RoutineItem(
                id = "quiet",
                name = "Quiet Transit",
                instructions = "Set ringer mode to vibrate, mute media volume, and lower screen brightness to 35%.",
            ),
            RoutineItem(
                id = "morning",
                name = "Morning Briefing",
                instructions = "Get today's weather forecast, fetch top news headlines, read my upcoming calendar events for the next 24 hours, list my pending reminders, and summarize unread notifications.",
            ),
        )

        fun defaultGems(): List<GemPersona> = listOf(
            GemPersona(
                id = "default",
                name = "PhoneAgent Default",
                description = "Balanced Android agent for phone actions, web facts, and commute safety.",
                instructions = "",
                builtIn = true,
            ),
            GemPersona(
                id = "coding",
                name = "Coding Partner",
                description = "Clean systems programming, Kotlin/Python debugging, diffs, and architecture.",
                instructions = "Act as a senior software engineer. Prefer concise runnable code, exact error root-causes, edge-case checks, and create Canvas artifacts for code files.",
                builtIn = true,
            ),
            GemPersona(
                id = "tutor",
                name = "Study & Career Coach",
                description = "Patient step-by-step explanations, quizzes, and writing feedback.",
                instructions = "Act as an encouraging tutor. Explain concepts step by step with concrete examples, check understanding, and ask clarifying follow-ups.",
                builtIn = true,
            ),
            GemPersona(
                id = "travel",
                name = "Transit & Travel Planner",
                description = "Itineraries, local transit, weather checks, places lookup, and packing lists.",
                instructions = "Act as a practical travel & transit planner. Use live weather, place search, currency conversion, and navigation tools to give crisp actionable itineraries.",
                builtIn = true,
            ),
            GemPersona(
                id = "editor",
                name = "Writing & Comms Editor",
                description = "Polish messages, emails, tone, clarity, and structured reports.",
                instructions = "Act as a crisp communications editor. Deliver polished drafts directly without filler preambles, preserving intent and tone.",
                builtIn = true,
            ),
        )
    }
}

class AssistantMemoryStore(private val context: Context? = null) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val file: File? = context?.let { File(it.filesDir, MEMORY_FILE) }

    private val _state = MutableStateFlow(normalizeSnapshot(loadFromDisk()))
    val state: StateFlow<AssistantMemorySnapshot> = _state.asStateFlow()

    private fun normalizeSnapshot(raw: AssistantMemorySnapshot): AssistantMemorySnapshot {
        val mergedGems = (AssistantMemorySnapshot.defaultGems() + raw.gems)
            .distinctBy { it.id }
        return raw.copy(
            routines = raw.routines.ifEmpty { AssistantMemorySnapshot.defaultRoutines() },
            gems = mergedGems,
            activeGemId = raw.activeGemId.ifBlank { "default" },
        )
    }

    // --- Notes & Lists ---

    @Synchronized
    fun addOrUpdateNote(title: String, content: String, listName: String = "general"): NoteItem {
        val cleanList = listName.trim().ifBlank { "general" }
        val item = NoteItem(
            title = title.trim().ifBlank { "Note" },
            content = content.trim(),
            listName = cleanList,
            updatedAtMs = System.currentTimeMillis(),
        )
        _state.value = _state.value.copy(notes = listOf(item) + _state.value.notes)
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun listNotes(query: String? = null, listName: String? = null): List<NoteItem> {
        val q = query?.trim()?.lowercase().orEmpty()
        val l = listName?.trim()?.lowercase().orEmpty()
        return _state.value.notes.filter { note ->
            val matchList = l.isEmpty() || note.listName.lowercase() == l
            val matchQuery = q.isEmpty() ||
                note.title.lowercase().contains(q) ||
                note.content.lowercase().contains(q)
            matchList && matchQuery
        }
    }

    @Synchronized
    fun deleteNote(idOrTitle: String): Boolean {
        val needle = idOrTitle.trim().lowercase()
        val before = _state.value.notes
        val after = before.filterNot {
            it.id.lowercase() == needle || it.title.lowercase() == needle
        }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(notes = after)
        persistAsync(_state.value)
        return true
    }

    // --- Reminders ---

    @Synchronized
    fun addReminder(title: String, triggerAtMs: Long): ReminderItem {
        val item = ReminderItem(title = title.trim(), triggerAtMs = triggerAtMs)
        _state.value = _state.value.copy(reminders = listOf(item) + _state.value.reminders)
        persistAsync(_state.value)
        scheduleReminderAlarm(item)
        return item
    }

    @Synchronized
    fun listReminders(includeCompleted: Boolean = false): List<ReminderItem> {
        return _state.value.reminders
            .filter { includeCompleted || !it.completed }
            .sortedBy { it.triggerAtMs }
    }

    @Synchronized
    fun completeReminder(idOrTitle: String): Boolean {
        val needle = idOrTitle.trim().lowercase()
        var changed = false
        val updated = _state.value.reminders.map { rem ->
            if (!rem.completed && (rem.id.lowercase() == needle || rem.title.lowercase().contains(needle))) {
                changed = true
                cancelReminderAlarm(rem.id)
                rem.copy(completed = true)
            } else {
                rem
            }
        }
        if (changed) {
            _state.value = _state.value.copy(reminders = updated)
            persistAsync(_state.value)
        }
        return changed
    }

    @Synchronized
    fun deleteReminder(idOrTitle: String): Boolean {
        val needle = idOrTitle.trim().lowercase()
        val before = _state.value.reminders
        val removed = before.filter {
            it.id.lowercase() == needle || it.title.lowercase() == needle
        }
        if (removed.isEmpty()) return false
        removed.forEach { cancelReminderAlarm(it.id) }
        _state.value = _state.value.copy(reminders = before - removed.toSet())
        persistAsync(_state.value)
        return true
    }

    // --- Routines ---

    @Synchronized
    fun listRoutines(): List<RoutineItem> = _state.value.routines

    @Synchronized
    fun findRoutine(nameOrId: String): RoutineItem? {
        val needle = nameOrId.trim().lowercase()
        return _state.value.routines.firstOrNull {
            it.id.lowercase() == needle || it.name.lowercase() == needle
        } ?: _state.value.routines.firstOrNull {
            it.name.lowercase().contains(needle)
        }
    }

    @Synchronized
    fun saveRoutine(name: String, instructions: String): RoutineItem {
        val cleanName = name.trim()
        val existing = _state.value.routines.filterNot { it.name.equals(cleanName, ignoreCase = true) }
        val item = RoutineItem(name = cleanName, instructions = instructions.trim())
        _state.value = _state.value.copy(routines = listOf(item) + existing)
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun deleteRoutine(nameOrId: String): Boolean {
        val needle = nameOrId.trim().lowercase()
        val before = _state.value.routines
        val after = before.filterNot {
            it.id.lowercase() == needle || it.name.lowercase() == needle
        }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(routines = after)
        persistAsync(_state.value)
        return true
    }

    // --- Saved Info / Personal Memory ---

    @Synchronized
    fun addSavedMemory(fact: String, category: String = "preference"): SavedMemoryItem {
        val cleanFact = fact.trim()
        val cleanCat = category.trim().ifBlank { "preference" }
        val existing = _state.value.savedMemories.filterNot { it.fact.equals(cleanFact, ignoreCase = true) }
        val item = SavedMemoryItem(fact = cleanFact, category = cleanCat)
        _state.value = _state.value.copy(savedMemories = (listOf(item) + existing).take(80))
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun listSavedMemories(): List<SavedMemoryItem> = _state.value.savedMemories

    @Synchronized
    fun deleteSavedMemory(idOrKeyword: String): Boolean {
        val needle = idOrKeyword.trim().lowercase()
        val before = _state.value.savedMemories
        val after = before.filterNot {
            it.id.lowercase() == needle || it.fact.lowercase().contains(needle)
        }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(savedMemories = after)
        persistAsync(_state.value)
        return true
    }

    @Synchronized
    fun savedMemoryPromptBlock(): String {
        val memories = _state.value.savedMemories
        if (memories.isEmpty()) return ""
        return buildString {
            appendLine("Saved User Preferences & Personal Memory:")
            memories.take(25).forEach { m ->
                appendLine("- [${m.category}] ${m.fact}")
            }
        }.trim()
    }

    // --- Gems / Custom Personas ---

    @Synchronized
    fun listGems(): List<GemPersona> = _state.value.gems

    @Synchronized
    fun activeGem(): GemPersona {
        val id = _state.value.activeGemId
        return _state.value.gems.firstOrNull { it.id == id }
            ?: _state.value.gems.first()
    }

    @Synchronized
    fun selectActiveGem(idOrName: String): GemPersona? {
        val needle = idOrName.trim().lowercase()
        val found = _state.value.gems.firstOrNull {
            it.id.lowercase() == needle || it.name.lowercase() == needle
        } ?: _state.value.gems.firstOrNull {
            it.name.lowercase().contains(needle)
        } ?: return null
        _state.value = _state.value.copy(activeGemId = found.id)
        persistAsync(_state.value)
        return found
    }

    @Synchronized
    fun saveCustomGem(name: String, description: String, instructions: String): GemPersona {
        val cleanName = name.trim()
        val existing = _state.value.gems.filterNot { !it.builtIn && it.name.equals(cleanName, ignoreCase = true) }
        val gem = GemPersona(
            name = cleanName,
            description = description.trim().ifBlank { "Custom Gem persona" },
            instructions = instructions.trim(),
            builtIn = false,
        )
        _state.value = _state.value.copy(gems = existing + gem, activeGemId = gem.id)
        persistAsync(_state.value)
        return gem
    }

    @Synchronized
    fun deleteGem(idOrName: String): Boolean {
        val needle = idOrName.trim().lowercase()
        val target = _state.value.gems.firstOrNull {
            !it.builtIn && (it.id.lowercase() == needle || it.name.lowercase() == needle)
        } ?: return false
        val after = _state.value.gems.filterNot { it.id == target.id }
        val nextActive = if (_state.value.activeGemId == target.id) "default" else _state.value.activeGemId
        _state.value = _state.value.copy(gems = after, activeGemId = nextActive)
        persistAsync(_state.value)
        return true
    }

    // --- Scheduled AI Actions ---

    @Synchronized
    fun saveScheduledAction(title: String, prompt: String, cadence: String = "daily"): ScheduledActionItem {
        val normCadence = when (cadence.trim().lowercase()) {
            "once", "hourly", "daily", "weekly" -> cadence.trim().lowercase()
            else -> "daily"
        }
        val item = ScheduledActionItem(
            title = title.trim().ifBlank { prompt.take(32) },
            prompt = prompt.trim(),
            cadence = normCadence,
            enabled = true,
        )
        _state.value = _state.value.copy(scheduledActions = listOf(item) + _state.value.scheduledActions)
        persistAsync(_state.value)
        context?.let { ScheduledActionScheduler.schedule(it, item) }
        return item
    }

    @Synchronized
    fun listScheduledActions(): List<ScheduledActionItem> = _state.value.scheduledActions

    @Synchronized
    fun toggleScheduledAction(idOrTitle: String, enabled: Boolean? = null): ScheduledActionItem? {
        val needle = idOrTitle.trim().lowercase()
        var toggled: ScheduledActionItem? = null
        val updated = _state.value.scheduledActions.map { act ->
            if (act.id.lowercase() == needle || act.title.lowercase().contains(needle)) {
                val next = act.copy(enabled = enabled ?: !act.enabled)
                toggled = next
                next
            } else {
                act
            }
        }
        val hit = toggled ?: return null
        _state.value = _state.value.copy(scheduledActions = updated)
        persistAsync(_state.value)
        context?.let {
            if (hit.enabled) ScheduledActionScheduler.schedule(it, hit)
            else ScheduledActionScheduler.cancel(it, hit.id)
        }
        return hit
    }

    @Synchronized
    fun deleteScheduledAction(idOrTitle: String): Boolean {
        val needle = idOrTitle.trim().lowercase()
        val before = _state.value.scheduledActions
        val removed = before.filter { it.id.lowercase() == needle || it.title.lowercase() == needle }
        if (removed.isEmpty()) return false
        removed.forEach { rem -> context?.let { ScheduledActionScheduler.cancel(it, rem.id) } }
        _state.value = _state.value.copy(scheduledActions = before - removed.toSet())
        persistAsync(_state.value)
        return true
    }

    @Synchronized
    fun recordScheduledActionResult(actionId: String, summary: String) {
        val now = System.currentTimeMillis()
        val updated = _state.value.scheduledActions.map { act ->
            if (act.id == actionId) {
                val keepEnabled = act.cadence != "once"
                act.copy(
                    enabled = keepEnabled,
                    lastRunAtMs = now,
                    lastResultSummary = summary.take(300),
                )
            } else {
                act
            }
        }
        _state.value = _state.value.copy(scheduledActions = updated)
        persistAsync(_state.value)
    }

    // --- Canvas Workspace Docs ---

    @Synchronized
    fun saveCanvasDoc(title: String, format: String, content: String, id: String? = null): CanvasDocItem {
        val cleanFormat = when (format.trim().lowercase()) {
            "html", "code", "text", "markdown" -> format.trim().lowercase()
            else -> "markdown"
        }
        val cleanTitle = title.trim().ifBlank { "Untitled Canvas" }
        val existingIdx = id?.let { target -> _state.value.canvasDocs.indexOfFirst { it.id == target } } ?: -1
        val item = CanvasDocItem(
            id = if (existingIdx >= 0) id!! else UUID.randomUUID().toString().take(8),
            title = cleanTitle,
            format = cleanFormat,
            content = content,
            updatedAtMs = System.currentTimeMillis(),
        )
        val remaining = _state.value.canvasDocs.filterNot { it.id == item.id }
        _state.value = _state.value.copy(canvasDocs = (listOf(item) + remaining).take(30))
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun deleteCanvasDoc(id: String): Boolean {
        val before = _state.value.canvasDocs
        val after = before.filterNot { it.id == id }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(canvasDocs = after)
        persistAsync(_state.value)
        return true
    }

    // --- Reminders Categories ---

    @Synchronized
    fun addReminderWithCategory(title: String, triggerAtMs: Long, category: String = "general"): ReminderItem {
        val item = ReminderItem(
            title = title.trim(),
            triggerAtMs = triggerAtMs,
            category = category.trim().ifBlank { "general" },
        )
        _state.value = _state.value.copy(reminders = listOf(item) + _state.value.reminders)
        persistAsync(_state.value)
        scheduleReminderAlarm(item)
        return item
    }

    @Synchronized
    fun updateReminderCategory(idOrTitle: String, category: String): Boolean {
        val needle = idOrTitle.trim().lowercase()
        var changed = false
        val updated = _state.value.reminders.map { rem ->
            if (rem.id.lowercase() == needle || rem.title.lowercase().contains(needle)) {
                changed = true
                rem.copy(category = category.trim().ifBlank { "general" })
            } else {
                rem
            }
        }
        if (changed) {
            _state.value = _state.value.copy(reminders = updated)
            persistAsync(_state.value)
        }
        return changed
    }

    // --- My Card User Profile & Relationships ---

    @Synchronized
    fun getUserProfile(): UserProfileCard = _state.value.userProfile

    @Synchronized
    fun updateUserProfile(transform: (UserProfileCard) -> UserProfileCard): UserProfileCard {
        val next = transform(_state.value.userProfile)
        _state.value = _state.value.copy(userProfile = next)
        persistAsync(_state.value)
        return next
    }

    @Synchronized
    fun setRelationship(relation: String, contactName: String): UserProfileCard {
        val key = relation.trim().lowercase()
        val valName = contactName.trim()
        return updateUserProfile { p ->
            p.copy(relationships = p.relationships + (key to valName))
        }
    }

    @Synchronized
    fun removeRelationship(relation: String): Boolean {
        val key = relation.trim().lowercase()
        val existing = _state.value.userProfile.relationships
        if (!existing.containsKey(key)) return false
        updateUserProfile { p -> p.copy(relationships = p.relationships - key) }
        return true
    }

    @Synchronized
    fun resolveRelationship(alias: String): String? {
        val key = alias.trim().lowercase().removePrefix("my ").trim()
        return _state.value.userProfile.relationships[key]
    }

    // --- Vocal Shortcuts ---

    @Synchronized
    fun listVocalShortcuts(): List<VocalShortcutItem> = _state.value.vocalShortcuts

    @Synchronized
    fun saveVocalShortcut(phrase: String, actionType: String, target: String): VocalShortcutItem {
        val cleanPhrase = phrase.trim()
        val cleanType = when (actionType.trim().lowercase()) {
            "routine", "launch_app", "tool", "prompt" -> actionType.trim().lowercase()
            else -> "prompt"
        }
        val existing = _state.value.vocalShortcuts.filterNot { it.phrase.equals(cleanPhrase, ignoreCase = true) }
        val item = VocalShortcutItem(phrase = cleanPhrase, actionType = cleanType, target = target.trim())
        _state.value = _state.value.copy(vocalShortcuts = listOf(item) + existing)
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun deleteVocalShortcut(idOrPhrase: String): Boolean {
        val needle = idOrPhrase.trim().lowercase()
        val before = _state.value.vocalShortcuts
        val after = before.filterNot { it.id.lowercase() == needle || it.phrase.lowercase() == needle }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(vocalShortcuts = after)
        persistAsync(_state.value)
        return true
    }

    @Synchronized
    fun matchVocalShortcut(utterance: String): VocalShortcutItem? {
        val norm = utterance.trim().lowercase().replace(Regex("[.!?]+$"), "").trim()
        if (norm.isEmpty()) return null
        return _state.value.vocalShortcuts.firstOrNull {
            it.enabled && it.phrase.trim().lowercase() == norm
        }
    }

    // --- Webpage Monitors ("Notify Me") ---

    @Synchronized
    fun listWebMonitors(): List<WebMonitorItem> = _state.value.webMonitors

    @Synchronized
    fun saveWebMonitor(title: String, url: String, keyword: String = "", lastHash: String = "", lastSnippet: String = ""): WebMonitorItem {
        val existing = _state.value.webMonitors.filterNot { it.url.equals(url.trim(), ignoreCase = true) }
        val item = WebMonitorItem(
            title = title.trim().ifBlank { url.trim().take(40) },
            url = url.trim(),
            keyword = keyword.trim(),
            lastHash = lastHash,
            lastSnippet = lastSnippet.take(280),
            lastCheckedMs = if (lastHash.isNotEmpty()) System.currentTimeMillis() else 0L,
        )
        _state.value = _state.value.copy(webMonitors = listOf(item) + existing)
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun updateWebMonitorState(id: String, newHash: String, newSnippet: String, changed: Boolean) {
        val now = System.currentTimeMillis()
        val updated = _state.value.webMonitors.map { item ->
            if (item.id == id) {
                item.copy(
                    lastHash = newHash,
                    lastSnippet = newSnippet.take(280),
                    lastCheckedMs = now,
                    changedAtMs = if (changed) now else item.changedAtMs,
                )
            } else item
        }
        _state.value = _state.value.copy(webMonitors = updated)
        persistAsync(_state.value)
    }

    @Synchronized
    fun deleteWebMonitor(idOrUrlOrTitle: String): Boolean {
        val needle = idOrUrlOrTitle.trim().lowercase()
        val before = _state.value.webMonitors
        val after = before.filterNot {
            it.id.lowercase() == needle ||
                it.url.lowercase() == needle ||
                it.title.lowercase().contains(needle)
        }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(webMonitors = after)
        persistAsync(_state.value)
        return true
    }

    // --- Simultaneous Named Timers ---

    @Synchronized
    fun listNamedTimers(): List<NamedTimerItem> = _state.value.namedTimers

    @Synchronized
    fun upsertNamedTimer(item: NamedTimerItem): NamedTimerItem {
        val filtered = _state.value.namedTimers.filterNot {
            it.id == item.id || it.label.equals(item.label, ignoreCase = true)
        }
        _state.value = _state.value.copy(namedTimers = listOf(item) + filtered)
        persistAsync(_state.value)
        return item
    }

    @Synchronized
    fun removeNamedTimer(idOrLabel: String): Boolean {
        val needle = idOrLabel.trim().lowercase()
        val before = _state.value.namedTimers
        val after = if (needle == "all" || needle == "*") {
            emptyList()
        } else {
            before.filterNot { it.id.lowercase() == needle || it.label.lowercase().contains(needle) }
        }
        if (after.size == before.size) return false
        _state.value = _state.value.copy(namedTimers = after)
        persistAsync(_state.value)
        return true
    }

    // --- Parked Car ---

    @Synchronized
    fun getParkedCar(): ParkedCarRecord? = _state.value.parkedCar

    @Synchronized
    fun saveParkedCar(lat: Double, lon: Double, addressLabel: String = "", note: String = ""): ParkedCarRecord {
        val rec = ParkedCarRecord(
            latitude = lat,
            longitude = lon,
            addressLabel = addressLabel.trim(),
            note = note.trim(),
        )
        _state.value = _state.value.copy(parkedCar = rec)
        persistAsync(_state.value)
        return rec
    }

    @Synchronized
    fun clearParkedCar(): Boolean {
        if (_state.value.parkedCar == null) return false
        _state.value = _state.value.copy(parkedCar = null)
        persistAsync(_state.value)
        return true
    }

    // --- Alarms & Disk I/O ---

    private fun scheduleReminderAlarm(item: ReminderItem) {
        val ctx = context ?: return
        runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(ctx, ReminderReceiver::class.java).apply {
                putExtra(ReminderReceiver.EXTRA_REMINDER_ID, item.id)
                putExtra(ReminderReceiver.EXTRA_REMINDER_TITLE, item.title)
            }
            val pi = PendingIntent.getBroadcast(
                ctx,
                item.id.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val trigger = item.triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 2_000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pi)
            }
        }
    }

    private fun cancelReminderAlarm(id: String) {
        val ctx = context ?: return
        runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(ctx, ReminderReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                ctx,
                id.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            am.cancel(pi)
        }
    }

    private fun loadFromDisk(): AssistantMemorySnapshot {
        val f = file ?: return AssistantMemorySnapshot()
        if (!f.exists()) return AssistantMemorySnapshot()
        return runCatching {
            json.decodeFromString<AssistantMemorySnapshot>(f.readText(Charsets.UTF_8))
        }.getOrDefault(AssistantMemorySnapshot())
    }

    private fun persistAsync(snapshot: AssistantMemorySnapshot) {
        val f = file ?: return
        ioScope.launch {
            runCatching {
                val parent = f.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val tmp = File(parent, "${f.name}.tmp")
                tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    f.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private companion object {
        const val MEMORY_FILE = "assistant_memory.json"
    }
}
