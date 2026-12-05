package dev.phoneagent.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddToHomeScreen
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.phoneagent.app.data.AssistantMemorySnapshot
import dev.phoneagent.app.data.CanvasDocItem
import dev.phoneagent.app.data.ChatSessionRecord
import dev.phoneagent.app.tools.AppActivityEntry
import dev.phoneagent.app.tools.AppPackageSummary
import dev.phoneagent.app.ui.theme.AmberWarn
import dev.phoneagent.app.ui.theme.CyanAccent
import dev.phoneagent.app.ui.theme.EmeraldSafe
import dev.phoneagent.app.ui.theme.MidnightBg
import dev.phoneagent.app.ui.theme.MidnightBorder
import dev.phoneagent.app.ui.theme.MidnightCard
import dev.phoneagent.app.ui.theme.MidnightSurface
import dev.phoneagent.app.ui.theme.RoseRisk
import dev.phoneagent.app.ui.theme.TextPrimary
import dev.phoneagent.app.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class HubSection(val label: String) {
    CHATS("Chats"),
    ACTIVITIES("Activities"),
    GEMS("Gems"),
    MEMORY("Memory"),
    SCHEDULES("Schedules"),
    ROUTINES("Routines"),
    NOTES("Notes & List"),
    CANVAS("Canvas"),
}

