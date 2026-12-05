package dev.phoneagent.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts sensitive secrets (Gemini API key, optional Home Assistant / MCP tokens) at rest using AndroidKeyStore AES-256-GCM.
 */
class SecureKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun saveApiKey(apiKey: String) = saveSecret(KEY_API_SECRET, apiKey)

    fun loadApiKey(): String? = loadSecret(KEY_API_SECRET)

    fun clearApiKey() = clearSecret(KEY_API_SECRET)

    fun hasApiKey(): Boolean = hasSecret(KEY_API_SECRET)

    fun saveSecret(slotKey: String, secretValue: String) {
        val trimmed = secretValue.trim()
        if (trimmed.isEmpty()) {
            clearSecret(slotKey)
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        prefs.edit().putString(slotKey, encoded).apply()
    }

    fun loadSecret(slotKey: String): String? {
        val encoded = prefs.getString(slotKey, null) ?: return null
        val parts = encoded.split(":", limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    fun clearSecret(slotKey: String) {
        prefs.edit().remove(slotKey).apply()
    }

    fun hasSecret(slotKey: String): Boolean = !loadSecret(slotKey).isNullOrBlank()

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "phoneagent_api_key_aes"
        private const val PREFS_NAME = "phoneagent_secure_prefs"
        private const val KEY_API_SECRET = "gemini_api_key_enc"
        const val SLOT_HOME_ASSISTANT_TOKEN = "ha_token_enc"
        const val SLOT_CUSTOM_MCP_TOKEN = "mcp_token_enc"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
