package dev.phoneagent.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.gemini.ChatRole
import dev.phoneagent.app.gemini.ToolTraceItem
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.tools.ScreenBitmapUtils
import dev.phoneagent.app.ui.AssistantUiState
import dev.phoneagent.app.ui.UiChatItem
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

private data class QuickActionChip(
    val label: String,
    val prompt: String,
)

private val COMMUTER_QUICK_ACTIONS = listOf(
    QuickActionChip("Morning Briefing", "Run my Morning Briefing routine."),
    QuickActionChip("Weather", "What is the weather right now?"),
    QuickActionChip("Commute Mode", "Run my Commute Mode routine."),
    QuickActionChip("Battery & Net", "Check my battery level, charging state, Wi-Fi, and mobile network status."),
    QuickActionChip("Mute Media", "Mute media volume right now."),
    QuickActionChip("DND Priority", "Set Do Not Disturb to priority only."),
    QuickActionChip("Read Notifications", "Read my recent notifications and summarize anything important."),
    QuickActionChip("What's on screen?", "Read what is currently on my screen and summarize it."),
    QuickActionChip("15m Timer", "Set a 15 minute timer."),
    QuickActionChip("Flashlight", "Toggle the flashlight."),
)

@Composable
fun AssistantScreen(
    uiState: AssistantUiState,
    settings: AgentSettings,
    privilegeStatus: PrivilegeSnapshot,
    onSendMessage: (String, ByteArray?) -> Unit,
    onClearChat: () -> Unit,
    onNavigateToVoice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    var pendingPhotoBytes by remember { mutableStateOf<ByteArray?>(null) }
    val listState = rememberLazyListState()
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            pendingPhotoBytes = ScreenBitmapUtils.bitmapToScaledJpeg(
                bitmap = bitmap,
                maxDim = 1024,
                quality = 78,
                recycleInput = false,
            )
        }
    }

    LaunchedEffect(uiState.messages.size, uiState.isBusy) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBg),
    ) {
        // Top status strip
        Surface(
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (backendLabel, backendColor) = when (privilegeStatus.activeBackend) {
                        PrivilegeBackend.SHIZUKU -> "Shizuku" to EmeraldSafe
                        PrivilegeBackend.ROOT -> "Root" to AmberWarn
                        PrivilegeBackend.NONE -> "Native" to CyanAccent
                    }
                    StatusChip(text = backendLabel, accent = backendColor)

                    val secColor = when (settings.securityMode) {
                        SecurityMode.ASK_RISKY -> CyanAccent
                        SecurityMode.AUTO_AGENT -> AmberWarn
                        SecurityMode.DISABLED -> RoseRisk
                    }
                    StatusChip(text = settings.securityMode.label, accent = secColor)

                    StatusChip(text = settings.textModel, accent = TextSecondary)
                }

                if (uiState.messages.isNotEmpty()) {
                    IconButton(
                        onClick = onClearChat,
                        modifier = Modifier.size(52.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear chat",
                            tint = TextSecondary,
                        )
                    }
                }
            }
        }

        // Chat Messages
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (uiState.messages.isEmpty() && !uiState.isBusy) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        color = CyanAccent.copy(alpha = 0.12f),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.3f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier
                                .padding(18.dp)
                                .size(34.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Ready for your commute",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tap a quick action above, ask anything below, or switch to Voice for hands-free Gemini 3.8 Live.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(uiState.messages, key = { it.id }) { msg ->
                        ChatBubble(item = msg)
                    }

                    if (uiState.isBusy) {
                        item(key = "busy_indicator") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MidnightSurface,
                                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = CyanAccent,
                                    )
                                    Text(
                                        text = uiState.activeToolName?.let { "Running $it..." }
                                            ?: "Thinking...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = CyanAccent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Thumb-zone Commuter Quick Actions (hidden while keyboard is open so typing has max space)
        if (!isImeVisible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                COMMUTER_QUICK_ACTIONS.forEach { action ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, MidnightBorder),
                        modifier = Modifier
                            .heightIn(min = 56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = !uiState.isBusy) {
                                onSendMessage(action.prompt, null)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        // Thumb-zone composer
        Surface(
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                pendingPhotoBytes?.let { bytes ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            color = EmeraldSafe.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, EmeraldSafe.copy(alpha = 0.5f)),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Photo attached (${bytes.size / 1024} KB)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = EmeraldSafe,
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove photo",
                                    tint = EmeraldSafe,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable { pendingPhotoBytes = null },
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { onNavigateToVoice() },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = "Open Voice Live",
                                tint = CyanAccent,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, MidnightBorder),
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { cameraLauncher.launch(null) },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = "Attach Camera Photo",
                                tint = TextPrimary,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }

                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp, max = 180.dp),
                        placeholder = {
                            Text("Ask PhoneAgent...", color = TextSecondary)
                        },
                        minLines = 1,
                        maxLines = 6,
                        shape = RoundedCornerShape(18.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CyanAccent,
                            unfocusedBorderColor = MidnightBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedContainerColor = MidnightBg,
                            unfocusedContainerColor = MidnightBg,
                        ),
                    )

                    val canSend = (inputText.isNotBlank() || pendingPhotoBytes != null) && !uiState.isBusy
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (canSend) CyanAccent else MidnightCard,
                        modifier = Modifier
                            .size(58.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(enabled = canSend) {
                                val toSend = inputText
                                val photo = pendingPhotoBytes
                                inputText = ""
                                pendingPhotoBytes = null
                                onSendMessage(toSend, photo)
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send",
                                tint = if (canSend) Color(0xFF041421) else TextSecondary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, accent: Color) {
    Surface(
        color = accent.copy(alpha = 0.13f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun ChatBubble(item: UiChatItem) {
    val isUser = item.role == ChatRole.USER
    val bubbleColor = when {
        item.isError -> RoseRisk.copy(alpha = 0.14f)
        isUser -> Color(0xFF0D3A58)
        else -> MidnightSurface
    }
    val borderColor = when {
        item.isError -> RoseRisk.copy(alpha = 0.55f)
        isUser -> CyanAccent.copy(alpha = 0.45f)
        else -> MidnightBorder
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 6.dp,
                bottomEnd = if (isUser) 6.dp else 18.dp,
            ),
            color = bubbleColor,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier.widthIn(max = 330.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (item.isError) RoseRisk else TextPrimary,
                )

                if (item.toolTraces.isNotEmpty()) {
                    ToolTracesSection(traces = item.toolTraces)
                }

                item.modelUsed?.let { model ->
                    Text(
                        text = model,
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolTracesSection(traces: List<ToolTraceItem>) {
    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(
            color = MidnightCard,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "${traces.size} tool ${if (traces.size == 1) "call" else "calls"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = CyanAccent,
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                traces.forEach { trace ->
                    val statusColor = if (trace.ok) EmeraldSafe else RoseRisk
                    Surface(
                        color = MidnightBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MidnightBorder),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = if (trace.ok) {
                                            Icons.Rounded.CheckCircle
                                        } else {
                                            Icons.Rounded.ErrorOutline
                                        },
                                        contentDescription = null,
                                        tint = statusColor,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = trace.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = TextPrimary,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Text(
                                    text = "${trace.backend} · ${if (trace.ok) "OK" else "FAIL"}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusColor,
                                )
                            }
                            if (trace.summary.isNotBlank()) {
                                Text(
                                    text = trace.summary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
