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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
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
import dev.phoneagent.app.data.AutoAnnounceMode
import dev.phoneagent.app.data.PrivilegePreference
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.data.SiriPauseTime
import dev.phoneagent.app.data.VoiceInputMode
import dev.phoneagent.app.data.VoiceOutputRoute
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.service.FloatingAssistService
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
private val VOICE_NAME_PRESETS = listOf(
    "Kore", "Puck", "Charon", "Aoede", "Fenrir",
    "Leda", "Orus", "Zephyr", "Sulafat", "Achird",
    "Iapetus", "Gacrux", "Despina", "Vindemiatrix", "Callirrhoe", "Algenib",
)
private val SPEAK_SPEED_PRESETS = listOf("slow", "normal", "fast")
private val TRANSLATE_LANGUAGE_PRESETS = listOf(
    "off", "Turkish", "Spanish", "French", "German", "Japanese", "Korean", "Arabic", "Chinese",
)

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
    onUpdateVoiceOptions: (VoiceInputMode, VoiceOutputRoute, Boolean, Boolean, String, String, Boolean) -> Unit,
    onUpdateLockScreenAndMemory: (Boolean, Boolean, Boolean) -> Unit,
    hasHomeAssistantToken: Boolean,
    onSaveSmartHomeAndMcp: (String, String, String, String) -> Unit,
    onUpdateV06Controls: (Boolean, Boolean, AutoAnnounceMode) -> Unit = { _, _, _ -> },
    onUpdateSiriParity: (SiriPauseTime, Float, Boolean, Boolean, Boolean, Boolean, Set<String>) -> Unit = { _, _, _, _, _, _, _ -> },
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

            OutlinedTextField(
                value = voiceNameInput,
                onValueChange = { voiceNameInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Voice Name (e.g. Kore, Puck, Zephyr, Sulafat)") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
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

            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f)),
            ) {
                Text("Set as Default Digital Assistant", color = CyanAccent, fontWeight = FontWeight.SemiBold)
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
                            settings.interruptLiveResponses,
                            settings.speakSpeedLabel,
                            settings.translateLanguage,
                            settings.guidedVisionEnabled,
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
                            settings.interruptLiveResponses,
                            settings.speakSpeedLabel,
                            settings.translateLanguage,
                            settings.guidedVisionEnabled,
                        )
                    },
                )
            }

            SettingsSwitchRow(
                title = "Bus / Metro Noise Guard",
                subtitle = "Aggressive noise suppression & barge-in protection",
                checked = settings.busNoiseGuard,
                onCheckedChange = { checked ->
                    onUpdateVoiceOptions(
                        settings.voiceInputMode,
                        settings.voiceOutputRoute,
                        checked,
                        settings.interruptLiveResponses,
                        settings.speakSpeedLabel,
                        settings.translateLanguage,
                        settings.guidedVisionEnabled,
                    )
                },
            )

            SettingsSwitchRow(
                title = "Interrupt Live Responses",
                subtitle = "Allow speaking over Gemini Live to barge in immediately",
                checked = settings.interruptLiveResponses,
                onCheckedChange = { checked ->
                    onUpdateVoiceOptions(
                        settings.voiceInputMode,
                        settings.voiceOutputRoute,
                        settings.busNoiseGuard,
                        checked,
                        settings.speakSpeedLabel,
                        settings.translateLanguage,
                        settings.guidedVisionEnabled,
                    )
                },
            )

            SettingsSwitchRow(
                title = "Guided Vision by Default",
                subtitle = "Spoken cues for small labels, objects, and framing in Live camera/screen",
                checked = settings.guidedVisionEnabled,
                onCheckedChange = { checked ->
                    onUpdateVoiceOptions(
                        settings.voiceInputMode,
                        settings.voiceOutputRoute,
                        settings.busNoiseGuard,
                        settings.interruptLiveResponses,
                        settings.speakSpeedLabel,
                        settings.translateLanguage,
                        checked,
                    )
                },
            )

            Text(
                text = "Speaking Speed",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = SPEAK_SPEED_PRESETS,
                selected = settings.speakSpeedLabel,
                onSelect = { speed ->
                    onUpdateVoiceOptions(
                        settings.voiceInputMode,
                        settings.voiceOutputRoute,
                        settings.busNoiseGuard,
                        settings.interruptLiveResponses,
                        speed,
                        settings.translateLanguage,
                        settings.guidedVisionEnabled,
                    )
                },
            )

            Text(
                text = "Live Translate / Interpreter Target",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            PresetChipRow(
                presets = TRANSLATE_LANGUAGE_PRESETS,
                selected = settings.translateLanguage,
                onSelect = { lang ->
                    onUpdateVoiceOptions(
                        settings.voiceInputMode,
                        settings.voiceOutputRoute,
                        settings.busNoiseGuard,
                        settings.interruptLiveResponses,
                        settings.speakSpeedLabel,
                        lang,
                        settings.guidedVisionEnabled,
                    )
                },
            )
        }

        // 6. Lock Screen, Quick Launch, Floating Pill & Siri Controls
        SettingsCard(title = "Quick Voice, Pill & Siri Controls", icon = Icons.Rounded.RecordVoiceOver) {
            SettingsSwitchRow(
                title = "Floating 1-Tap Mic Pill",
                subtitle = "Draggable edge button to start/stop Voice Live from anywhere in 1 click",
                checked = settings.floatingBubbleEnabled,
                onCheckedChange = { enable ->
                    if (enable && !FloatingAssistService.hasOverlayPermission(context)) {
                        runCatching {
                            context.startActivity(
                                FloatingAssistService.overlayPermissionIntent(context)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    } else {
                        if (enable) FloatingAssistService.start(context) else FloatingAssistService.stop(context)
                        onUpdateV06Controls(
                            enable,
                            settings.autoStartVoiceOnShortcut,
                            settings.autoAnnounceNotifications,
                        )
                    }
                },
            )
            SettingsSwitchRow(
                title = "Auto-Start Voice on Shortcut / Tile",
                subtitle = "Immediately open mic listening when launched from Home shortcut or QS Tile",
                checked = settings.autoStartVoiceOnShortcut,
                onCheckedChange = { checked ->
                    onUpdateV06Controls(
                        settings.floatingBubbleEnabled,
                        checked,
                        settings.autoAnnounceNotifications,
                    )
                },
            )
            Text(
                text = "Announce Notifications Aloud (Siri-style)",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            AutoAnnounceMode.entries.forEach { mode ->
                RadioRow(
                    label = mode.label,
                    selected = settings.autoAnnounceNotifications == mode,
                    onClick = {
                        onUpdateV06Controls(
                            settings.floatingBubbleEnabled,
                            settings.autoStartVoiceOnShortcut,
                            mode,
                        )
                    },
                )
            }
        }

        // 7b. Siri Timing, Privacy, Breakthrough & App Exclusions
        SettingsCard(title = "Siri Timing, Privacy & Breakthrough", icon = Icons.Rounded.AccessibilityNew) {
            Text(
                text = "Siri Pause Time (VAD Silence Hangover)",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            SiriPauseTime.entries.forEach { pause ->
                RadioRow(
                    label = pause.label,
                    selected = settings.siriPauseTime == pause,
                    onClick = {
                        onUpdateSiriParity(
                            pause,
                            settings.speakRateMultiplier,
                            settings.alwaysShowRequest,
                            settings.silentResponsesOnly,
                            settings.autoSendMessages,
                            settings.reduceInterruptionsMode,
                            settings.excludedApps,
                        )
                    },
                )
            }
            Text(
                text = "Speech Rate Multiplier (Read Aloud & Reader)",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            val ratePresets = listOf("0.8x" to 0.8f, "1.0x" to 1.0f, "1.25x" to 1.25f, "1.5x" to 1.5f, "1.75x" to 1.75f)
            val currentRateLabel = ratePresets.minByOrNull { kotlin.math.abs(it.second - settings.speakRateMultiplier) }?.first ?: "1.0x"
            PresetChipRow(
                presets = ratePresets.map { it.first },
                selected = currentRateLabel,
                onSelect = { chosen ->
                    val rate = ratePresets.firstOrNull { it.first == chosen }?.second ?: 1.0f
                    onUpdateSiriParity(
                        settings.siriPauseTime,
                        rate,
                        settings.alwaysShowRequest,
                        settings.silentResponsesOnly,
                        settings.autoSendMessages,
                        settings.reduceInterruptionsMode,
                        settings.excludedApps,
                    )
                },
            )
            SettingsSwitchRow(
                title = "Always Show Request",
                subtitle = "Keep live speech transcription visible on screen while Siri/Voice responds",
                checked = settings.alwaysShowRequest,
                onCheckedChange = { checked ->
                    onUpdateSiriParity(
                        settings.siriPauseTime,
                        settings.speakRateMultiplier,
                        checked,
                        settings.silentResponsesOnly,
                        settings.autoSendMessages,
                        settings.reduceInterruptionsMode,
                        settings.excludedApps,
                    )
                },
            )
            SettingsSwitchRow(
                title = "Prefer Silent Responses (Type to Siri Mode)",
                subtitle = "Suppress automatic spoken playback unless Read Aloud or Voice Mode is explicit",
                checked = settings.silentResponsesOnly,
                onCheckedChange = { checked ->
                    onUpdateSiriParity(
                        settings.siriPauseTime,
                        settings.speakRateMultiplier,
                        settings.alwaysShowRequest,
                        checked,
                        settings.autoSendMessages,
                        settings.reduceInterruptionsMode,
                        settings.excludedApps,
                    )
                },
            )
            SettingsSwitchRow(
                title = "Automatically Send Messages",
                subtitle = "Skip extra SMS confirmation prompt when confidence is high",
                checked = settings.autoSendMessages,
                onCheckedChange = { checked ->
                    onUpdateSiriParity(
                        settings.siriPauseTime,
                        settings.speakRateMultiplier,
                        settings.alwaysShowRequest,
                        settings.silentResponsesOnly,
                        checked,
                        settings.reduceInterruptionsMode,
                        settings.excludedApps,
                    )
                },
            )
            SettingsSwitchRow(
                title = "Reduce Interruptions Focus Mode",
                subtitle = "Only urgent/time-sensitive alerts break through auto-announce and DND",
                checked = settings.reduceInterruptionsMode,
                onCheckedChange = { checked ->
                    onUpdateSiriParity(
                        settings.siriPauseTime,
                        settings.speakRateMultiplier,
                        settings.alwaysShowRequest,
                        settings.silentResponsesOnly,
                        settings.autoSendMessages,
                        checked,
                        settings.excludedApps,
                    )
                },
            )

            var newExcludedPkg by rememberSaveable { mutableStateOf("") }
            Text(
                text = "Excluded Apps (Hidden from Screen AI, Notifications & Context)",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
            )
            OutlinedTextField(
                value = newExcludedPkg,
                onValueChange = { newExcludedPkg = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Package or app name (e.g. com.whatsapp)") },
                singleLine = true,
                colors = fieldColors(),
            )
            Button(
                onClick = {
                    val pkg = newExcludedPkg.trim()
                    if (pkg.isNotEmpty()) {
                        onUpdateSiriParity(
                            settings.siriPauseTime,
                            settings.speakRateMultiplier,
                            settings.alwaysShowRequest,
                            settings.silentResponsesOnly,
                            settings.autoSendMessages,
                            settings.reduceInterruptionsMode,
                            settings.excludedApps + pkg,
                        )
                        newExcludedPkg = ""
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MidnightCard, contentColor = CyanAccent),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f)),
            ) {
                Text("Add Excluded App", fontWeight = FontWeight.SemiBold)
            }
            settings.excludedApps.sorted().forEach { pkg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MidnightCard,
                    border = BorderStroke(1.dp, MidnightBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(pkg, color = TextPrimary, style = MaterialTheme.typography.bodyMedium)
                        IconButton(
                            onClick = {
                                onUpdateSiriParity(
                                    settings.siriPauseTime,
                                    settings.speakRateMultiplier,
                                    settings.alwaysShowRequest,
                                    settings.silentResponsesOnly,
                                    settings.autoSendMessages,
                                    settings.reduceInterruptionsMode,
                                    settings.excludedApps - pkg,
                                )
                            },
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = RoseRisk)
                        }
                    }
                }
            }
        }

        // 7. Lock Screen & Personal Memory
        SettingsCard(title = "Lock Screen & Memory", icon = Icons.Rounded.Lock) {
            SettingsSwitchRow(
                title = "Show Overlay on Lock Screen",
                subtitle = "Allow Assist / Tile sheet over the lock screen for quick questions",
                checked = settings.allowLockScreenOverlay,
                onCheckedChange = { checked ->
                    onUpdateLockScreenAndMemory(
                        checked,
                        settings.allowLockScreenSensitive,
                        settings.useSavedMemory,
                    )
                },
            )
            SettingsSwitchRow(
                title = "Allow Sensitive Actions on Lock Screen",
                subtitle = "If off, calls, SMS, and state changes stay locked until phone unlock",
                checked = settings.allowLockScreenSensitive,
                onCheckedChange = { checked ->
                    onUpdateLockScreenAndMemory(
                        settings.allowLockScreenOverlay,
                        checked,
                        settings.useSavedMemory,
                    )
                },
            )
            SettingsSwitchRow(
                title = "Use Saved Memory & Past Context",
                subtitle = "Inject your Saved Info preferences into Chat & Voice prompts",
                checked = settings.useSavedMemory,
                onCheckedChange = { checked ->
                    onUpdateLockScreenAndMemory(
                        settings.allowLockScreenOverlay,
                        settings.allowLockScreenSensitive,
                        checked,
                    )
                },
            )
        }

        // 7. Smart Home (Home Assistant) & Custom Webhook/MCP
        SettingsCard(title = "Smart Home & Custom MCP", icon = Icons.Rounded.Home) {
            var haUrl by rememberSaveable(settings.homeAssistantUrl) { mutableStateOf(settings.homeAssistantUrl) }
            var haToken by rememberSaveable { mutableStateOf("") }
            var mcpUrl by rememberSaveable(settings.customMcpUrl) { mutableStateOf(settings.customMcpUrl) }
            var mcpToken by rememberSaveable { mutableStateOf("") }
            var savedConfirm by rememberSaveable { mutableStateOf(false) }

            Text(
                text = if (hasHomeAssistantToken) "Home Assistant token stored encrypted on device." else "Optional: connect local Home Assistant or custom HTTP MCP endpoint.",
                style = MaterialTheme.typography.bodySmall,
                color = if (hasHomeAssistantToken) EmeraldSafe else TextSecondary,
            )
            OutlinedTextField(
                value = haUrl,
                onValueChange = { haUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Home Assistant URL (e.g. https://ha.example.com)") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )
            OutlinedTextField(
                value = haToken,
                onValueChange = { haToken = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("New Home Assistant Long-Lived Token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )
            OutlinedTextField(
                value = mcpUrl,
                onValueChange = { mcpUrl = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Custom Webhook / MCP URL") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )
            OutlinedTextField(
                value = mcpToken,
                onValueChange = { mcpToken = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Optional Webhook Bearer Token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                shape = RoundedCornerShape(14.dp),
                colors = fieldColors(),
            )
            if (savedConfirm) {
                Text("Smart Home / MCP settings saved.", color = EmeraldSafe, style = MaterialTheme.typography.labelMedium)
            }
            Button(
                onClick = {
                    onSaveSmartHomeAndMcp(haUrl, haToken, mcpUrl, mcpToken)
                    haToken = ""
                    mcpToken = ""
                    savedConfirm = true
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MidnightCard, contentColor = CyanAccent),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f)),
            ) {
                Text("Save Smart Home / MCP Config", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MidnightCard,
        border = BorderStroke(1.dp, MidnightBorder),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable { onCheckedChange(!checked) },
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
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF032117),
                    checkedTrackColor = EmeraldSafe,
                ),
            )
        }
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
