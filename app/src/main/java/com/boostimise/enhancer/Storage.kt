package com.boostimise.enhancer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Small settings of the app. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("boostimise", Context.MODE_PRIVATE)

    /** The id the website keeps per browser (bm_gid); the database functions still take one. */
    val guestId: String by lazy {
        val saved = sp.getString("guest_id", null)
        if (saved != null && runCatching { UUID.fromString(saved) }.isSuccess) saved
        else UUID.randomUUID().toString().also { sp.edit().putString("guest_id", it).apply() }
    }

    fun getString(key: String): String? = sp.getString(key, null)
    fun putString(key: String, value: String?) = sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    fun getBoolean(key: String, default: Boolean = false) = sp.getBoolean(key, default)
    fun putBoolean(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
}

/**
 * The saved sign-in (tokens and the last account status), encrypted with a key that lives in the phone's
 * hardware-backed Keystore and never leaves it: the file is useless on another phone or to another app.
 */
class SessionStore(ctx: Context) {
    private val file = File(ctx.filesDir, "session.bin")

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun load(): JSONObject? = try {
        val raw = Base64.decode(file.readText(), Base64.NO_WRAP)
        val iv = raw.copyOfRange(0, 12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        val session = JSONObject(String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8))
        if (session.optString("refresh_token").isNotEmpty()) session else null
    } catch (_: Exception) {
        null          // no file, damaged, or the key is gone: sign in again
    }

    fun save(session: JSONObject) {
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val ct = c.doFinal(session.toString().toByteArray(Charsets.UTF_8))
            val tmp = File(file.parentFile, "session.tmp")
            tmp.writeText(Base64.encodeToString(c.iv + ct, Base64.NO_WRAP))
            file.delete()
            tmp.renameTo(file)
        } catch (_: Exception) {
            // the Keystore can fail on a few devices: the session then only lives until the app closes
        }
    }

    fun clear() {
        file.delete()
    }

    private companion object {
        const val ALIAS = "boostimise_session_v1"
    }
}
