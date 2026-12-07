package dev.phoneagent.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

private val Context.agentDataStore by preferencesDataStore(name = "phoneagent_settings")

class SettingsRepository(private val context: Context) {
    private val secureKeyStore = SecureKeyStore(context)
    private val _apiKeyPresent = MutableStateFlow(secureKeyStore.hasApiKey())
    val apiKeyPresent: StateFlow<Boolean> = _apiKeyPresent.asStateFlow()

    val settings: Flow<AgentSettings> = context.agentDataStore.data.map { prefs ->
        decodePrefs(prefs)
    }

    private fun decodePrefs(prefs: Preferences): AgentSettings = AgentSettings(
        textModel = prefs[KEY_TEXT_MODEL] ?: AgentSettings.DEFAULT_TEXT_MODEL,
        textThinkingLevel = prefs[KEY_TEXT_THINKING_LEVEL]
            ?: AgentSettings.DEFAULT_TEXT_THINKING_LEVEL,
        liveModel = prefs[KEY_LIVE_MODEL] ?: AgentSettings.DEFAULT_LIVE_MODEL,
        liveThinkingLevel = prefs[KEY_LIVE_THINKING_LEVEL]
            ?: AgentSettings.DEFAULT_LIVE_THINKING_LEVEL,
        voiceName = prefs[KEY_VOICE_NAME] ?: "Kore",
        securityMode = enumValueOrDefault(prefs[KEY_SECURITY_MODE], SecurityMode.ASK_RISKY),
        privilegePreference = enumValueOrDefault(
            prefs[KEY_PRIVILEGE_PREF],
            PrivilegePreference.AUTO_SHIZUKU_FIRST
        ),
        voiceInputMode = enumValueOrDefault(prefs[KEY_VOICE_INPUT], VoiceInputMode.HANDS_FREE),
        voiceOutputRoute = enumValueOrDefault(prefs[KEY_VOICE_OUTPUT], VoiceOutputRoute.AUTO),
        busNoiseGuard = prefs[KEY_BUS_NOISE_GUARD] ?: true,
        interruptLiveResponses = prefs[KEY_INTERRUPT_LIVE] ?: true,
        speakSpeedLabel = prefs[KEY_SPEAK_SPEED] ?: "normal",
        speakRateMultiplier = prefs[KEY_SPEAK_RATE] ?: 1.0f,
        siriPauseTime = enumValueOrDefault(prefs[KEY_SIRI_PAUSE_TIME], SiriPauseTime.DEFAULT),
        alwaysShowRequest = prefs[KEY_ALWAYS_SHOW_REQUEST] ?: true,
        silentResponsesOnly = prefs[KEY_SILENT_RESPONSES] ?: false,
        autoSendMessages = prefs[KEY_AUTO_SEND_MESSAGES] ?: false,
        reduceInterruptionsMode = prefs[KEY_REDUCE_INTERRUPTIONS] ?: false,
        excludedApps = prefs[KEY_EXCLUDED_APPS] ?: emptySet(),
        translateLanguage = prefs[KEY_TRANSLATE_LANG] ?: "off",
        guidedVisionEnabled = prefs[KEY_GUIDED_VISION] ?: false,
        allowLockScreenOverlay = prefs[KEY_LOCK_OVERLAY] ?: false,
        allowLockScreenSensitive = prefs[KEY_LOCK_SENSITIVE] ?: false,
        useSavedMemory = prefs[KEY_USE_MEMORY] ?: true,
        floatingBubbleEnabled = prefs[KEY_FLOATING_BUBBLE] ?: false,
        autoStartVoiceOnShortcut = prefs[KEY_AUTO_START_VOICE] ?: true,
        autoAnnounceNotifications = enumValueOrDefault(prefs[KEY_AUTO_ANNOUNCE], AutoAnnounceMode.OFF),
        homeAssistantUrl = prefs[KEY_HA_URL].orEmpty(),
        customMcpUrl = prefs[KEY_MCP_URL].orEmpty(),
        onboarded = prefs[KEY_ONBOARDED] ?: false,
    )

    fun getApiKey(): String? = secureKeyStore.loadApiKey()

    fun setApiKey(apiKey: String) {
        secureKeyStore.saveApiKey(apiKey)
        _apiKeyPresent.value = secureKeyStore.hasApiKey()
    }

    fun clearApiKey() {
        secureKeyStore.clearApiKey()
        _apiKeyPresent.value = false
    }

    fun getHomeAssistantToken(): String? = secureKeyStore.loadSecret(SecureKeyStore.SLOT_HOME_ASSISTANT_TOKEN)
    fun setHomeAssistantToken(token: String) = secureKeyStore.saveSecret(SecureKeyStore.SLOT_HOME_ASSISTANT_TOKEN, token)
    fun hasHomeAssistantToken(): Boolean = secureKeyStore.hasSecret(SecureKeyStore.SLOT_HOME_ASSISTANT_TOKEN)

    fun getCustomMcpToken(): String? = secureKeyStore.loadSecret(SecureKeyStore.SLOT_CUSTOM_MCP_TOKEN)
    fun setCustomMcpToken(token: String) = secureKeyStore.saveSecret(SecureKeyStore.SLOT_CUSTOM_MCP_TOKEN, token)

