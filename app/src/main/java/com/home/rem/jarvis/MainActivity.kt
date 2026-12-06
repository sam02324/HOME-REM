package com.home.rem.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import java.io.IOException
import java.net.InetSocketAddress

class MainActivity : ComponentActivity() {
    private val settings by lazy { WakeSettings(this) }
    private var voiceWasEnabled = false
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { startListener() }
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestNotificationOrStart()
        else ClapSession.problem = "Allow microphone access in Android settings to use claps or voice."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        Conversation.initialize(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color.White,
                onPrimary = Color.Black,
                primaryContainer = Color(0xFF292929),
                onPrimaryContainer = Color.White,
                inversePrimary = Color.Black,
                secondary = Color(0xFFDBDBDB),
                onSecondary = Color.Black,
                secondaryContainer = Color(0xFF242424),
                onSecondaryContainer = Color.White,
                tertiary = Color(0xFFDBDBDB),
                onTertiary = Color.Black,
                tertiaryContainer = Color(0xFF242424),
                onTertiaryContainer = Color.White,
                background = Color.Black,
                onBackground = Color.White,
                surface = Color.Black,
                onSurface = Color.White,
                surfaceVariant = Color(0xFF191919),
                onSurfaceVariant = Color(0xFFB8B8B8),
                surfaceTint = Color.Transparent,
                inverseSurface = Color.White,
                inverseOnSurface = Color.Black,
                error = Color(0xFFF0F0F0),
                onError = Color.Black,
                errorContainer = Color(0xFF303030),
                onErrorContainer = Color.White,
                outline = Color(0xFF808080),
                outlineVariant = Color(0xFF383838),
                surfaceDim = Color.Black,
                surfaceBright = Color(0xFF303030),
                surfaceContainerLowest = Color.Black,
                surfaceContainerLow = Color(0xFF090909),
                surfaceContainer = Color(0xFF101010),
                surfaceContainerHigh = Color(0xFF191919),
                surfaceContainerHighest = Color(0xFF262626),
            )) {
                JarvisApp(this, settings, ::toggleListener, ::applySettings, ::checkTv)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        voiceWasEnabled = settings.voiceEnabled
        if (voiceWasEnabled && !ClapSession.listening &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startListener()
        }
    }

    private fun toggleListener() {
        if (ClapSession.listening) stopService(Intent(this, ClapService::class.java))
        else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        } else requestNotificationOrStart()
    }

    private fun requestNotificationOrStart() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else startListener()
    }

    private fun startListener() {
        val intent = Intent(this, ClapService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    private fun applySettings() {
        val justEnabled = settings.voiceEnabled && !voiceWasEnabled
        voiceWasEnabled = settings.voiceEnabled
        if (ClapSession.listening) startService(Intent(this, ClapService::class.java).setAction(ClapService.RELOAD))
        else if (justEnabled) toggleListener()
    }

    @Suppress("DEPRECATION") // A TV can be on Wi-Fi while mobile data is the default internet connection.
    private fun checkTv(address: String, onResult: (String) -> Unit) {
        Thread({
            val ip = localIpv4(address)
            val manager = getSystemService(ConnectivityManager::class.java)
            val wifi = manager.allNetworks.firstOrNull {
                manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            val result = when {
                ip == null -> "Save the TV’s current IP address in Settings."
                wifi == null -> "Connect the phone to the same Wi‑Fi as the TV."
                else -> {
                    fun responds(port: Int) = try {
                        wifi.socketFactory.createSocket().use { it.connect(InetSocketAddress(ip, port), 1_600) }
                        true
                    } catch (_: IOException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                    when {
                        responds(6466) -> "The TV remote service is reachable. This check can’t tell whether the picture is on."
                        responds(6467) -> "The TV’s pairing service responded. Its remote service is unavailable."
                        else -> "The TV did not respond. If it’s on, check its Wi‑Fi and IP address. After a power cut, you may need the physical remote once."
                    }
                }
            }
            runOnUiThread { onResult(result) }
        }, "Jarvis TV check").start()
    }
}
