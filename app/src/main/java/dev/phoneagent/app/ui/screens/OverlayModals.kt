package dev.phoneagent.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.phoneagent.app.security.ConfirmationDecision
import dev.phoneagent.app.security.ConfirmationRequest
import dev.phoneagent.app.security.RiskLevel
import dev.phoneagent.app.tools.PermissionPromptRequest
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
fun ConfirmationModal(
    request: ConfirmationRequest,
    onDecision: (ConfirmationDecision) -> Unit,
) {
    val riskColor = when (request.riskLevel) {
        RiskLevel.CRITICAL -> RoseRisk
        RiskLevel.HIGH -> Color(0xFFFB923C)
        RiskLevel.MODERATE -> AmberWarn
        RiskLevel.SAFE -> EmeraldSafe
    }

    Dialog(
        onDismissRequest = { onDecision(ConfirmationDecision.DENY) },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(24.dp),
            color = MidnightSurface,
            border = BorderStroke(1.dp, riskColor.copy(alpha = 0.55f)),
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Surface(
                        color = riskColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, riskColor.copy(alpha = 0.5f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = riskColor,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "${request.riskLevel.name} RISK",
                                style = MaterialTheme.typography.labelMedium,
                                color = riskColor,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    Surface(
                        color = MidnightCard,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MidnightBorder),
                    ) {
                        Text(
                            text = request.backendLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = CyanAccent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Confirm Action",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                    Text(
                        text = request.actionName,
                        style = MaterialTheme.typography.titleMedium,
                        color = CyanAccent,
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MidnightBg, RoundedCornerShape(14.dp))
                        .border(1.dp, MidnightBorder, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        text = request.commandOrDetail,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            color = TextPrimary,
                        ),
                    )
                }

                if (request.reason.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp),
                        )
                        Text(
                            text = request.reason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { onDecision(ConfirmationDecision.ALLOW_ONCE) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanAccent,
                            contentColor = Color(0xFF041421),
                        ),
                    ) {
                        Text(
                            text = "Allow Once",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onDecision(ConfirmationDecision.DENY) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, RoseRisk.copy(alpha = 0.7f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = RoseRisk),
                        ) {
                            Text(
                                text = "Deny",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }

                        OutlinedButton(
                            onClick = { onDecision(ConfirmationDecision.ALLOW_SESSION) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, EmeraldSafe.copy(alpha = 0.65f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = EmeraldSafe),
                        ) {
                            Text(
                                text = "Allow Session",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PermissionPromptModal(
    request: PermissionPromptRequest,
    onGrantClick: () -> Unit,
    onDenyClick: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDenyClick,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(24.dp),
            color = MidnightSurface,
            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.5f)),
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        color = CyanAccent.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier
                                .padding(10.dp)
                                .size(24.dp),
                        )
                    }
                    Text(
                        text = request.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                }

                Text(
                    text = request.rationale,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextSecondary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDenyClick,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MidnightBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    ) {
                        Text("Deny", fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = onGrantClick,
                        modifier = Modifier
                            .weight(1.4f)
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanAccent,
                            contentColor = Color(0xFF041421),
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Grant Permission", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
