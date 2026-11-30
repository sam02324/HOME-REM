package com.home.rem.jarvis

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress

internal class WakeTarget private constructor(
    val address: Inet4Address,
    val macAddress: String,
    private val macBytes: ByteArray,
) {
    fun packet() = ByteArray(102) { index ->
        if (index < 6) 0xFF.toByte() else macBytes[(index - 6) % macBytes.size]
    }

    companion object {
        private val macFormat = Regex("(?:[0-9a-f]{2}:){5}[0-9a-f]{2}", RegexOption.IGNORE_CASE)

        fun parse(ip: String, mac: String): WakeTarget? {
            val address = localIpv4(ip) ?: return null
            val normalized = mac.trim().replace('-', ':').uppercase()
            if (!macFormat.matches(normalized)) return null
            val bytes = normalized.split(':').map { it.toInt(16).toByte() }.toByteArray()
            if ((bytes[0].toInt() and 1) != 0 || bytes.all { it == 0.toByte() }) return null
            return WakeTarget(address, normalized, bytes)
        }
    }
}

internal fun localIpv4(text: String): Inet4Address? {
    val octets = text.trim().split('.').map(String::toIntOrNull)
    if (octets.size != 4 || octets.any { it == null || it !in 0..255 }) return null
    val address = InetAddress.getByAddress(octets.map { requireNotNull(it).toByte() }.toByteArray()) as Inet4Address
    return address.takeIf { it.isSiteLocalAddress || it.isLinkLocalAddress }
}

internal fun subnetBroadcast(local: Inet4Address, prefix: Int, target: Inet4Address): Inet4Address? {
    if (prefix !in 1..30) return null
    fun number(address: Inet4Address) = address.address.fold(0) { value, octet ->
        (value shl 8) or (octet.toInt() and 0xFF)
    }
    val mask = -1 shl (32 - prefix)
    val subnet = number(local) and mask
    val broadcast = subnet or mask.inv()
    if (number(target) and mask != subnet || number(target) == subnet || number(target) == broadcast) return null
    return InetAddress.getByAddress(ByteArray(4) { (broadcast ushr (24 - it * 8)).toByte() }) as Inet4Address
}

internal class WakeSettings(context: Context) {
    private val prefs = context.getSharedPreferences("tv_wake", Context.MODE_PRIVATE)
    val target: WakeTarget?
        get() = WakeTarget.parse(prefs.getString("ip", "").orEmpty(), prefs.getString("mac", "").orEmpty())
    val clapEnabled: Boolean
        get() = prefs.getBoolean("wake_on_clap", false)
    val voiceEnabled: Boolean
        get() = prefs.getBoolean("voice_commands", false)
    val voiceTrigger: VoiceTrigger
        get() = prefs.getString("voice_trigger", null)?.let(VoiceTrigger::parse) ?: VoiceTrigger.Default
    val clapSensitivity: Float
        get() = prefs.getFloat("clap_sensitivity", 0.4f).coerceIn(0f, 1f)

    fun save(target: WakeTarget, clapEnabled: Boolean, voiceEnabled: Boolean, sensitivity: Float) {
        prefs.edit().putString("ip", target.address.hostAddress).putString("mac", target.macAddress)
            .putBoolean("wake_on_clap", clapEnabled).putBoolean("voice_commands", voiceEnabled)
            .putFloat("clap_sensitivity", sensitivity.coerceIn(0f, 1f)).apply()
    }

    fun saveListening(clapEnabled: Boolean, voiceEnabled: Boolean, sensitivity: Float) {
        prefs.edit().putBoolean("wake_on_clap", clapEnabled).putBoolean("voice_commands", voiceEnabled)
            .putFloat("clap_sensitivity", sensitivity.coerceIn(0f, 1f)).apply()
    }

    fun saveVoiceTrigger(trigger: VoiceTrigger) {
        prefs.edit().putString("voice_trigger", trigger.spoken).apply()
    }
}

internal object TvWake {
    private val main = Handler(Looper.getMainLooper())
    private var sending = false
    private var lastSent = -10_000L

    // Called on the main thread from both the chat and the foreground clap service.
    fun request(context: Context, target: WakeTarget, onResult: (String) -> Unit) {
        if (sending || SystemClock.elapsedRealtime() - lastSent < 4_000L) {
            onResult("A wake request was just sent or is still sending.")
            return
        }
        requestSignal(context, target) { problem ->
            onResult(problem ?: "Wake signal sent. Check whether the TV picture came back.")
        }
    }

    // Also used before an app launch, which can wait for a wake request already in progress.
    fun requestSignal(context: Context, target: WakeTarget, onResult: (String?) -> Unit) {
        if (sending || SystemClock.elapsedRealtime() - lastSent < 4_000L) {
            onResult(null)
            return
        }
        sending = true
        val app = context.applicationContext
        Thread({
            val result = try {
                send(app, target)
            } catch (_: IOException) {
                "Could not send the wake signal. Check Wi-Fi and try again."
            } catch (_: SecurityException) {
                "Jarvis could not use this Wi-Fi connection. Check the app's network access."
            }
            main.post {
                sending = false
                if (result == null) lastSent = SystemClock.elapsedRealtime()
                onResult(result)
            }
        }, "Jarvis TV wake").start()
    }

    @Suppress("DEPRECATION") // Enumerate Wi-Fi even when mobile data is the default network.
    private fun send(context: Context, target: WakeTarget): String? {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        for (network in manager.allNetworks) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val links = manager.getLinkProperties(network) ?: continue
            val broadcast = links.linkAddresses.firstNotNullOfOrNull { link ->
                val local = link.address as? Inet4Address ?: return@firstNotNullOfOrNull null
                subnetBroadcast(local, link.prefixLength, target.address)
            } ?: continue
            DatagramSocket().use { socket ->
                network.bindSocket(socket)
                socket.broadcast = true
                val bytes = target.packet()
                val packet = DatagramPacket(bytes, bytes.size, broadcast, 9)
                repeat(3) { socket.send(packet) }
            }
            return null
        }
        return "Connect the phone to the TV's Wi-Fi. If the router changed, update the TV address in setup."
    }
}
