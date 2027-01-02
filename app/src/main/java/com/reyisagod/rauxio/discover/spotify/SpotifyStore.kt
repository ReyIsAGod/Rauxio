/*
 * Copyright (c) 2026 Rauxio Project
 * Portions ported from spotube-plugin-spotify, Copyright (C) 2026 Sonic Liberation
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.reyisagod.rauxio.discover.spotify

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject

/** Holds the sp_dc session cookie, encrypted with a key that never leaves the Android Keystore. */
class SpotifyStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("spotify_session", Context.MODE_PRIVATE)

    var cookie: String?
        get() = read(KEY)
        set(value) = write(KEY, value)

    /** The last access token as "expiry:token", so that a restart need not fetch a new one. */
    var session: String?
        get() = read(SESSION_KEY)
        set(value) = write(SESSION_KEY, value)

    private fun read(name: String): String? {
        val stored = prefs.getString(name, null) ?: return null
        return try {
            val (iv, data) = stored.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data))
        } catch (e: GeneralSecurityException) {
            // For example, a backup restored onto another device. Treat as signed out.
            null
        }
    }

    private fun write(name: String, value: String?) {
        if (value == null) {
            prefs.edit { remove(name) }
            return
        }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val parts = listOf(cipher.iv, cipher.doFinal(value.toByteArray()))
        prefs.edit {
            putString(name, parts.joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) })
        }
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                    ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        return generator.generateKey()
    }

    private companion object {
        const val KEY = "sp_dc"
        const val SESSION_KEY = "session"
        const val ALIAS = "rauxio_spotify"
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
