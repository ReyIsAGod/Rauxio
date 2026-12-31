package com.reyisagod.rauxio.playback.connect

import android.util.Base64
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Encryption and framing shared by the Wi-Fi, Bluetooth and relay transports. */
object Wire {
    private val random = SecureRandom()
    private val keys = ConcurrentHashMap<String, SecretKeySpec>()

    fun newCode(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..10).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    private fun key(code: String) =
        keys.getOrPut(code) {
            val spec = PBEKeySpec(code.toCharArray(), "rauxio-connect".toByteArray(), 100_000, 256)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        }

    fun seal(code: String, text: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(code), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    /** Returns null if [line] was not sealed with [code]. */
    fun open(code: String, line: String): String? =
        runCatching {
                val data = Base64.decode(line, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(code), GCMParameterSpec(128, data, 0, 12))
                String(cipher.doFinal(data, 12, data.size - 12))
            }
            .getOrNull()

    /** The public relay room for a code. It does not reveal the code. */
    fun room(code: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(key(code).encoded)
            .take(16)
            .joinToString("") { "%02x".format(it) }

    /** Read one line, refusing oversized input from unknown peers. */
    fun readLine(input: InputStream): String? {
        val out = java.io.ByteArrayOutputStream()
        while (out.size() < 2_000_000) {
            val b = input.read()
            if (b == -1) return null
            if (b == '\n'.code) return out.toString("UTF-8")
            out.write(b)
        }
        return null
    }
}
