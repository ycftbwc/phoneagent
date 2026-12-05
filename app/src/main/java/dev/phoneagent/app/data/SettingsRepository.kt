package dev.phoneagent.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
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
        AgentSettings(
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
            onboarded = prefs[KEY_ONBOARDED] ?: false,
        )
    }

    fun getApiKey(): String? = secureKeyStore.loadApiKey()

    fun setApiKey(apiKey: String) {
        secureKeyStore.saveApiKey(apiKey)
        _apiKeyPresent.value = secureKeyStore.hasApiKey()
    }

    fun clearApiKey() {
        secureKeyStore.clearApiKey()
        _apiKeyPresent.value = false
    }

    suspend fun update(transform: (AgentSettings) -> AgentSettings) {
        context.agentDataStore.edit { prefs ->
            val current = AgentSettings(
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
                onboarded = prefs[KEY_ONBOARDED] ?: false,
            )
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
        private val KEY_ONBOARDED = booleanPreferencesKey("onboarded")
    }
}
