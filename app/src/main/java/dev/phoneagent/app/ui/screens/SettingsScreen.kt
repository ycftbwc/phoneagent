package dev.phoneagent.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockReset
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.PrivilegePreference
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.data.VoiceInputMode
import dev.phoneagent.app.data.VoiceOutputRoute
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.tools.PermissionStatusSummary
import dev.phoneagent.app.ui.AssistantUiState
import dev.phoneagent.app.ui.theme.CyanAccent
import dev.phoneagent.app.ui.theme.EmeraldSafe
import dev.phoneagent.app.ui.theme.MidnightBg
import dev.phoneagent.app.ui.theme.MidnightBorder
import dev.phoneagent.app.ui.theme.MidnightCard
import dev.phoneagent.app.ui.theme.MidnightSurface
import dev.phoneagent.app.ui.theme.RoseRisk
import dev.phoneagent.app.ui.theme.TextPrimary
import dev.phoneagent.app.ui.theme.TextSecondary

private val TEXT_MODEL_PRESETS = listOf("gemini-flash-lite-latest", "gemini-3.8-flash")
private val TEXT_THINKING_PRESETS = listOf("minimal", "low", "medium", "high")
private val LIVE_MODEL_PRESETS = listOf("gemini-3.8-live", "gemini-3.8-live-extended-thinking", "gemini-4-live")
private val LIVE_THINKING_PRESETS = listOf("LOW", "MEDIUM", "HIGH")
private val VOICE_NAME_PRESETS = listOf("Kore", "Puck", "Charon", "Aoede", "Fenrir")

