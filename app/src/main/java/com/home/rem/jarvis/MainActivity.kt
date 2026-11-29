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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.net.InetSocketAddress

class MainActivity : ComponentActivity() {
    private val wakeSettings by lazy { WakeSettings(this) }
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
                JarvisChat(wakeSettings, ::toggleListener, ::checkTv) { target, result ->
                    TvWake.request(this, target, result)
                }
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
            val ip = localIpv4(address)
            val manager = getSystemService(ConnectivityManager::class.java)
            val wifi = manager.allNetworks.firstOrNull {
                manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            val result = when {
                ip == null ->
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
private fun JarvisChat(
    wakeSettings: WakeSettings,
    toggleListener: () -> Unit,
    checkTv: (String, (String) -> Unit) -> Unit,
    wakeTv: (WakeTarget, (String) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf("") }
    var messages by rememberSaveable {
        mutableStateOf(arrayListOf("Set up the Vu, then type “Wake TV” or enable wake on double clap."))
    }
    var settingUp by rememberSaveable { mutableStateOf(false) }
    var pairingTarget by remember { mutableStateOf<WakeTarget?>(null) }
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
        val normalized = text.lowercase().trimEnd('.', '!', '?')
        if (normalized in setOf("wake tv", "wake the tv", "turn on the tv", "turn on tv")) {
            val target = wakeSettings.target
            if (target == null) {
                add("Set up your TV first so I know which device to wake.")
                settingUp = true
            } else {
                checking = true
                wakeTv(target) { result ->
                    add(result)
                    checking = false
                }
            }
        } else if (normalized in setOf("turn off the tv", "turn off tv", "turn the tv off", "turn it off", "tv off", "standby")) {
            val target = wakeSettings.target
            when {
                target == null -> {
                    add("Set up the TV address before using power commands.")
                    settingUp = true
                }
                !TvStandby.paired(context, target) -> {
                    add("Pair Jarvis with the TV first. Then send your off command again.")
                    pairingTarget = target
                }
                else -> {
                    checking = true
                    TvStandby.request(context, target) { result ->
                        add(result)
                        checking = false
                    }
                }
            }
        } else if (address != null || normalized == "check tv") {
            val checkAddress = address ?: wakeSettings.target?.address?.hostAddress
            if (checkAddress == null) {
                add("Enter the TV's IP address after “Check TV”, or save it in TV setup.")
                return
            }
            checking = true
            checkTv(checkAddress) { result ->
                add(result)
                checking = false
            }
        } else {
            add("Try “Wake TV”, “Turn off the TV”, or “Check TV”.")
        }
    }

    if (settingUp) {
        WakeSetupDialog(wakeSettings, onClose = { settingUp = false }, onSave = {
            settingUp = false
            add(if (wakeSettings.clapEnabled) {
                "TV saved. Start listening to wake it with two claps. Restart listening if you changed the voice setting."
            } else {
                "TV saved. Type “Wake TV” or start listening for any voice commands you enabled."
            })
        })
    }
    pairingTarget?.let { target ->
        TvPairDialog(target, onClose = { pairingTarget = null }, onPaired = {
            pairingTarget = null
            add("TV paired. You can now send “Turn off the TV”.")
        })
    }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Jarvis", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                TextButton(onClick = {
                    val target = wakeSettings.target
                    if (target == null) settingUp = true else pairingTarget = target
                }) { Text("Pair TV") }
            }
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
            ClapSession.wakeFeedback?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            ClapSession.voiceStatus?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            if (ClapSession.listening) {
                Text("Clap sensitivity")
                Slider(value = ClapSession.sensitivity, onValueChange = ClapSession::adjust,
                    modifier = Modifier.fillMaxWidth())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = toggleListener) {
                    Text(if (ClapSession.listening) "Stop listening" else "Start listening")
                }
                OutlinedButton(onClick = { settingUp = true }) { Text("TV setup") }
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

@Composable
private fun WakeSetupDialog(settings: WakeSettings, onClose: () -> Unit, onSave: () -> Unit) {
    val saved = remember { settings.target }
    var address by rememberSaveable { mutableStateOf(saved?.address?.hostAddress.orEmpty()) }
    var mac by rememberSaveable { mutableStateOf(saved?.macAddress.orEmpty()) }
    var clapEnabled by rememberSaveable { mutableStateOf(settings.clapEnabled) }
    var voiceEnabled by rememberSaveable { mutableStateOf(settings.voiceEnabled) }
    val target = WakeTarget.parse(address, mac)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("TV setup") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter the TV's IP address and Wi-Fi MAC address. On the Vu, check Network & Internet or About → Status.")
                OutlinedTextField(address, { address = it.take(15) }, label = { Text("TV IP address") }, singleLine = true)
                OutlinedTextField(mac, { mac = it.take(17) }, label = { Text("TV Wi-Fi MAC address") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(clapEnabled, { clapEnabled = it })
                    Text("Wake on double clap")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(voiceEnabled, { voiceEnabled = it })
                    Text("Offline voice commands")
                }
                if (voiceEnabled) Text("Say “Jarvis, turn on the TV” or “Jarvis, turn off the TV”. Pair the TV for power-off.")
            }
        },
        confirmButton = {
            TextButton(enabled = target != null, onClick = {
                if (target != null) {
                    settings.save(target, clapEnabled, voiceEnabled)
                    onSave()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

@Composable
private fun TvPairDialog(target: WakeTarget, onClose: () -> Unit, onPaired: () -> Unit) {
    val context = LocalContext.current
    var pin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Requesting a code from the TV…") }
    var waitingForPin by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }

    DisposableEffect(target) {
        var active = true
        TvStandby.beginPairing(context, target) { error ->
            if (active) {
                waitingForPin = error == null
                message = error ?: "Enter the six characters shown on your TV."
            }
        }
        onDispose {
            active = false
            TvStandby.cancelPairing()
        }
    }

    AlertDialog(
        onDismissRequest = { if (!submitting) onClose() },
        title = { Text("Pair TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message)
                if (waitingForPin) {
                    OutlinedTextField(pin, { raw -> pin = raw.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(6) },
                        label = { Text("TV pairing code") }, singleLine = true, enabled = !submitting)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = waitingForPin && pin.length == 6 && !submitting, onClick = {
                submitting = true
                TvStandby.enterCode(context, pin) { problem ->
                    submitting = false
                    if (problem == null) onPaired()
                    else message = problem
                }
            }) { Text("Pair") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !submitting) { Text("Close") } },
    )
}