@Composable
fun HubScreen(
    snapshot: AssistantMemorySnapshot,
    sessions: List<ChatSessionRecord>,
    activeSessionId: String?,
    onSelectChatSession: (String) -> Unit,
    onNewChatSession: () -> Unit,
    onDeleteChatSession: (String) -> Unit,
    onListPackages: (String, Boolean) -> List<AppPackageSummary>,
    onListActivities: (String, String) -> List<AppActivityEntry>,
    onLaunchActivity: (AppActivityEntry, String?, (Boolean, String) -> Unit) -> Unit,
    onPinActivityShortcut: (AppActivityEntry) -> Boolean,
    onSelectGem: (String) -> Unit,
    onCreateGem: (String, String, String) -> Unit,
    onDeleteGem: (String) -> Unit,
    onAddSavedMemory: (String, String) -> Unit,
    onDeleteSavedMemory: (String) -> Unit,
    onAddScheduledAction: (String, String, String) -> Unit,
    onToggleScheduledAction: (String) -> Unit,
    onRunScheduledActionNow: (String) -> Unit,
    onDeleteScheduledAction: (String) -> Unit,
    onRunRoutinePrompt: (String) -> Unit,
    onAddNote: (String, String, String) -> Unit,
    onDeleteNote: (String) -> Unit,
    onCompleteReminder: (String) -> Unit,
    onDeleteReminder: (String) -> Unit,
    onOpenCanvasDoc: (CanvasDocItem) -> Unit,
    onCreateBlankCanvas: () -> Unit,
    onDeleteCanvasDoc: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var section by rememberSaveable { mutableStateOf(HubSection.CHATS) }
    val df = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MidnightSurface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HubSection.entries.forEach { s ->
                val selected = section == s
                Surface(
                    onClick = { section = s },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) CyanAccent.copy(alpha = 0.2f) else MidnightCard,
                    border = BorderStroke(1.dp, if (selected) CyanAccent else MidnightBorder),
                ) {
                    Text(
                        text = s.label,
                        color = if (selected) CyanAccent else TextPrimary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (section) {
                HubSection.CHATS -> {
                    item {
                        Button(
                            onClick = onNewChatSession,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("New Chat Session", fontWeight = FontWeight.Bold)
                        }
                    }
                    items(sessions, key = { it.id }) { sess ->
                        val active = sess.id == activeSessionId
                        HubCard(
                            title = sess.title,
                            subtitle = "${sess.source.uppercase()} • ${sess.messages.size} msgs • ${df.format(Date(sess.updatedAtMs))}",
                            highlight = active,
                            onClick = { onSelectChatSession(sess.id) },
                            trailing = {
                                IconButton(onClick = { onDeleteChatSession(sess.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                }
                            },
                        )
                    }
                }

                HubSection.ACTIVITIES -> {
                    item {
                        var appQuery by rememberSaveable { mutableStateOf("") }
                        var includeSystemApps by rememberSaveable { mutableStateOf(true) }
                        var selectedPkg by rememberSaveable { mutableStateOf<String?>(null) }
                        var activityFilter by rememberSaveable { mutableStateOf("") }
                        var launchFeedback by remember { mutableStateOf<String?>(null) }
                        var includeHiddenOnly by rememberSaveable { mutableStateOf(false) }

                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HubCreatorCard(
                                if (selectedPkg == null) "Activity Launcher — Select Installed App"
                                else "Activities in $selectedPkg",
                            ) {
                                if (selectedPkg == null) {
                                    HubTextField(appQuery, { appQuery = it }, "Filter apps or packages (e.g. settings, camera)")
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(
                                            checked = includeSystemApps,
                                            onCheckedChange = { includeSystemApps = it },
                                        )
                                        Text("Include system apps", color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                selectedPkg = null
                                                activityFilter = ""
                                                launchFeedback = null
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text("Apps")
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(
                                                checked = includeHiddenOnly,
                                                onCheckedChange = { includeHiddenOnly = it },
                                            )
                                            Text("Hidden only", color = AmberWarn, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    HubTextField(activityFilter, { activityFilter = it }, "Filter activities (name/class)")
                                }
                                launchFeedback?.let { msg ->
                                    Text(msg, color = EmeraldSafe, style = MaterialTheme.typography.labelMedium)
                                }
                            }

                            if (selectedPkg == null) {
                                val pkgs = remember(appQuery, includeSystemApps) {
                                    onListPackages(appQuery, includeSystemApps).take(100)
                                }
                                pkgs.forEach { app ->
                                    HubCard(
                                        title = app.appLabel,
                                        subtitle = "${app.packageName}${if (app.isSystemApp) " · System" else ""}",
                                        onClick = {
                                            selectedPkg = app.packageName
                                            activityFilter = ""
                                            launchFeedback = null
                                        },
                                    )
                                }
                            } else {
                                val acts = remember(selectedPkg, activityFilter, includeHiddenOnly) {
                                    onListActivities(selectedPkg!!, activityFilter)
                                        .filter { !includeHiddenOnly || !it.exported }
                                        .take(150)
                                }
                                if (acts.isEmpty()) {
                                    Text("No matching activities found.", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                                }
                                acts.forEach { act ->
                                    val badge = buildString {
                                        append(if (act.exported) "Exported" else "Hidden (Shizuku/Root)")
                                        if (act.permission.isNotBlank()) append(" · ${act.permission.substringAfterLast('.')}")
                                    }
                                    HubCard(
                                        title = act.label,
                                        subtitle = "${act.shortName}\n$badge",
                                        highlight = act.exported,
                                        onClick = {
                                            onLaunchActivity(act, null) { ok, note ->
                                                launchFeedback = if (ok) note else "Failed: $note"
                                            }
                                        },
                                        trailing = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                if (act.exported) {
                                                    IconButton(onClick = {
                                                        val pinned = onPinActivityShortcut(act)
                                                        launchFeedback = if (pinned) "Shortcut pin requested" else "Launcher does not support pinning"
                                                    }) {
                                                        Icon(Icons.Rounded.AddToHomeScreen, contentDescription = "Pin Shortcut", tint = CyanAccent)
                                                    }
                                                }
                                                IconButton(onClick = {
                                                    onLaunchActivity(act, null) { ok, note ->
                                                        launchFeedback = if (ok) note else "Failed: $note"
                                                    }
                                                }) {
                                                    Icon(
                                                        Icons.Rounded.PlayArrow,
                                                        contentDescription = "Launch Activity",
                                                        tint = if (act.exported) EmeraldSafe else AmberWarn,
                                                    )
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                HubSection.GEMS -> {
                    item {
                        var gemName by remember { mutableStateOf("") }
                        var gemDesc by remember { mutableStateOf("") }
                        var gemInst by remember { mutableStateOf("") }
                        HubCreatorCard("Create Custom Gem Persona") {
                            HubTextField(gemName, { gemName = it }, "Gem Name (e.g. Linux Mentor)")
                            HubTextField(gemDesc, { gemDesc = it }, "Short description")
                            HubTextField(gemInst, { gemInst = it }, "System instructions")
                            Button(
                                onClick = {
                                    if (gemName.isNotBlank() && gemInst.isNotBlank()) {
                                        onCreateGem(gemName, gemDesc, gemInst)
                                        gemName = ""
                                        gemDesc = ""
                                        gemInst = ""
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                            ) {
                                Text("Save & Activate Gem", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    items(snapshot.gems, key = { it.id }) { gem ->
                        val active = gem.id == snapshot.activeGemId
                        HubCard(
                            title = gem.name + if (active) " (Active)" else "",
                            subtitle = gem.description,
                            highlight = active,
                            onClick = { onSelectGem(gem.id) },
                            trailing = {
                                if (!gem.builtIn) {
                                    IconButton(onClick = { onDeleteGem(gem.id) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                    }
                                }
                            },
                        )
                    }
                }

                HubSection.MEMORY -> {
                    item {
                        var fact by remember { mutableStateOf("") }
                        HubCreatorCard("Saved Info / Personal Memory") {
                            HubTextField(fact, { fact = it }, "Fact to remember (e.g. I live in Istanbul, prefer metric)")
                            Button(
                                onClick = {
                                    if (fact.isNotBlank()) {
                                        onAddSavedMemory(fact, "preference")
                                        fact = ""
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                            ) {
                                Text("Remember", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    items(snapshot.savedMemories, key = { it.id }) { m ->
                        HubCard(
                            title = m.fact,
                            subtitle = "[${m.category}] ${df.format(Date(m.updatedAtMs))}",
                            trailing = {
                                IconButton(onClick = { onDeleteSavedMemory(m.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                }
                            },
                        )
                    }
                }

                HubSection.SCHEDULES -> {
                    item {
                        var title by remember { mutableStateOf("") }
                        var prompt by remember { mutableStateOf("") }
                        var cadence by remember { mutableStateOf("daily") }
                        HubCreatorCard("Schedule AI Prompt") {
                            HubTextField(title, { title = it }, "Title (e.g. Morning Tech & Weather)")
                            HubTextField(prompt, { prompt = it }, "Prompt to run automatically")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("once", "hourly", "daily", "weekly").forEach { c ->
                                    Surface(
                                        onClick = { cadence = c },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (cadence == c) CyanAccent.copy(alpha = 0.2f) else MidnightBg,
                                        border = BorderStroke(1.dp, if (cadence == c) CyanAccent else MidnightBorder),
                                    ) {
                                        Text(
                                            c,
                                            color = if (cadence == c) CyanAccent else TextSecondary,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    if (prompt.isNotBlank()) {
                                        onAddScheduledAction(title.ifBlank { prompt.take(32) }, prompt, cadence)
                                        title = ""
                                        prompt = ""
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                            ) {
                                Text("Schedule Action", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    items(snapshot.scheduledActions, key = { it.id }) { act ->
                        HubCard(
                            title = "${act.title} (${act.cadence})",
                            subtitle = act.lastResultSummary?.let { "Last: $it" } ?: act.prompt,
                            highlight = act.enabled,
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { onRunScheduledActionNow(act.id) }) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Run Now", tint = EmeraldSafe)
                                    }
                                    Switch(
                                        checked = act.enabled,
                                        onCheckedChange = { onToggleScheduledAction(act.id) },
                                    )
                                    IconButton(onClick = { onDeleteScheduledAction(act.id) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                    }
                                }
                            },
                        )
                    }
                }

                HubSection.ROUTINES -> {
                    items(snapshot.routines, key = { it.id }) { r ->
                        HubCard(
                            title = r.name,
                            subtitle = r.instructions,
                            onClick = { onRunRoutinePrompt("Run my ${r.name} routine.") },
                            trailing = {
                                IconButton(onClick = { onRunRoutinePrompt("Run my ${r.name} routine.") }) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = "Run", tint = EmeraldSafe)
                                }
                            },
                        )
                    }
                }

                HubSection.NOTES -> {
                    item {
                        var title by remember { mutableStateOf("") }
                        var content by remember { mutableStateOf("") }
                        var listName by remember { mutableStateOf("general") }
                        HubCreatorCard("Quick Note / Shopping Item") {
                            HubTextField(title, { title = it }, "Title")
                            HubTextField(content, { content = it }, "Content")
                            HubTextField(listName, { listName = it }, "List (general, shopping, todo)")
                            Button(
                                onClick = {
                                    if (title.isNotBlank() || content.isNotBlank()) {
                                        onAddNote(title.ifBlank { content.take(28) }, content, listName)
                                        title = ""
                                        content = ""
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                            ) {
                                Text("Add Note", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    items(snapshot.notes, key = { it.id }) { n ->
                        HubCard(
                            title = "${n.title} [${n.listName}]",
                            subtitle = n.content,
                            trailing = {
                                IconButton(onClick = { onDeleteNote(n.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                }
                            },
                        )
                    }
                    items(snapshot.reminders, key = { "rem_${it.id}" }) { r ->
                        HubCard(
                            title = "Reminder: ${r.title}" + if (r.completed) " (Done)" else "",
                            subtitle = df.format(Date(r.triggerAtMs)),
                            highlight = !r.completed,
                            trailing = {
                                Row {
                                    if (!r.completed) {
                                        IconButton(onClick = { onCompleteReminder(r.id) }) {
                                            Icon(Icons.Rounded.CheckCircle, contentDescription = "Complete", tint = EmeraldSafe)
                                        }
                                    }
                                    IconButton(onClick = { onDeleteReminder(r.id) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                    }
                                }
                            },
                        )
                    }
                }

                HubSection.CANVAS -> {
                    item {
                        Button(
                            onClick = onCreateBlankCanvas,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = Color(0xFF041421)),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.size(6.dp))
                            Text("New Blank Canvas", fontWeight = FontWeight.Bold)
                        }
                    }
                    items(snapshot.canvasDocs, key = { it.id }) { doc ->
                        HubCard(
                            title = "${doc.title} (${doc.format})",
                            subtitle = "${doc.content.take(100)} • ${df.format(Date(doc.updatedAtMs))}",
                            onClick = { onOpenCanvasDoc(doc) },
                            trailing = {
                                IconButton(onClick = { onDeleteCanvasDoc(doc.id) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = TextSecondary)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HubCard(
    title: String,
    subtitle: String,
    highlight: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        shape = RoundedCornerShape(16.dp),
        color = MidnightCard,
        border = BorderStroke(1.dp, if (highlight) CyanAccent.copy(alpha = 0.7f) else MidnightBorder),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, color = if (highlight) CyanAccent else TextPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, color = TextSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                }
            }
            trailing?.invoke()
        }
    }
}

@Composable
private fun HubCreatorCard(header: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MidnightSurface,
        border = BorderStroke(1.dp, MidnightBorder),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(header, color = CyanAccent, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun HubTextField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = CyanAccent,
            unfocusedBorderColor = MidnightBorder,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
        ),
    )
}
