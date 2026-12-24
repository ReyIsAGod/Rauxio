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

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** RFC 6238 one-time passwords, which Spotify's web token endpoint asks for. */
object Totp {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun generate(base32Secret: String, timeSecs: Long): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(decode(base32Secret), "HmacSHA1"))
        val hash = mac.doFinal(ByteBuffer.allocate(8).putLong(timeSecs / 30).array())
        val offset = hash.last().toInt() and 0xF
        val value = ByteBuffer.wrap(hash, offset, 4).int and Int.MAX_VALUE
        return (value % 1_000_000).toString().padStart(6, '0')
    }

    private fun decode(secret: String): ByteArray {
        var buffer = 0
        var bits = 0
        val out = mutableListOf<Byte>()
        for (char in secret.uppercase().trimEnd('=')) {
            val index = ALPHABET.indexOf(char)
            require(index >= 0) { "Invalid base32 secret" }
            buffer = (buffer shl 5) or index
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.add((buffer shr bits).toByte())
            }
        }
        return out.toByteArray()
    }
}
