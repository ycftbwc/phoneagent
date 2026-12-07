package dev.phoneagent.app.data

import kotlinx.serialization.Serializable

enum class SecurityMode(val label: String, val description: String) {
    ASK_RISKY(
        label = "Ask on risky",
        description = "Safe & whitelisted actions run instantly; risky commands ask first."
    ),
    AUTO_AGENT(
        label = "Auto (agent decides)",
        description = "Whitelisted commands run automatically; agent prompts when a command looks risky."
    ),
    DISABLED(
        label = "No prompts",
        description = "Execute all actions without confirmation prompts (still logged)."
    ),
}

enum class PrivilegePreference(val label: String) {
    AUTO_SHIZUKU_FIRST("Auto (Shizuku first)"),
    AUTO_ROOT_FIRST("Auto (Root first)"),
    SHIZUKU_ONLY("Shizuku only"),
    ROOT_ONLY("Root only"),
    NATIVE_ONLY("Native Android only"),
}

enum class VoiceInputMode(val label: String) {
    HANDS_FREE("Hands-free VAD"),
    PUSH_TO_TALK("Push to talk"),
}

enum class VoiceOutputRoute(val label: String) {
    AUTO("Earpiece / Headset"),
    SPEAKER("Speakerphone"),
}

enum class AutoAnnounceMode(val label: String) {
    OFF("Off"),
    HEADPHONES_ONLY("Headphones & Bluetooth"),
    ALWAYS("Always announce"),
}

enum class SiriPauseTime(val label: String, val hangoverMs: Long) {
    DEFAULT("Default (900ms)", 900L),
    LONGER("Longer (1.6s)", 1600L),
    LONGEST("Longest (2.6s)", 2600L),
}

@Serializable
data class AgentSettings(
    val textModel: String = DEFAULT_TEXT_MODEL,
    val textThinkingLevel: String = DEFAULT_TEXT_THINKING_LEVEL,
    val liveModel: String = DEFAULT_LIVE_MODEL,
    val liveThinkingLevel: String = DEFAULT_LIVE_THINKING_LEVEL,
    val voiceName: String = "Kore",
    val securityMode: SecurityMode = SecurityMode.ASK_RISKY,
    val privilegePreference: PrivilegePreference = PrivilegePreference.AUTO_SHIZUKU_FIRST,
    val voiceInputMode: VoiceInputMode = VoiceInputMode.HANDS_FREE,
    val voiceOutputRoute: VoiceOutputRoute = VoiceOutputRoute.AUTO,
    val busNoiseGuard: Boolean = true,
    val interruptLiveResponses: Boolean = true,
    val speakSpeedLabel: String = "normal",
    val speakRateMultiplier: Float = 1.0f,
    val siriPauseTime: SiriPauseTime = SiriPauseTime.DEFAULT,
    val alwaysShowRequest: Boolean = true,
    val silentResponsesOnly: Boolean = false,
    val autoSendMessages: Boolean = false,
    val reduceInterruptionsMode: Boolean = false,
    val excludedApps: Set<String> = emptySet(),
    val translateLanguage: String = "off",
    val guidedVisionEnabled: Boolean = false,
    val allowLockScreenOverlay: Boolean = false,
    val allowLockScreenSensitive: Boolean = false,
    val useSavedMemory: Boolean = true,
    val floatingBubbleEnabled: Boolean = false,
    val autoStartVoiceOnShortcut: Boolean = true,
    val autoAnnounceNotifications: AutoAnnounceMode = AutoAnnounceMode.OFF,
    val homeAssistantUrl: String = "",
    val customMcpUrl: String = "",
    val onboarded: Boolean = false,
) {
    companion object {
        const val DEFAULT_TEXT_MODEL = "gemini-flash-lite-latest"
        const val DEFAULT_TEXT_THINKING_LEVEL = "medium"
        const val DEFAULT_LIVE_MODEL = "gemini-3.8-live"
        const val DEFAULT_LIVE_THINKING_LEVEL = "LOW"
    }
}
