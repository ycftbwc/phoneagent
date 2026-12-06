package dev.phoneagent.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headset
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.NoiseControlOff
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.StopScreenShare
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.phoneagent.app.data.AgentSettings
import dev.phoneagent.app.data.VoiceInputMode
import dev.phoneagent.app.data.VoiceOutputRoute
import dev.phoneagent.app.tools.ScreenBitmapUtils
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
import dev.phoneagent.app.voice.VoiceCameraStreamer
import dev.phoneagent.app.voice.VoiceConnectionState
import dev.phoneagent.app.voice.VoiceUiState

private val VOICE_QUICK_TEXTS = listOf(
    "Battery & net status?",
    "Read my notifications",
    "Speak faster",
    "Speak slower",
    "Mute media",
    "What's on my calendar today?",
)

@Composable
fun VoiceScreen(
    voiceState: VoiceUiState,
    settings: AgentSettings,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onToggleMute: () -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    onSendVoiceText: (String) -> Unit,
    onUpdateVoiceOptions: (VoiceInputMode, VoiceOutputRoute, Boolean) -> Unit,
    hasZeroPromptScreenCapture: () -> Boolean,
    onCreateMediaProjectionIntent: () -> Intent,
    onStartScreenShareDirect: () -> Unit,
    onStopScreenShare: () -> Unit,
    onAttachMediaProjectionAndShare: (Int, Intent) -> Unit,
    onSendVoiceCameraFrame: (ByteArray) -> Unit,
    onSendVoiceCameraStreamFrame: (ByteArray) -> Unit,
    onSetCameraStreaming: (Boolean, Boolean) -> Unit,
    onToggleGuidedVision: () -> Unit,
    onInterruptLiveOutput: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var quickText by rememberSaveable { mutableStateOf("") }
    var permissionDeniedNote by rememberSaveable { mutableStateOf<String?>(null) }
    var torchEnabled by rememberSaveable { mutableStateOf(false) }

    val cameraStreamer = remember(context) { VoiceCameraStreamer(context.applicationContext) }
    DisposableEffect(cameraStreamer) {
        onDispose {
            cameraStreamer.shutdown()
        }
    }

    val isLive = voiceState.connectionState == VoiceConnectionState.LIVE
    val isConnecting = voiceState.connectionState == VoiceConnectionState.CONNECTING

    LaunchedEffect(isLive, voiceState.cameraStreaming, voiceState.useFrontCamera, torchEnabled) {
        if (isLive && voiceState.cameraStreaming) {
            cameraStreamer.start(
                lifecycleOwner = lifecycleOwner,
                useFrontCamera = voiceState.useFrontCamera,
                torchEnabled = torchEnabled,
                onFrameJpeg = { bytes -> onSendVoiceCameraStreamFrame(bytes) },
                onError = { err ->
                    permissionDeniedNote = err
                    onSetCameraStreaming(false, voiceState.useFrontCamera)
                },
            )
        } else {
            torchEnabled = false
            cameraStreamer.stop()
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            permissionDeniedNote = null
            onSetCameraStreaming(true, voiceState.useFrontCamera)
        } else {
            permissionDeniedNote = "Camera permission is required for Live Camera streaming."
        }
    }

    val cameraSnapLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            val jpeg = ScreenBitmapUtils.bitmapToScaledJpeg(
                bitmap = bitmap,
                maxDim = 960,
                quality = 75,
                recycleInput = false,
            )
            onSendVoiceCameraFrame(jpeg)
        }
    }

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            permissionDeniedNote = null
            onAttachMediaProjectionAndShare(result.resultCode, data)
        } else {
            permissionDeniedNote = "Screen capture consent was cancelled."
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            permissionDeniedNote = null
            onStartVoice()
        } else {
            permissionDeniedNote = "Microphone permission is required for Gemini Live Voice."
        }
    }

    fun launchWithPermissions() {
        val needed = buildList {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isEmpty()) {
            permissionDeniedNote = null
            onStartVoice()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MidnightBg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Top Header & Commuter Audio Quick Toggles
        Surface(
            color = MidnightSurface,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, MidnightBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (stateText, stateColor) = when (voiceState.connectionState) {
                        VoiceConnectionState.IDLE -> "IDLE" to TextSecondary
                        VoiceConnectionState.CONNECTING -> "CONNECTING..." to AmberWarn
                        VoiceConnectionState.LIVE -> "LIVE" to EmeraldSafe
                        VoiceConnectionState.ERROR -> "ERROR" to RoseRisk
                    }
                    Surface(
                        color = stateColor.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, stateColor.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            text = stateText,
                            style = MaterialTheme.typography.labelMedium,
                            color = stateColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }

                    if (isLive || isConnecting) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = RoseRisk.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, RoseRisk.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onStopVoice() },
                        ) {
                            Text(
                                text = "1-Tap Close",
                                style = MaterialTheme.typography.labelMedium,
                                color = RoseRisk,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    Text(
                        text = "${settings.liveModel} · ${settings.voiceName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = CyanAccent,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Bus Noise Guard toggle
                    val guardOn = settings.busNoiseGuard
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (guardOn) EmeraldSafe.copy(alpha = 0.14f) else MidnightCard,
                        border = BorderStroke(
                            1.dp,
                            if (guardOn) EmeraldSafe.copy(alpha = 0.5f) else MidnightBorder,
                        ),
                        modifier = Modifier
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onUpdateVoiceOptions(
                                    settings.voiceInputMode,
                                    settings.voiceOutputRoute,
                                    !guardOn,
                                )
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NoiseControlOff,
                                contentDescription = null,
                                tint = if (guardOn) EmeraldSafe else TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (guardOn) "Bus Noise Guard: ON" else "Bus Noise Guard: OFF",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (guardOn) EmeraldSafe else TextSecondary,
                            )
                        }
                    }

                    // Output route toggle
                    val isSpeaker = settings.voiceOutputRoute == VoiceOutputRoute.SPEAKER
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                        modifier = Modifier
                            .heightIn(min = 54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                val nextRoute = if (isSpeaker) {
                                    VoiceOutputRoute.AUTO
                                } else {
                                    VoiceOutputRoute.SPEAKER
                                }
                                onUpdateVoiceOptions(
                                    settings.voiceInputMode,
                                    nextRoute,
                                    settings.busNoiseGuard,
                                )
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (isSpeaker) Icons.Rounded.VolumeUp else Icons.Rounded.Headset,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = settings.voiceOutputRoute.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary,
                            )
                        }
                    }

                    // Live Visual Screen Share toggle
                    val sharing = voiceState.screenSharing
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (sharing) CyanAccent.copy(alpha = 0.18f) else MidnightCard,
                        border = BorderStroke(
                            1.dp,
                            if (sharing) CyanAccent else MidnightBorder,
                        ),
                        modifier = Modifier
                            .heightIn(min = 54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isLive) {
                                if (sharing) {
                                    onStopScreenShare()
                                } else if (hasZeroPromptScreenCapture()) {
                                    onStartScreenShareDirect()
                                } else {
                                    mediaProjectionLauncher.launch(onCreateMediaProjectionIntent())
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (sharing) Icons.Rounded.StopScreenShare else Icons.Rounded.ScreenShare,
                                contentDescription = null,
                                tint = if (sharing) CyanAccent else if (isLive) TextPrimary else TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = when {
                                    sharing && !voiceState.screenShareSource.isNullOrBlank() ->
                                        "Screen: ${voiceState.screenShareSource}"
                                    sharing -> "Screen: ON"
                                    else -> "Share Screen"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (sharing) CyanAccent else if (isLive) TextPrimary else TextSecondary,
                            )
                        }
                    }

                    // Continuous Live Camera Streaming toggle (CameraX)
                    val camOn = voiceState.cameraStreaming
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (camOn) EmeraldSafe.copy(alpha = 0.16f) else MidnightCard,
                        border = BorderStroke(1.dp, if (camOn) EmeraldSafe else MidnightBorder),
                        modifier = Modifier
                            .heightIn(min = 54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isLive) {
                                if (camOn) {
                                    onSetCameraStreaming(false, voiceState.useFrontCamera)
                                } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    onSetCameraStreaming(true, voiceState.useFrontCamera)
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = if (camOn) Icons.Rounded.VideocamOff else Icons.Rounded.Videocam,
                                contentDescription = null,
                                tint = if (camOn) EmeraldSafe else if (isLive) CyanAccent else TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (camOn) "Live Cam: ON" else "Live Camera",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (camOn) EmeraldSafe else if (isLive) TextPrimary else TextSecondary,
                            )
                        }
                    }

                    if (camOn) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MidnightCard,
                            border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .heightIn(min = 54.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSetCameraStreaming(true, !voiceState.useFrontCamera) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Rounded.Cameraswitch, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                                Text(if (voiceState.useFrontCamera) "Front" else "Rear", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                            }
                        }

                        if (!voiceState.useFrontCamera) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (torchEnabled) AmberWarn.copy(alpha = 0.2f) else MidnightCard,
                                border = BorderStroke(1.dp, if (torchEnabled) AmberWarn else MidnightBorder),
                                modifier = Modifier
                                    .heightIn(min = 54.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        val next = !torchEnabled
                                        torchEnabled = next
                                        cameraStreamer.setTorch(next)
                                    },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(Icons.Rounded.FlashlightOn, contentDescription = null, tint = if (torchEnabled) AmberWarn else TextSecondary, modifier = Modifier.size(18.dp))
                                    Text("Torch", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                                }
                            }
                        }
                    }

                    // Guided Vision Accessibility Toggle
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (voiceState.guidedVisionActive) CyanAccent.copy(alpha = 0.16f) else MidnightCard,
                        border = BorderStroke(1.dp, if (voiceState.guidedVisionActive) CyanAccent else MidnightBorder),
                        modifier = Modifier
                            .heightIn(min = 54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isLive) { onToggleGuidedVision() },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Rounded.Visibility, contentDescription = null, tint = if (voiceState.guidedVisionActive) CyanAccent else TextSecondary, modifier = Modifier.size(18.dp))
                            Text(
                                text = if (voiceState.guidedVisionActive) "Guided Vision: ON" else "Guided Vision",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (voiceState.guidedVisionActive) CyanAccent else TextSecondary,
                            )
                        }
                    }

                    // Camera Snap for Live Vision
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MidnightCard,
                        border = BorderStroke(1.dp, MidnightBorder),
                        modifier = Modifier
                            .heightIn(min = 54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isLive) {
                                cameraSnapLauncher.launch(null)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                tint = if (isLive) CyanAccent else TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Snap Camera",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isLive) TextPrimary else TextSecondary,
                            )
                        }
                    }
                }
            }
        }

        // Error or permission note
        val bannerError = permissionDeniedNote ?: voiceState.errorMessage
        if (!bannerError.isNullOrBlank()) {
            Surface(
                color = RoseRisk.copy(alpha = 0.14f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, RoseRisk.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = bannerError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = RoseRisk,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        // Central Interactive Voice Orb + Transcripts
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            val targetScale = when {
                voiceState.assistantSpeaking -> 1.14f
                isLive && !voiceState.muted -> 1f + (voiceState.micLevel.coerceIn(0f, 1f) * 0.24f)
                isConnecting -> 1.05f
                else -> 1f
            }
            val animatedScale by animateFloatAsState(
                targetValue = targetScale,
                animationSpec = tween(durationMillis = 130),
                label = "voiceOrbScale",
            )

            val orbColor = when {
                voiceState.assistantSpeaking -> EmeraldSafe
                voiceState.assistantThinking -> AmberWarn
                isLive && voiceState.muted -> AmberWarn
                isLive -> CyanAccent
                isConnecting -> AmberWarn
                else -> Color(0xFF1E3A5F)
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(176.dp)
                    .scale(animatedScale)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                orbColor.copy(alpha = 0.45f),
                                orbColor.copy(alpha = 0.14f),
                                Color.Transparent,
                            )
                        )
                    )
                    .clickable {
                        if (isLive || isConnecting) {
                            onStopVoice()
                        } else {
                            launchWithPermissions()
                        }
                    },
            ) {
                Surface(
                    shape = CircleShape,
                    color = MidnightCard,
                    border = BorderStroke(2.dp, orbColor),
                    modifier = Modifier.size(124.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            imageVector = when {
                                voiceState.assistantSpeaking -> Icons.Rounded.GraphicEq
                                isLive && voiceState.muted -> Icons.Rounded.MicOff
                                isLive -> Icons.Rounded.Mic
                                else -> Icons.Rounded.Mic
                            },
                            contentDescription = if (isLive) "Stop Live Voice" else "Start Live Voice",
                            tint = orbColor,
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when {
                                isConnecting -> "Connecting"
                                voiceState.assistantSpeaking -> "Tap to Interrupt"
                                voiceState.assistantThinking -> "Thinking..."
                                isLive -> "Tap to Stop"
                                else -> "Tap to Start"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary,
                        )
                    }
                }
            }

            if (isLive && voiceState.assistantSpeaking) {
                OutlinedButton(
                    onClick = onInterruptLiveOutput,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.6f)),
                ) {
                    Text("Tap to Interrupt Response", color = AmberWarn, style = MaterialTheme.typography.labelMedium)
                }
            }

            if (voiceState.lastToolNote.isNotBlank()) {
                Surface(
                    color = MidnightCard,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Build,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = voiceState.lastToolNote,
                            style = MaterialTheme.typography.bodyMedium,
                            color = CyanAccent,
                        )
                    }
                }
            }

            // Live User Transcript
            TranscriptCard(
                title = "You",
                text = voiceState.liveUserTranscript.ifBlank {
                    if (isLive) "Listening..." else "Start a session to speak with PhoneAgent"
                },
                accent = CyanAccent,
            )

            // Live Assistant Transcript
            TranscriptCard(
                title = "PhoneAgent Live",
                text = voiceState.liveAssistantTranscript.ifBlank {
                    if (isLive) "Ready for your command..." else "Live responses will appear here"
                },
                accent = EmeraldSafe,
            )
        }

        // Bottom Thumb-Zone Controls
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (isLive && settings.voiceInputMode == VoiceInputMode.PUSH_TO_TALK) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (voiceState.pushToTalkPressed) EmeraldSafe else CyanAccent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 76.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    onPushToTalkChanged(true)
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        onPushToTalkChanged(false)
                                    }
                                }
                            )
                        },
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = if (voiceState.pushToTalkPressed) {
                                "Listening... Release to Send"
                            } else {
                                "Hold to Talk"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFF041421),
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onToggleMute,
                    enabled = isLive,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 60.dp),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(
                        1.dp,
                        if (voiceState.muted) AmberWarn else MidnightBorder,
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (voiceState.muted) AmberWarn else TextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = if (voiceState.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (voiceState.muted) "Unmute" else "Mute",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Button(
                    onClick = {
                        if (isLive || isConnecting) onStopVoice() else launchWithPermissions()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 60.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isLive || isConnecting) RoseRisk else CyanAccent,
                        contentColor = if (isLive || isConnecting) Color(0xFF2A0710) else Color(0xFF041421),
                    ),
                ) {
                    Icon(
                        imageVector = if (isLive || isConnecting) Icons.Rounded.Stop else Icons.Rounded.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isLive || isConnecting) "Stop" else "Start Live",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Silent / crowded train quick text injection
            if (isLive) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VOICE_QUICK_TEXTS.forEach { preset ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MidnightCard,
                            border = BorderStroke(1.dp, MidnightBorder),
                            modifier = Modifier
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSendVoiceText(preset) },
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = quickText,
                        onValueChange = { quickText = it },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp),
                        placeholder = { Text("Type silently to Live session...", color = TextSecondary) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CyanAccent,
                            unfocusedBorderColor = MidnightBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary,
                            focusedContainerColor = MidnightSurface,
                            unfocusedContainerColor = MidnightSurface,
                        ),
                    )
                    val canInject = quickText.isNotBlank()
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (canInject) CyanAccent else MidnightCard,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = canInject) {
                                val text = quickText
                                quickText = ""
                                onSendVoiceText(text)
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "Send to Live",
                                tint = if (canInject) Color(0xFF041421) else TextSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TranscriptCard(
    title: String,
    text: String,
    accent: Color,
) {
    Surface(
        color = MidnightSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MidnightBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = TextPrimary,
            )
        }
    }
}
