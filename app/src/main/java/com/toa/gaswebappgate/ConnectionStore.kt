package com.toa.gaswebappgate

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** SharedPreferences with a device-local Android Keystore-encrypted secret. */
class ConnectionStore(context: Context) {
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "html").apply { mkdirs() }
    private val alias = "gas_gate_secret_v1"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    private fun enc(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun dec(value: String) = Base64.decode(value, Base64.NO_WRAP)

    fun load(): Connection? {
        val url = prefs.getString("url", null) ?: return null
        val id = prefs.getString("id", null) ?: return null
        require(UUID.fromString(id).toString() == id)
        val iv = prefs.getString("iv", null) ?: return null
        val encrypted = prefs.getString("secret", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, dec(iv)))
        cipher.updateAAD(url.toByteArray(Charsets.UTF_8))
        val secret = String(cipher.doFinal(dec(encrypted)), Charsets.UTF_8)
        return Connection(GasClient.validateUrl(url), secret, id)
    }

    private fun cache(id: String) = AtomicFile(File(dir, "$id.html"))
    fun readHtml(connection: Connection): String? = try {
        String(cache(connection.cacheId).readFully(), Charsets.UTF_8).takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    fun writeHtml(connection: Connection, html: String) {
        val file = cache(connection.cacheId)
        val stream = file.startWrite()
        try {
            stream.write(html.toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    /** Commit validated settings only after the new HTML cache is durable. */
    fun save(connection: Connection, html: String) {
        writeHtml(connection, html)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(connection.url.toByteArray(Charsets.UTF_8))
        val encrypted = enc(cipher.doFinal(connection.secret.toByteArray(Charsets.UTF_8)))
        val old = prefs.getString("id", null)
        check(prefs.edit().putString("url", connection.url).putString("id", connection.cacheId)
            .putString("iv", enc(cipher.iv)).putString("secret", encrypted).commit()) {
            "接続設定を保存できませんでした。"
        }
        if (old != null && old != connection.cacheId && runCatching { UUID.fromString(old).toString() == old }.getOrDefault(false)) {
            cache(old).delete()
        }
    }
}
