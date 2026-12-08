package com.tripreel.core.data.secret

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64

/**
 * BYO Key 存储（Q5）：明文永不出设备文件系统。
 * Android Keystore AES/GCM 加密后存 SharedPreferences；接口隔离便于 v2 换实现。
 */
interface ApiKeyStore {
    fun get(providerId: String): String?
    fun set(providerId: String, key: String)
    fun delete(providerId: String)
    fun configuredProviders(): Set<String>
}

/** 测试/桌面调试用。 */
class InMemoryApiKeyStore : ApiKeyStore {
    private val map = mutableMapOf<String, String>()
    override fun get(providerId: String) = map[providerId]
    override fun set(providerId: String, key: String) { map[providerId] = key }
    override fun delete(providerId: String) { map.remove(providerId) }
    override fun configuredProviders() = map.keys.toSet()
}

/**
 * 内存缓存装饰器（P0-3）：Keystore 解密是 IPC+AES-GCM，每个高德请求都解密一次纯浪费。
 * set/delete 即时失效；进程内明文驻留与「随请求走内存」的既有暴露面一致，不落盘。
 */
class CachingApiKeyStore(private val delegate: ApiKeyStore) : ApiKeyStore {
    private val mem = java.util.concurrent.ConcurrentHashMap<String, String>()

    override fun get(providerId: String): String? {
        mem[providerId]?.let { return it }
        return delegate.get(providerId)?.also { mem[providerId] = it }
    }

    override fun set(providerId: String, key: String) {
        mem[providerId] = key
        delegate.set(providerId, key)
    }

    override fun delete(providerId: String) {
        mem.remove(providerId)
        delegate.delete(providerId)
    }

    override fun configuredProviders(): Set<String> = delegate.configuredProviders()
}

class AndroidKeystoreApiKeyStore(context: Context) : ApiKeyStore {
    private val prefs = context.applicationContext.getSharedPreferences("tripreel_keys", Context.MODE_PRIVATE)
    private val prefsKey = "keys"

    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return kg.generateKey()
    }

    override fun get(providerId: String): String? {
        val blob = prefs.getString(providerId, null) ?: return null
        return runCatching {
            val combined = Base64.decode(blob, Base64.NO_WRAP)
            val iv = combined.copyOfRange(0, IV_LEN)
            val cipherText = combined.copyOfRange(IV_LEN, combined.size)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun set(providerId: String, key: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey())
        val cipherText = cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        val combined = cipher.iv.copyOf() + cipherText
        prefs.edit().putString(providerId, Base64.encodeToString(combined, Base64.NO_WRAP))
            .putStringSet(prefsKey, prefs.getStringSet(prefsKey, emptySet())!! + providerId)
            .apply()
    }

    override fun delete(providerId: String) {
        prefs.edit().remove(providerId)
            .putStringSet(prefsKey, prefs.getStringSet(prefsKey, emptySet())!!.filterNot { it == providerId }.toSet())
            .apply()
    }

    override fun configuredProviders(): Set<String> = prefs.getStringSet(prefsKey, emptySet()) ?: emptySet()

    companion object {
        private const val KEY_ALIAS = "tripreel_api_keys"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_LEN = 12
    }
}
