package com.bitchord.hifibridge.config

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.bitchord.hifibridge.model.ProtocolJson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureConfigStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AppConfig {
        val raw = prefs.getString(KEY_PUBLIC_JSON, null)
        val parsed = raw?.let {
            runCatching { ProtocolJson.decodeFromString<AppConfig>(it) }
                .onFailure { err -> Log.w(TAG, "Failed to decode saved config JSON, using defaults: ${err.message}") }
                .getOrNull()
        } ?: AppConfig()

        val migratedEndpoints = if (parsed.monochromeEndpoints == LEGACY_MONOCHROME_ENDPOINTS) {
            Log.i(TAG, "Migrating legacy Monochrome endpoint to default apiv2 endpoint")
            AppConfig().monochromeEndpoints
        } else {
            parsed.monochromeEndpoints
        }

        val loaded = parsed.copy(
            monochromeEndpoints = migratedEndpoints,
            qobuzUserToken = decrypt(SECRET_QOBUZ_TOKEN).orEmpty().trim(),
            qobuzSecret = decrypt(SECRET_QOBUZ_SECRET).orEmpty().trim(),
            monochromeSessionToken = decrypt(SECRET_MONOCHROME_SESSION).orEmpty().trim()
        )

        Log.i(
            TAG,
            "Loaded config: qobuzAppIdPresent=${loaded.qobuzAppId.isNotBlank()}, " +
                "qobuzTokenLen=${loaded.qobuzUserToken.length}, " +
                "qobuzSecretLen=${loaded.qobuzSecret.length}, " +
                "monochromeEndpoints=${loaded.monochromeEndpoints.size}, " +
                "monochromeSessionLen=${loaded.monochromeSessionToken.length}"
        )
        if (loaded.qobuzAppId.isNotBlank() != loaded.qobuzUserToken.isNotBlank()) {
            Log.w(
                TAG,
                "Partial Qobuz credentials detected on load (appIdPresent=${loaded.qobuzAppId.isNotBlank()}, " +
                    "tokenPresent=${loaded.qobuzUserToken.isNotBlank()}, secretPresent=${loaded.qobuzSecret.isNotBlank()})"
            )
        }
        return loaded
    }

    fun save(config: AppConfig) {
        val publicCopy = config.copy(
            qobuzUserToken = "",
            qobuzSecret = "",
            monochromeSessionToken = ""
        )
        prefs.edit()
            .putString(KEY_PUBLIC_JSON, ProtocolJson.encodeToString(AppConfig.serializer(), publicCopy))
            .apply()

        saveSecret(SECRET_QOBUZ_TOKEN, config.qobuzUserToken)
        saveSecret(SECRET_QOBUZ_SECRET, config.qobuzSecret)
        saveSecret(SECRET_MONOCHROME_SESSION, config.monochromeSessionToken)

        Log.i(
            TAG,
            "Saved config: qobuzAppIdPresent=${config.qobuzAppId.isNotBlank()}, " +
                "qobuzTokenLen=${config.qobuzUserToken.trim().length}, " +
                "qobuzSecretLen=${config.qobuzSecret.trim().length}, " +
                "monochromeEndpoints=${config.monochromeEndpoints.size}, " +
                "monochromeSessionLen=${config.monochromeSessionToken.trim().length}"
        )
    }

    private fun saveSecret(key: String, value: String) {
        val trimmed = value.trim()
        if (trimmed.isBlank()) {
            prefs.edit().remove("sec_$key").apply()
        } else {
            runCatching { encrypt(trimmed) }
                .onSuccess { enc ->
                    prefs.edit().putString("sec_$key", enc).apply()
                }
                .onFailure { err ->
                    Log.e(TAG, "Failed to encrypt secret $key: ${err.message}", err)
                }
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
    }

    private fun decrypt(key: String): String? {
        val stored = prefs.getString("sec_$key", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val iv = bytes.copyOfRange(0, 12)
            val body = bytes.copyOfRange(12, bytes.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(body), Charsets.UTF_8)
        }.onFailure { err ->
            Log.w(TAG, "Failed to decrypt secret $key: ${err.message}")
        }.getOrNull()
    }

    companion object {
        private const val TAG = "SecureConfigStore"
        private const val PREFS_NAME = "hifi_bridge_config"
        private const val KEY_PUBLIC_JSON = "config_json_v1"
        private const val KEYSTORE_ALIAS = "hifi_bridge_secrets_v1"
        private const val SECRET_QOBUZ_TOKEN = "qobuzUserToken"
        private const val SECRET_QOBUZ_SECRET = "qobuzSecret"
        private const val SECRET_MONOCHROME_SESSION = "monochromeSessionToken"
        private val LEGACY_MONOCHROME_ENDPOINTS = listOf("https://api.monochrome.st")
    }
}
