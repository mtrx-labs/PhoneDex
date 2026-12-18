package com.phonedex.agent.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secure storage for the Gemini API key.
 * Fails closed: if encrypted storage cannot initialize, the key is never written to
 * plaintext SharedPreferences, and an actionable error is exposed to the UI.
 */
interface ApiKeyStore {
    val isAvailable: Boolean
    val errorMessage: String?
    fun load(): String
    fun save(key: String): Boolean
}

@Singleton
class AndroidApiKeyStore @Inject constructor(
    @ApplicationContext context: Context
) : ApiKeyStore {
    private val prefs: SharedPreferences?
    private val initError: String?

    init {
        val result = runCatching {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "phonedex_secure_prefs",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
        prefs = result.getOrNull()
        initError = result.exceptionOrNull()?.let {
            "Encrypted credential storage could not be initialized. The Gemini API key cannot be stored or loaded. (${it.javaClass.simpleName})"
        }
    }

    override val isAvailable: Boolean get() = prefs != null

    override val errorMessage: String? get() = initError

    override fun load(): String {
        val p = prefs ?: return ""
        return runCatching { p.getString(KEY_GEMINI_API_KEY, "") ?: "" }.getOrDefault("")
    }

    override fun save(key: String): Boolean {
        val p = prefs ?: return false
        return runCatching {
            p.edit().putString(KEY_GEMINI_API_KEY, key).commit()
        }.getOrDefault(false)
    }

    companion object {
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
    }
}