    suspend fun update(transform: (AgentSettings) -> AgentSettings) {
        context.agentDataStore.edit { prefs ->
            val current = decodePrefs(prefs)
            val next = transform(current)
            prefs[KEY_TEXT_MODEL] = next.textModel.ifBlank { AgentSettings.DEFAULT_TEXT_MODEL }
            prefs[KEY_TEXT_THINKING_LEVEL] = next.textThinkingLevel.ifBlank {
                AgentSettings.DEFAULT_TEXT_THINKING_LEVEL
            }
            prefs[KEY_LIVE_MODEL] = next.liveModel.ifBlank { AgentSettings.DEFAULT_LIVE_MODEL }
            prefs[KEY_LIVE_THINKING_LEVEL] = next.liveThinkingLevel.ifBlank {
                AgentSettings.DEFAULT_LIVE_THINKING_LEVEL
            }
            prefs[KEY_VOICE_NAME] = next.voiceName.ifBlank { "Kore" }
            prefs[KEY_SECURITY_MODE] = next.securityMode.name
            prefs[KEY_PRIVILEGE_PREF] = next.privilegePreference.name
            prefs[KEY_VOICE_INPUT] = next.voiceInputMode.name
            prefs[KEY_VOICE_OUTPUT] = next.voiceOutputRoute.name
            prefs[KEY_BUS_NOISE_GUARD] = next.busNoiseGuard
            prefs[KEY_INTERRUPT_LIVE] = next.interruptLiveResponses
            prefs[KEY_SPEAK_SPEED] = next.speakSpeedLabel.ifBlank { "normal" }
            prefs[KEY_SPEAK_RATE] = next.speakRateMultiplier.coerceIn(0.6f, 2.0f)
            prefs[KEY_SIRI_PAUSE_TIME] = next.siriPauseTime.name
            prefs[KEY_ALWAYS_SHOW_REQUEST] = next.alwaysShowRequest
            prefs[KEY_SILENT_RESPONSES] = next.silentResponsesOnly
            prefs[KEY_AUTO_SEND_MESSAGES] = next.autoSendMessages
            prefs[KEY_REDUCE_INTERRUPTIONS] = next.reduceInterruptionsMode
            prefs[KEY_EXCLUDED_APPS] = next.excludedApps
            prefs[KEY_TRANSLATE_LANG] = next.translateLanguage.ifBlank { "off" }
            prefs[KEY_GUIDED_VISION] = next.guidedVisionEnabled
            prefs[KEY_LOCK_OVERLAY] = next.allowLockScreenOverlay
            prefs[KEY_LOCK_SENSITIVE] = next.allowLockScreenSensitive
            prefs[KEY_USE_MEMORY] = next.useSavedMemory
            prefs[KEY_FLOATING_BUBBLE] = next.floatingBubbleEnabled
            prefs[KEY_AUTO_START_VOICE] = next.autoStartVoiceOnShortcut
            prefs[KEY_AUTO_ANNOUNCE] = next.autoAnnounceNotifications.name
            prefs[KEY_HA_URL] = next.homeAssistantUrl.trim()
            prefs[KEY_MCP_URL] = next.customMcpUrl.trim()
            prefs[KEY_ONBOARDED] = next.onboarded
        }
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
    }

    companion object {
        private val KEY_TEXT_MODEL = stringPreferencesKey("text_model")
        private val KEY_TEXT_THINKING_LEVEL = stringPreferencesKey("text_thinking_level")
        private val KEY_LIVE_MODEL = stringPreferencesKey("live_model")
        private val KEY_LIVE_THINKING_LEVEL = stringPreferencesKey("live_thinking_level")
        private val KEY_VOICE_NAME = stringPreferencesKey("voice_name")
        private val KEY_SECURITY_MODE = stringPreferencesKey("security_mode")
        private val KEY_PRIVILEGE_PREF = stringPreferencesKey("privilege_preference")
        private val KEY_VOICE_INPUT = stringPreferencesKey("voice_input_mode")
        private val KEY_VOICE_OUTPUT = stringPreferencesKey("voice_output_route")
        private val KEY_BUS_NOISE_GUARD = booleanPreferencesKey("bus_noise_guard")
        private val KEY_INTERRUPT_LIVE = booleanPreferencesKey("interrupt_live_responses")
        private val KEY_SPEAK_SPEED = stringPreferencesKey("speak_speed_label")
        private val KEY_SPEAK_RATE = floatPreferencesKey("speak_rate_multiplier")
        private val KEY_SIRI_PAUSE_TIME = stringPreferencesKey("siri_pause_time")
        private val KEY_ALWAYS_SHOW_REQUEST = booleanPreferencesKey("always_show_request")
        private val KEY_SILENT_RESPONSES = booleanPreferencesKey("silent_responses_only")
        private val KEY_AUTO_SEND_MESSAGES = booleanPreferencesKey("auto_send_messages")
        private val KEY_REDUCE_INTERRUPTIONS = booleanPreferencesKey("reduce_interruptions_mode")
        private val KEY_EXCLUDED_APPS = stringSetPreferencesKey("excluded_apps")
        private val KEY_TRANSLATE_LANG = stringPreferencesKey("translate_language")
        private val KEY_GUIDED_VISION = booleanPreferencesKey("guided_vision_enabled")
        private val KEY_LOCK_OVERLAY = booleanPreferencesKey("allow_lock_screen_overlay")
        private val KEY_LOCK_SENSITIVE = booleanPreferencesKey("allow_lock_screen_sensitive")
        private val KEY_USE_MEMORY = booleanPreferencesKey("use_saved_memory")
        private val KEY_FLOATING_BUBBLE = booleanPreferencesKey("floating_bubble_enabled")
        private val KEY_AUTO_START_VOICE = booleanPreferencesKey("auto_start_voice_on_shortcut")
        private val KEY_AUTO_ANNOUNCE = stringPreferencesKey("auto_announce_notifications")
        private val KEY_HA_URL = stringPreferencesKey("home_assistant_url")
        private val KEY_MCP_URL = stringPreferencesKey("custom_mcp_url")
        private val KEY_ONBOARDED = booleanPreferencesKey("onboarded")
    }
}
