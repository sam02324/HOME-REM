package com.home.rem.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        startListener()
    }
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestNotificationOrStart()
        else ClapSession.problem = "Microphone access is needed for the clap test. You can allow it in Settings."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFFA8E9D8),
                background = Color(0xFF111719),
                surface = Color(0xFF1C272A),
                secondaryContainer = Color(0xFF273A3A),
            )) {
                JarvisChat(::toggleListener, ::checkTv)
            }
        }
    }

    private fun toggleListener() {
        if (ClapSession.listening) {
            stopService(Intent(this, ClapService::class.java))
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            requestNotificationOrStart()
        }
    }

    private fun requestNotificationOrStart() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startListener()
        }
    }

    private fun startListener() {
        val intent = Intent(this, ClapService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    @Suppress("DEPRECATION") // Compatible with Android 6, including Wi-Fi without internet access.
    private fun checkTv(address: String, onResult: (String) -> Unit) {
        Thread({
            val octets = address.split('.').map(String::toIntOrNull)
            val ip = if (octets.size == 4 && octets.all { it != null && it in 0..255 }) {
                InetAddress.getByAddress(octets.map { requireNotNull(it).toByte() }.toByteArray())
            } else null
            val manager = getSystemService(ConnectivityManager::class.java)
            val wifi = manager.allNetworks.firstOrNull {
                manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            val result = when {
                ip == null || (!ip.isSiteLocalAddress && !ip.isLinkLocalAddress) ->
                    "Enter the TV's local IPv4 address, from its Wi-Fi settings. Example: Check TV 192.168.1.20"
                wifi == null -> "Connect this phone to the same Wi-Fi as the TV and try again."
                else -> {
                    val reachable = listOf(6466, 6467).filter { port ->
                        try {
                            wifi.socketFactory.createSocket().use { it.connect(InetSocketAddress(ip, port), 1_600) }
                            true
                        } catch (_: IOException) {
                            false
                        }
                    }
                    when {
                        6466 in reachable -> "The TV's remote port responds. Its power state is unconfirmed."
                        6467 in reachable -> "The pairing port responds. The remote port is unavailable."
                        else -> "The TV did not respond at this address. Check its Wi-Fi address or wake it with the physical remote and try again."
                    }
                }
            }
            runOnUiThread { if (!isDestroyed) onResult(result) }
        }, "Jarvis TV check").start()
    }
}

@Composable
private fun JarvisChat(toggleListener: () -> Unit, checkTv: (String, (String) -> Unit) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    var messages by rememberSaveable {
        mutableStateOf(arrayListOf("Start the clap test or check whether your TV responds over Wi-Fi."))
    }
    var checking by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(messages) { listState.animateScrollToItem(messages.lastIndex) }

    fun add(message: String) { messages = ArrayList((messages + message).takeLast(40)) }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty() || checking) return
        draft = ""
        add("You: $text")
        val address = Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}").find(text)?.value
        if (address != null) {
            checking = true
            checkTv(address) { result ->
                add(result)
                checking = false
            }
        } else {
            add("Try “Check TV” followed by the TV's IP address. This preview checks the connection and listens for claps.")
        }
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Jarvis", style = MaterialTheme.typography.headlineMedium)
            Text("Compatibility preview", color = MaterialTheme.colorScheme.primary)
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(messages) { message ->
                    val fromUser = message.startsWith("You: ")
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (fromUser) Alignment.End else Alignment.Start) {
                        Surface(
                            color = if (fromUser) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                            shape = MaterialTheme.shapes.large,
                        ) { Text(if (fromUser) message.removePrefix("You: ") else message, Modifier.padding(12.dp)) }
                    }
                }
            }
            Text("Double claps detected: ${ClapSession.detections}")
            ClapSession.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (ClapSession.listening) {
                Text("Sensitivity")
                Slider(value = ClapSession.sensitivity, onValueChange = ClapSession::adjust,
                    modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = toggleListener) {
                    Text(if (ClapSession.listening) "Stop clap test" else "Start clap test")
                }
                OutlinedButton(onClick = { draft = "Check TV " }) { Text("Check TV") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it.take(140) }, modifier = Modifier.weight(1f),
                    placeholder = { Text("Message Jarvis") }, singleLine = true,
                )
                Button(onClick = ::send, enabled = draft.isNotBlank() && !checking) {
                    Text(if (checking) "Checking" else "Send")
                }
            }
        }
    }
}
