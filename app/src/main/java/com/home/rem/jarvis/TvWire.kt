package com.home.rem.jarvis

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.MessageDigest

/** The integer and length-delimited fields used by the local Android TV Remote protocol. */
internal class TvWire {
    private val output = ByteArrayOutputStream()

    fun number(field: Int, value: Int) = apply {
        output.writeVarint((field shl 3).toLong())
        output.writeVarint(value.toLong())
    }

    fun bytes(field: Int, value: ByteArray) = apply {
        output.writeVarint(((field shl 3) or 2).toLong())
        output.writeVarint(value.size.toLong())
        output.write(value)
    }

    fun child(field: Int, value: TvWire) = bytes(field, value.encode())
    fun text(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    fun encode(): ByteArray = output.toByteArray()
}

internal class TvFields(data: ByteArray) {
    private val numbers = mutableMapOf<Int, Int>()
    private val children = mutableMapOf<Int, ByteArray>()

    init {
        val input = ByteArrayInputStream(data)
        while (input.available() > 0) {
            val tag = input.readVarint().toInt()
            val field = tag ushr 3
            if (field == 0) throw IOException("Invalid TV message field")
            when (tag and 7) {
                0 -> numbers[field] = input.readVarint().toInt()
                1 -> input.readExact(8)
                2 -> children[field] = input.readExact(input.readLength())
                5 -> input.readExact(4)
                else -> throw IOException("Unsupported TV message field")
            }
        }
    }

    fun number(field: Int): Int = numbers[field] ?: 0
    fun child(field: Int): TvFields? = children[field]?.let(::TvFields)
}

internal class TvFrames(private val input: InputStream, private val output: OutputStream) {
    fun read(): TvFields = TvFields(input.readExact(input.readLength()))

    fun write(message: TvWire) {
        val payload = message.encode()
        output.writeVarint(payload.size.toLong())
        output.write(payload)
        output.flush()
    }

    fun sendStandby() {
        var features = 0
        repeat(12) {
            val message = read()
            val config = message.child(1)
            val ping = message.child(8)
            when {
                config != null -> {
                    features = config.number(1) and (1 or 2 or 32) // Ping, key input, and power.
                    val device = TvWire().number(3, 1).text(4, "1").text(5, "atvremote").text(6, "1.0.0")
                    write(TvWire().child(1, TvWire().number(1, features).child(2, device)))
                }
                message.child(2) != null -> write(TvWire().child(2, TvWire().number(1, features)))
                ping != null -> write(TvWire().child(9, TvWire().number(1, ping.number(1))))
                message.child(3) != null -> throw IOException("TV reported an error")
                message.child(40) != null -> {
                    if (features and 2 == 0) throw IOException("TV did not offer remote key commands")
                    // KEYCODE_SLEEP is safe to repeat. A power toggle could wake a sleeping TV.
                    write(TvWire().child(10, TvWire().number(1, 223).number(2, 3)))
                    return
                }
            }
        }
        throw IOException("TV did not finish connecting")
    }
}

private fun InputStream.readLength(): Int {
    val length = readVarint()
    if (length !in 0..65_536) throw IOException("Invalid TV message length")
    return length.toInt()
}

private fun InputStream.readExact(size: Int): ByteArray {
    val buffer = ByteArray(size)
    var position = 0
    while (position < size) {
        val read = read(buffer, position, size - position)
        if (read <= 0) throw EOFException("TV connection closed")
        position += read
    }
    return buffer
}

private fun InputStream.readVarint(): Long {
    var result = 0L
    for (shift in 0..63 step 7) {
        val byte = read()
        if (byte < 0) throw EOFException("TV connection closed")
        if (shift == 63 && byte > 1) break
        result = result or ((byte and 0x7F).toLong() shl shift)
        if (byte and 0x80 == 0) return result
    }
    throw IOException("Invalid TV message number")
}

private fun OutputStream.writeVarint(value: Long) {
    var remaining = value
    while (remaining and -128L != 0L) {
        write((remaining.toInt() and 0x7F) or 0x80)
        remaining = remaining ushr 7
    }
    write(remaining.toInt())
}

/** Binds the on-screen code to both public keys and the TV's challenge. */
internal fun tvPairingSecret(pin: String, vararg rsaValues: BigInteger): ByteArray? {
    if (pin.length != 6 || !pin.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) return null
    val sha = MessageDigest.getInstance("SHA-256")
    for (number in rsaValues) {
        val raw = number.toByteArray()
        val start = if (raw[0] == 0.toByte() && raw.size > 1) 1 else 0
        sha.update(raw, start, raw.size - start)
    }
    sha.update(pin.substring(2, 4).toInt(16).toByte())
    sha.update(pin.substring(4, 6).toInt(16).toByte())
    val secret = sha.digest()
    return secret.takeIf { it[0].toInt() and 0xFF == pin.take(2).toInt(16) }
}
