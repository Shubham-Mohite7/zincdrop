package com.example.zincdrop.model

import android.util.Base64
import java.security.SecureRandom

data class PairingPayload(
    val networkName: String,
    val passphrase: String,
    val sessionKey: ByteArray,
    val port: Int,
    val protocolVersion: Int = PROTOCOL_VERSION,
) {
    fun encodeToQr(): String {
        val keyB64 = Base64.encodeToString(sessionKey, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        return listOf(
            MAGIC,
            networkName,
            passphrase,
            keyB64,
            port.toString(),
            protocolVersion.toString(),
        ).joinToString("|")
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PairingPayload) return false
        return networkName == other.networkName &&
            passphrase == other.passphrase &&
            sessionKey.contentEquals(other.sessionKey) &&
            port == other.port &&
            protocolVersion == other.protocolVersion
    }

    override fun hashCode(): Int {
        var result = networkName.hashCode()
        result = 31 * result + passphrase.hashCode()
        result = 31 * result + sessionKey.contentHashCode()
        result = 31 * result + port
        result = 31 * result + protocolVersion
        return result
    }

    companion object {
        const val MAGIC = "ZD1"
        const val PROTOCOL_VERSION = 1
        const val DEFAULT_PORT = 45880
        const val SPEED_TEST_PORT = 45881

        fun generateRandom(port: Int = DEFAULT_PORT): PairingPayload {
            val rng = SecureRandom()
            val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            val suffix = (1..8).map { chars[rng.nextInt(chars.length)] }.joinToString("")
            val passChars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            val passphrase = (1..16).map { passChars[rng.nextInt(passChars.length)] }.joinToString("")
            val key = ByteArray(32).also { rng.nextBytes(it) }
            return PairingPayload(
                networkName = "DIRECT-ZD-$suffix",
                passphrase = passphrase,
                sessionKey = key,
                port = port,
                protocolVersion = PROTOCOL_VERSION,
            )
        }

        fun decodeFromQr(raw: String): PairingPayload? {
            val parts = raw.trim().split("|")
            if (parts.size != 6 || parts[0] != MAGIC) return null
            val networkName = parts[1]
            val passphrase = parts[2]
            if (!networkName.startsWith("DIRECT-") || passphrase.length < 8) return null
            val key = try {
                Base64.decode(parts[3], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (key.size != 32) return null
            val port = parts[4].toIntOrNull() ?: return null
            if (port !in 1024..65535) return null
            val version = parts[5].toIntOrNull() ?: return null
            if (version != PROTOCOL_VERSION) return null
            return PairingPayload(
                networkName = networkName,
                passphrase = passphrase,
                sessionKey = key,
                port = port,
                protocolVersion = version,
            )
        }
    }
}
