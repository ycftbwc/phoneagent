package dev.phoneagent.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.SecurityMode
import dev.phoneagent.app.privilege.PrivilegeBackend
import dev.phoneagent.app.privilege.PrivilegeSnapshot
import dev.phoneagent.app.ui.AssistantUiState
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

@Composable
fun OnboardingScreen(
    settings: AgentSettings,
    uiState: AssistantUiState,
    apiKeyPresent: Boolean,
    privilegeStatus: PrivilegeSnapshot,
    onRefreshPrivileges: () -> Unit,
    onRequestShizuku: () -> Unit,
    onTestAndContinue: (String) -> Unit,
    onSaveWithoutTesting: (String) -> Unit,
    onContinueIfConfigured: () -> Unit,
    onSelectSecurityMode: (SecurityMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    var apiKeyInput by rememberSaveable { mutableStateOf("") }
    var showKey by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header & Value Prop
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                color = CyanAccent.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.35f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "COMMUTER-FIRST ON-DEVICE AGENT",
                        style = MaterialTheme.typography.labelMedium,
                        color = CyanAccent,
                    )
                }
            }

            Text(
                text = "PhoneAgent Setup",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
            )

            Text(
                text = "One-handed Android assistant combining Shizuku/Root shell power, Native Android tools, Gemini Flash Lite text chat, and Gemini 3.8 Live Voice.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        }

        // Privilege Status Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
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
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = CyanAccent,
                    )
                    Text(
                        text = "Privilege Backends",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                    )
                }

                val backendBadgeColor = when (privilegeStatus.activeBackend) {
                    PrivilegeBackend.SHIZUKU -> EmeraldSafe
                    PrivilegeBackend.ROOT -> AmberWarn
                    PrivilegeBackend.NONE -> TextSecondary
                }

                Surface(
                    color = MidnightCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MidnightBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Active: ${privilegeStatus.identityLabel}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = backendBadgeColor,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val shizukuText = when {
                            !privilegeStatus.shizuku.available -> "Shizuku: Not installed / unavailable"
                            !privilegeStatus.shizuku.running -> "Shizuku: Installed, service not running"
                            !privilegeStatus.shizuku.permissionGranted -> "Shizuku: Running (permission needed)"
                            else -> "Shizuku: Ready (${privilegeStatus.shizuku.identity ?: "granted"})"
                        }
                        Text(
                            text = shizukuText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                        val rootText = when {
                            privilegeStatus.root.verified -> "Root: Verified (${privilegeStatus.root.flavor ?: "su"})"
                            privilegeStatus.root.available -> "Root: su binary found (${privilegeStatus.root.flavor ?: "su"})"
                            else -> "Root: Not detected"
                        }
                        Text(
                            text = rootText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                    }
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
                        Text("Refresh")
                    }

                    if (privilegeStatus.shizuku.running && !privilegeStatus.shizuku.permissionGranted) {
                        Button(
                            onClick = onRequestShizuku,
                            modifier = Modifier
                                .weight(1.2f)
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
            }
        }

        // Gemini API Key Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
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
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = CyanAccent,
                    )
                    Text(
                        text = "Gemini API Key",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                    )
                }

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
                            text = "An API key is already saved securely on this device.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EmeraldSafe,
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Paste Gemini API key (AIza...)") },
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
                                contentDescription = if (showKey) "Hide key" else "Show key",
                            )
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanAccent,
                        unfocusedBorderColor = MidnightBorder,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                    ),
                    shape = RoundedCornerShape(14.dp),
                )

                uiState.keyTestResult?.let { msg ->
                    val isOk = msg.startsWith("Connected:")
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isOk) EmeraldSafe else RoseRisk,
                    )
                }

                Button(
                    onClick = { onTestAndContinue(apiKeyInput) },
                    enabled = !uiState.isTestingKey && apiKeyInput.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanAccent,
                        contentColor = Color(0xFF041421),
                    ),
                ) {
                    if (uiState.isTestingKey) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp,
                            color = Color(0xFF041421),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Testing Key...", fontWeight = FontWeight.Bold)
                    } else {
                        Text("Test & Continue", fontWeight = FontWeight.Bold)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { onSaveWithoutTesting(apiKeyInput) },
                        enabled = apiKeyInput.isNotBlank() && !uiState.isTestingKey,
                        modifier = Modifier.heightIn(min = 52.dp),
                    ) {
                        Text("Save without testing", color = TextSecondary)
                    }

                    if (apiKeyPresent) {
                        TextButton(
                            onClick = onContinueIfConfigured,
                            modifier = Modifier.heightIn(min = 52.dp),
                        ) {
                            Text("Continue", color = CyanAccent, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // Security Mode Selector
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MidnightSurface,
            border = BorderStroke(1.dp, MidnightBorder),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = CyanAccent,
                    )
                    Text(
                        text = "Default Security Mode",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                    )
                }

                SecurityMode.entries.forEach { mode ->
                    val selected = settings.securityMode == mode
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) CyanAccent.copy(alpha = 0.12f) else MidnightCard,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) CyanAccent else MidnightBorder,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .clickable { onSelectSecurityMode(mode) },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onSelectSecurityMode(mode) },
                                colors = RadioButtonDefaults.colors(selectedColor = CyanAccent),
                            )
                            Column {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = mode.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}
