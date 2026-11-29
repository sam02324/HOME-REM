package com.home.rem.jarvis.bridge

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal object AppBridge {
    const val PORT = 42673
    const val MAGIC = "jarvis-tv-apps-1"
    const val PAIR = "pair"
    const val LIST = "list"
    const val LAUNCH = "launch"
    const val OK = "ok"
    const val MAX_APPS = 2_000

    private val random = SecureRandom()
    private const val alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    fun makeCode(): String = buildString { repeat(14) { append(alphabet[random.nextInt(alphabet.length)]) } }
    fun validCode(code: String) = code.length == 14 && code.all { it in alphabet }
    fun nonce() = ByteArray(32).also(random::nextBytes).hex()
    fun isNonce(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    fun fingerprint(certificate: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(certificate).hex()

    fun proof(code: String, role: String, fingerprint: String, clientNonce: String, serverNonce: String): String {
        val hmac = Mac.getInstance("HmacSHA256")
        hmac.init(SecretKeySpec(code.encodeToByteArray(), "HmacSHA256"))
        return hmac.doFinal("$MAGIC|$role|$fingerprint|$clientNonce|$serverNonce".encodeToByteArray()).hex()
    }

    fun matches(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(expected.encodeToByteArray(), actual.encodeToByteArray())

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

internal data class TvAppEntry(val name: String, val packageName: String)
