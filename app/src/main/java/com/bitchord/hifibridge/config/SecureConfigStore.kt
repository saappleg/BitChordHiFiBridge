package com.bitchord.hifibridge.config

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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
        val base = raw?.let {
            runCatching { ProtocolJson.decodeFromString<AppConfig>(it) }.getOrNull()
        } ?: AppConfig()

        return base.copy(
            qobuzUserToken = decrypt(SECRET_QOBUZ_TOKEN).orEmpty(),
            qobuzSecret = decrypt(SECRET_QOBUZ_SECRET).orEmpty()
        )
    }

    fun save(config: AppConfig) {
        val publicCopy = config.copy(qobuzUserToken = "", qobuzSecret = "")
        prefs.edit()
            .putString(KEY_PUBLIC_JSON, ProtocolJson.encodeToString(AppConfig.serializer(), publicCopy))
            .apply()

        saveSecret(SECRET_QOBUZ_TOKEN, config.qobuzUserToken)
        saveSecret(SECRET_QOBUZ_SECRET, config.qobuzSecret)
    }

    private fun saveSecret(key: String, value: String) {
        if (value.isBlank()) {
            prefs.edit().remove("sec_$key").apply()
        } else {
            runCatching { encrypt(value) }.onSuccess { enc ->
                prefs.edit().putString("sec_$key", enc).apply()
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
        }.getOrNull()
    }

    companion object {
        private const val PREFS_NAME = "hifi_bridge_config"
        private const val KEY_PUBLIC_JSON = "config_json_v1"
        private const val KEYSTORE_ALIAS = "hifi_bridge_secrets_v1"
        private const val SECRET_QOBUZ_TOKEN = "qobuzUserToken"
        private const val SECRET_QOBUZ_SECRET = "qobuzSecret"
    }
}