@Composable
fun SettingsScreen(
    settings: AgentSettings,
    uiState: AssistantUiState,
    apiKeyPresent: Boolean,
    privilegeStatus: PrivilegeSnapshot,
    permissionSummary: PermissionStatusSummary,
    permissionStatusNote: String?,
    onSaveAndTestApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    onUpdateModels: (String, String, String) -> Unit,
    onUpdateThinkingLevels: (String, String) -> Unit,
    onUpdatePrivilegePreference: (PrivilegePreference) -> Unit,
    onRefreshPrivileges: () -> Unit,
    onRequestShizuku: () -> Unit,
    onGrantAllPermissions: () -> Unit,
    onUpdateSecurityMode: (SecurityMode) -> Unit,
    onClearSessionApprovals: () -> Unit,
    onUpdateVoiceOptions: (VoiceInputMode, VoiceOutputRoute, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    var keyInput by rememberSaveable { mutableStateOf("") }
    var showKey by rememberSaveable { mutableStateOf(false) }

    var textModelInput by rememberSaveable { mutableStateOf(settings.textModel) }
    var liveModelInput by rememberSaveable { mutableStateOf(settings.liveModel) }
    var voiceNameInput by rememberSaveable { mutableStateOf(settings.voiceName) }

    LaunchedEffect(settings.textModel, settings.liveModel, settings.voiceName) {
        textModelInput = settings.textModel
        liveModelInput = settings.liveModel
        voiceNameInput = settings.voiceName
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "Settings",
            style = MaterialTheme.typography.titleLarge,
            color = TextPrimary,
        )

        // 1. Gemini API Key
        SettingsCard(title = "Gemini API Key", icon = Icons.Rounded.Key) {
            if (apiKeyPresent) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = EmeraldSafe,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Encrypted API key stored on device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = EmeraldSafe,
                    )
                }
            }

            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("New Gemini API Key") },
                singleLine = true,
                visualTransformation = if (showKey) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showKey) "Hide" else "Show",
                        )
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )

            uiState.keyTestResult?.let { msg ->
                val ok = msg.startsWith("Connected:")
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ok) EmeraldSafe else RoseRisk,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { onSaveAndTestApiKey(keyInput) },
                    enabled = keyInput.isNotBlank() && !uiState.isTestingKey,
                    modifier = Modifier
                        .weight(1.4f)
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanAccent,
                        contentColor = Color(0xFF041421),
                    ),
                ) {
                    if (uiState.isTestingKey) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFF041421),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Testing...", fontWeight = FontWeight.Bold)
                    } else {
                        Text("Test & Save", fontWeight = FontWeight.Bold)
                    }
                }

                OutlinedButton(
                    onClick = {
                        keyInput = ""
                        onClearApiKey()
                    },
                    enabled = apiKeyPresent,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, RoseRisk.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoseRisk),
                ) {
                    Text("Clear", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // 2. Model Configuration
        SettingsCard(title = "Gemini Models & Voice", icon = Icons.Rounded.Tune) {
            Text(
                text = "Text Chat Model",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = TEXT_MODEL_PRESETS,
                selected = textModelInput,
                onSelect = {
                    textModelInput = it
                    onUpdateModels(it, liveModelInput, voiceNameInput)
                },
            )
            OutlinedTextField(
                value = textModelInput,
                onValueChange = { textModelInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Custom Text Model") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )

            Text(
                text = "Text Thinking Level (Flash Lite & Flash)",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = TEXT_THINKING_PRESETS,
                selected = settings.textThinkingLevel,
                onSelect = { level ->
                    onUpdateThinkingLevels(level, settings.liveThinkingLevel)
                },
            )

            Text(
                text = "Live Voice Model",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = LIVE_MODEL_PRESETS,
                selected = liveModelInput,
                onSelect = {
                    liveModelInput = it
                    onUpdateModels(textModelInput, it, voiceNameInput)
                },
            )
            OutlinedTextField(
                value = liveModelInput,
                onValueChange = { liveModelInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Custom Live Model") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )

            Text(
                text = "Live Extended Thinking Level",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = LIVE_THINKING_PRESETS,
                selected = settings.liveThinkingLevel,
                onSelect = { level ->
                    onUpdateThinkingLevels(settings.textThinkingLevel, level)
                },
            )

            Text(
                text = "Voice Preset",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = VOICE_NAME_PRESETS,
                selected = voiceNameInput,
                onSelect = {
                    voiceNameInput = it
                    onUpdateModels(textModelInput, liveModelInput, it)
                },
            )

            Button(
                onClick = { onUpdateModels(textModelInput, liveModelInput, voiceNameInput) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MidnightCard,
                    contentColor = CyanAccent,
                ),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f)),
            ) {
                Text("Apply Model Settings", fontWeight = FontWeight.Bold)
            }
        }

        // 3. Privilege Backend & System Services
        SettingsCard(title = "Privilege & System Access", icon = Icons.Rounded.Terminal) {
            Text(
                text = "Active: ${privilegeStatus.identityLabel}",
                style = MaterialTheme.typography.bodyMedium,
                color = CyanAccent,
                fontWeight = FontWeight.SemiBold,
            )

            PrivilegePreference.entries.forEach { pref ->
                val selected = settings.privilegePreference == pref
                RadioRow(
                    label = pref.label,
                    selected = selected,
                    onClick = { onUpdatePrivilegePreference(pref) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onRefreshPrivileges,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MidnightBorder),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Probe Root / Refresh")
                }

                if (privilegeStatus.shizuku.running && !privilegeStatus.shizuku.permissionGranted) {
                    Button(
                        onClick = onRequestShizuku,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldSafe,
                            contentColor = Color(0xFF032117),
                        ),
                    ) {
                        Text("Grant Shizuku", fontWeight = FontWeight.Bold)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MidnightBorder),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AccessibilityNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Accessibility")
                }

                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 54.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MidnightBorder),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsActive,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Notifications")
                }
            }

            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                                data = Uri.parse("package:${context.packageName}")
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MidnightBorder),
            ) {
                val overlayGranted = Settings.canDrawOverlays(context)
                Text(
                    text = if (overlayGranted) {
                        "Display Over Other Apps: Enabled (Background launches OK)"
                    } else {
                        "Enable Display Over Other Apps (for Background Launches)"
                    },
                    fontWeight = FontWeight.SemiBold,
                )
            }

            // One-tap Grant All Permissions section
            Text(
                text = "Permissions Active: ${permissionSummary.totalGranted} / ${permissionSummary.totalCount} " +
                    "(Runtime ${permissionSummary.runtimeGranted}/${permissionSummary.runtimeTotal})",
                style = MaterialTheme.typography.bodyMedium,
                color = if (permissionSummary.totalGranted == permissionSummary.totalCount) {
                    EmeraldSafe
                } else {
                    TextSecondary
                },
                fontWeight = FontWeight.SemiBold,
            )

            if (!permissionStatusNote.isNullOrBlank()) {
                Text(
                    text = permissionStatusNote,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CyanAccent,
                )
            }

            Button(
                onClick = onGrantAllPermissions,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldSafe,
                    contentColor = Color(0xFF032117),
                ),
            ) {
                Text(
                    text = "Give All Permissions",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // 4. Security Mode
        SettingsCard(title = "Security Mode", icon = Icons.Rounded.Security) {
            SecurityMode.entries.forEach { mode ->
                val selected = settings.securityMode == mode
                RadioRow(
                    label = mode.label,
                    subtitle = mode.description,
                    selected = selected,
                    onClick = { onUpdateSecurityMode(mode) },
                )
            }

            OutlinedButton(
                onClick = onClearSessionApprovals,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MidnightBorder),
            ) {
                Icon(
                    imageVector = Icons.Rounded.LockReset,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Clear Session Approvals")
            }
        }

        // 5. Commuter Voice Settings
        SettingsCard(title = "Commuter Voice", icon = Icons.Rounded.RecordVoiceOver) {
            Text(
                text = "Input Mode",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            VoiceInputMode.entries.forEach { inputMode ->
                RadioRow(
                    label = inputMode.label,
                    selected = settings.voiceInputMode == inputMode,
                    onClick = {
                        onUpdateVoiceOptions(
                            inputMode,
                            settings.voiceOutputRoute,
                            settings.busNoiseGuard,
                        )
                    },
                )
            }

            Text(
                text = "Audio Output Route",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            VoiceOutputRoute.entries.forEach { route ->
                RadioRow(
                    label = route.label,
                    selected = settings.voiceOutputRoute == route,
                    onClick = {
                        onUpdateVoiceOptions(
                            settings.voiceInputMode,
                            route,
                            settings.busNoiseGuard,
                        )
                    },
                )
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MidnightCard,
                border = BorderStroke(1.dp, MidnightBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable {
                        onUpdateVoiceOptions(
                            settings.voiceInputMode,
                            settings.voiceOutputRoute,
                            !settings.busNoiseGuard,
                        )
                    },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Bus / Metro Noise Guard",
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Aggressive noise suppression & barge-in protection",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                    }
                    Switch(
                        checked = settings.busNoiseGuard,
                        onCheckedChange = { checked ->
                            onUpdateVoiceOptions(
                                settings.voiceInputMode,
                                settings.voiceOutputRoute,
                                checked,
                            )
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color(0xFF032117),
                            checkedTrackColor = EmeraldSafe,
                        ),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MidnightSurface,
        border = BorderStroke(1.dp, MidnightBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CyanAccent,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                )
            }
            content()
        }
    }
}

@Composable
private fun PresetChipRow(
    presets: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        presets.forEach { item ->
            val isSelected = selected == item
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) CyanAccent.copy(alpha = 0.16f) else MidnightCard,
                border = BorderStroke(
                    1.dp,
                    if (isSelected) CyanAccent else MidnightBorder,
                ),
                modifier = Modifier
                    .heightIn(min = 54.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelect(item) },
            ) {
                Text(
                    text = item,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isSelected) CyanAccent else TextPrimary,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
        }
    }
}

@Composable
private fun RadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) CyanAccent.copy(alpha = 0.12f) else MidnightCard,
        border = BorderStroke(1.dp, if (selected) CyanAccent else MidnightBorder),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadioButton(
                selected = selected,
                onClick = onClick,
                colors = RadioButtonDefaults.colors(selectedColor = CyanAccent),
            )
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = CyanAccent,
    unfocusedBorderColor = MidnightBorder,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary,
    focusedContainerColor = MidnightBg,
    unfocusedContainerColor = MidnightBg,
)
