package com.home.rem.jarvis

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.MessageDigest
import kotlin.math.abs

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
    private companion object {
        const val PING = 1
        const val KEY = 2
        const val POWER = 32
        const val VOLUME = 64
        const val APP_LINK = 512
    }

    fun read(): TvFields = TvFields(input.readExact(input.readLength()))

    fun write(message: TvWire) {
        val payload = message.encode()
        output.writeVarint(payload.size.toLong())
        output.write(payload)
        output.flush()
    }

    /** False means the TV already reported standby and no command was sent. */
    fun send(action: TvRemoteAction): Boolean {
        var features = 0
        var volume: Volume? = null
        val requested = (PING or KEY or POWER or APP_LINK) or if (action is TvRemoteAction.SetVolume) VOLUME else 0
        repeat(12) {
            val message = read()
            val config = message.child(1)
            val ping = message.child(8)
            if (action is TvRemoteAction.SetVolume) volume = message.volume() ?: volume
            when {
                config != null -> {
                    features = config.number(1) and requested
                    val device = TvWire().number(3, 1).text(4, "1").text(5, "atvremote").text(6, "1.0.0")
                    write(TvWire().child(1, TvWire().number(1, features).child(2, device)))
                }
                message.child(2) != null -> write(TvWire().child(2, TvWire().number(1, features)))
                ping != null -> answerPing(ping)
                message.child(3) != null -> throw IOException("TV reported an error")
                message.child(40) != null -> {
                    when (action) {
                        is TvRemoteAction.Key -> {
                            if (features and KEY == 0) throw UnsupportedTvAction("The TV did not offer remote key controls.")
                            if (action == TvRemoteAction.Key.Standby && features and POWER != 0) {
                                when (message.child(40)?.number(1)) {
                                    0 -> return false
                                    1 -> sendKeyCode(android.view.KeyEvent.KEYCODE_POWER)
                                    else -> sendKey(action)
                                }
                            } else sendKey(action)
                        }
                        is TvRemoteAction.Launch -> {
                            if (features and APP_LINK == 0) throw UnsupportedTvAction("The TV did not offer app launch over Wi-Fi.")
                            if (features and POWER != 0 && message.child(40)?.number(1) == 0) return false
                            write(TvWire().child(90, TvWire().text(1, action.link)))
                        }
                        is TvRemoteAction.SetVolume -> {
                            if (features and KEY == 0) throw UnsupportedTvAction("The TV did not offer remote key controls.")
                            if (features and POWER != 0 && message.child(40)?.number(1) == 0) {
                                throw UnsupportedTvAction("Turn on the TV before setting its volume.")
                            }
                            if (volume == null && features and VOLUME == 0) {
                                throw UnsupportedTvAction("The TV doesn’t report its volume. Try “Volume up” or “Volume down”.")
                            }
                            setVolume(action.level, volume)
                        }
                    }
                    return true
                }
            }
        }
        throw IOException("TV did not finish connecting")
    }

    private data class Volume(val level: Int, val max: Int)

    private fun TvFields.volume(): Volume? {
        val report = child(50) ?: return null
        val max = report.number(6)
        val level = report.number(7)
        return if (max in 1..1_000 && level in 0..max) Volume(level, max) else null
    }

    private fun setVolume(goal: Int, initial: Volume?) {
        val deadline = System.nanoTime() + 18_000_000_000L
        var current = initial ?: readVolume(null, deadline)
        if (goal !in 0..current.max) throw UnsupportedTvAction("The TV volume range is 0 to ${current.max}.")
        while (current.level != goal) {
            if (System.nanoTime() >= deadline) throw UnsupportedTvAction("Volume stopped at ${current.level}. Try the command again.")
            sendKey(if (current.level < goal) TvRemoteAction.Key.VolumeUp else TvRemoteAction.Key.VolumeDown)
            val updated = readVolume(current.level, deadline)
            val crossed = (current.level < goal && updated.level > goal) || (current.level > goal && updated.level < goal)
            if (crossed || abs(updated.level - goal) >= abs(current.level - goal)) {
                throw UnsupportedTvAction("The TV reported volume ${updated.level} and couldn’t reach $goal in steps.")
            }
            current = updated
        }
    }

    private fun readVolume(previous: Int?, deadline: Long): Volume {
        val missing = if (previous == null) "The TV didn’t report a volume level. Try “Volume up” or “Volume down”."
            else "Couldn’t confirm a volume change. The last level reported by the TV was $previous."
        repeat(24) {
            if (System.nanoTime() >= deadline) throw UnsupportedTvAction(missing)
            val message = try { read() } catch (_: IOException) { throw UnsupportedTvAction(missing) }
            message.child(8)?.let(::answerPing)
            if (message.child(3) != null) throw UnsupportedTvAction(missing)
            message.volume()?.let { updated -> if (updated.level != previous) return updated }
        }
        throw UnsupportedTvAction(missing)
    }

    private fun answerPing(ping: TvFields) = write(TvWire().child(9, TvWire().number(1, ping.number(1))))

    private fun sendKey(key: TvRemoteAction.Key) = sendKeyCode(key.code)

    private fun sendKeyCode(code: Int) =
        write(TvWire().child(10, TvWire().number(1, code).number(2, 3)))

    fun confirmStandby(): Boolean {
        val deadline = System.nanoTime() + 3_000_000_000L
        return try {
            repeat(8) {
                if (System.nanoTime() >= deadline) return false
                val message = read()
                if (message.child(40)?.number(1) == 0) return true
                message.child(8)?.let(::answerPing)
            }
            false
        } catch (_: IOException) {
            false
        }
    }
}

internal class UnsupportedTvAction(message: String) : IOException(message)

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
