package dev.phoneagent.app.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.phoneagent.app.service.ReminderReceiver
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
)

@Serializable
data class RoutineItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val instructions: String,
)

@Serializable
data class AssistantMemorySnapshot(
    val notes: List<NoteItem> = emptyList(),
    val reminders: List<ReminderItem> = emptyList(),
    val routines: List<RoutineItem> = defaultRoutines(),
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
                instructions = "Get today's weather forecast, read my upcoming calendar events for the next 24 hours, list my pending reminders, and summarize unread notifications.",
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

    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<AssistantMemorySnapshot> = _state.asStateFlow()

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
