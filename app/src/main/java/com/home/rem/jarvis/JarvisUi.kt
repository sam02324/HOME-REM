package com.home.rem.jarvis

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

private enum class Screen { Chat, Settings, Model, Apps }
private const val tvHelp = "Try “Open YouTube”, “List TV apps”, “Pause playback”, “Volume down”, or “Check connection”."

@Composable
internal fun JarvisApp(
    context: Context,
    settings: WakeSettings,
    toggleListener: () -> Unit,
    reloadListener: () -> Unit,
    checkTv: (String, (String) -> Unit) -> Unit,
) {
    var screen by rememberSaveable { mutableStateOf(Screen.Chat) }
    var draft by rememberSaveable { mutableStateOf("") }
    var pairing by remember { mutableStateOf<WakeTarget?>(null) }
    var proposedAction by remember { mutableStateOf<TvRequest?>(null) }
    var pending by remember { mutableStateOf(false) }
    var savedVersion by remember { mutableIntStateOf(0) }
    val target = remember(savedVersion) { settings.target }
    val paired = remember(savedVersion) { target?.let { TvRemote.paired(context, it) } == true }
    val focus = LocalFocusManager.current
    val model = remember { LocalModel.get(context) }

    val result: (String) -> Unit = { response ->
        pending = false
        Conversation.add(response)
    }

    fun openInstalled(selected: WakeTarget, name: String) {
        pending = true
        InstalledApps.launch(context, selected, name) { response ->
            reloadListener()
            result(response)
        }
    }

    fun runRemote(selected: WakeTarget?, action: TvRemoteAction) {
        when {
            selected == null -> {
                result("Save the TV’s IP and Wi‑Fi MAC address in Settings first.")
                screen = Screen.Settings
            }
            !TvRemote.paired(context, selected) -> {
                result("Open Settings → Pair TV for power off, Home, and volume. Then send the command again.")
                pairing = selected
            }
            else -> {
                pending = true
                if (action == TvRemoteAction.Key.Standby) InstalledApps.cancelLaunch()
                TvRemote.request(context, selected, action, result)
            }
        }
    }

    fun runRequest(request: TvRequest) {
        val selected = settings.target
        val launch = request.remoteAction as? TvRemoteAction.Launch
        when (request) {
            TvRequest.Setup -> result(
                "Connect both devices to the same Wi‑Fi. On the TV, find its IP and Wi‑Fi MAC in Network & Internet or About → Status. Enter both in Jarvis Settings, then tap Save TV settings."
            )
            TvRequest.PairingHelp -> result(
                "Turn the TV on. In Jarvis Settings, save the TV’s addresses, then tap Pair TV. Enter the six characters on the TV. If no code appears, type “Check connection”."
            )
            TvRequest.WakeHelp -> result(
                "On the Vu, enable Wake on Wireless Network and confirm the Wi‑Fi MAC in Jarvis Settings. Try “Wake TV” from standby. If the TV stayed offline after a power cut, turn it on with the physical remote and check Wi‑Fi."
            )
            TvRequest.Connection -> if (selected == null) {
                val status = if (model.isReady) "Offline AI is installed. " else ""
                result("${status}The TV still needs setup. Add its IP and Wi‑Fi MAC in Jarvis Settings, then try “Check connection”.")
            } else {
                pending = true
                checkTv(selected.address.hostAddress.orEmpty(), result)
            }
            else -> when {
                selected == null -> {
                    result("Save the TV’s IP and Wi‑Fi MAC address in Settings first.")
                    screen = Screen.Settings
                }
                request == TvRequest.Wake -> {
                    pending = true
                    TvWake.request(context, selected, result)
                }
                launch != null && InstalledApps.paired(context, selected) -> openInstalled(selected, launch.appName)
                else -> runRemote(selected, requireNotNull(request.remoteAction))
            }
        }
    }

    fun send(value: String) {
        val message = value.trim()
        if (message.isEmpty() || pending || model.replying) return
        focus.clearFocus()
        draft = ""
        Conversation.add(message, true)
        val command = TvRequest.normalize(message)
        val words = SpokenTvCommands.clean(TvRequest.requestWords(command))
        val direct = TvRequest.direct(command) ?: SpokenTvCommands.request(words)
        val implied = TvRequest.impliedPower(command)
        val requestedApp = InstalledApps.requestedName(command)
        val volume = SpokenTvCommands.volume(words)
        when {
            command in setOf("list tv apps", "show tv apps", "installed tv apps", "what apps are installed on the tv") -> screen = Screen.Apps
            volume != null -> runRemote(target, volume)
            direct != null -> runRequest(direct)
            implied != null -> proposedAction = implied
            command.startsWith("check tv ") && localIpv4(command.removePrefix("check tv ")) != null -> {
                pending = true
                checkTv(command.removePrefix("check tv "), result)
            }
            requestedApp != null && target != null && InstalledApps.paired(context, target) -> openInstalled(target, requestedApp)
            requestedApp != null -> {
                result("Pair Jarvis TV Companion to open apps by their installed names.")
                screen = Screen.Apps
            }
            model.isReady && TvRequest.concernsTv(command) -> {
                model.interpret(message) { outcome ->
                    outcome.fold(
                        onSuccess = { request ->
                            when {
                                request == null -> result(tvHelp)
                                request == TvRequest.Wake || request.remoteAction != null -> {
                                    if (!TvRequest.canSuggestAction(command)) result(tvHelp)
                                    else if (screen == Screen.Chat) proposedAction = request
                                }
                                else -> runRequest(request)
                            }
                        },
                        onFailure = { error ->
                            val hint = when (val issue = error.message) {
                                "Stopped." -> issue
                                "TV request timed out." -> "$issue $tvHelp"
                                else -> issue?.takeIf { it.startsWith("Memory is low.") }
                            }
                            result(hint ?: "Couldn’t interpret that request. $tvHelp")
                        },
                    )
                }
            }
            else -> result(tvHelp)
        }
    }

    BackHandler(screen != Screen.Chat) { screen = if (screen == Screen.Settings) Screen.Chat else Screen.Settings }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 650.dp).fillMaxWidth().fillMaxHeight()) {
                when (screen) {
                    Screen.Chat -> ChatPane(
                        draft = draft,
                        setDraft = { draft = it.take(700) },
                        pending = pending || model.replying,
                        sendEnabled = !pending && !model.replying,
                        stopReply = if (model.replying) model::stopReply else null,
                        ready = target != null,
                        openSettings = { focus.clearFocus(); screen = Screen.Settings },
                        toggleListener = toggleListener,
                        send = ::send,
                    )
                    Screen.Settings -> SettingsPane(
                        settings = settings,
                        paired = paired,
                        onBack = { screen = Screen.Chat },
                        onModel = { screen = Screen.Model },
                        onApps = { screen = Screen.Apps },
                        onListeningChanged = reloadListener,
                        onSave = { selected, clap, voice, sensitivity, pair ->
                            settings.save(selected, clap, voice, sensitivity)
                            savedVersion++
                            reloadListener()
                            if (pair) pairing = selected else screen = Screen.Chat
                        },
                    )
                    Screen.Model -> LocalModelPane(model) { screen = Screen.Settings }
                    Screen.Apps -> TvAppsPane(
                        context, target,
                        back = { screen = Screen.Settings },
                        onCatalog = reloadListener,
                        onLaunch = { selected, app ->
                            screen = Screen.Chat
                            Conversation.add("Open ${app.name}", true)
                            openInstalled(selected, app.packageName)
                        },
                    )
                }
            }
        }
    }

    proposedAction?.let { request ->
        val label = request.remoteAction?.label ?: "Wake the TV"
        AlertDialog(
            onDismissRequest = { proposedAction = null },
            title = { Text("$label?") },
            dismissButton = { TextButton(onClick = { proposedAction = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = { proposedAction = null; runRequest(request) }) { Text(label) }
            },
        )
    }

    pairing?.let { selected ->
        TvPairDialog(selected, onClose = { pairing = null }, onPaired = {
            pairing = null
            savedVersion++
            Conversation.add("TV paired. Try “Open Netflix”, “Pause playback”, or “Turn off the TV”.")
        })
    }
}

@Composable
private fun ChatPane(
    draft: String,
    setDraft: (String) -> Unit,
    pending: Boolean,
    sendEnabled: Boolean,
    stopReply: (() -> Unit)?,
    ready: Boolean,
    openSettings: () -> Unit,
    toggleListener: () -> Unit,
    send: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val messages = Conversation.messages
    val list = rememberLazyListState()
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(Conversation.revision, pending) {
        if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex + if (pending) 1 else 0)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(start = 18.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BrandMark(Modifier.size(35.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text("Jarvis", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(if (ready) "Local TV control" else "TV setup needed", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            IconButton(onClick = openSettings, modifier = Modifier.semantics { contentDescription = "Settings" }) {
                DrawGlyph(Glyph.Settings, colors.onSurface, Modifier.size(22.dp))
            }
        }
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.55f))

        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (keyboardOpen) {
                    Text("Ask Jarvis", style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
                } else Column(
                    Modifier.widthIn(max = 365.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    BrandMark(Modifier.size(58.dp))
                    Text("What can I do for your TV?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                    Text("Type a command or choose an action below.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(5.dp))
                    if (ready) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            QuickAction("Wake TV", Modifier.weight(1f)) { send("Wake TV") }
                            QuickAction("Turn off TV", Modifier.weight(1f)) { send("Turn off the TV") }
                        }
                        QuickAction("Check connection", Modifier.fillMaxWidth()) { send("Check connection") }
                    } else QuickAction("Set up TV", Modifier.fillMaxWidth(), openSettings)
                }
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = list,
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(19.dp),
            ) {
                items(messages) { message ->
                    if (message.fromUser) {
                        Box(Modifier.fillMaxWidth().padding(start = 40.dp), contentAlignment = Alignment.CenterEnd) {
                            Surface(shape = RoundedCornerShape(21.dp), color = colors.surfaceVariant, contentColor = colors.onSurface) {
                                Text(message.text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                            BrandMark(Modifier.size(28.dp))
                            Text(message.text, Modifier.weight(1f).padding(top = 2.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (pending) item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Working…", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        if (stopReply != null) TextButton(onClick = stopReply) { Text("Stop") }
                    }
                }
            }
        }

        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp)) {
            if (!keyboardOpen) Row(Modifier.fillMaxWidth().padding(start = 7.dp, end = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                val voiceLevel = ClapSession.voiceLevel
                if (voiceLevel != null) {
                    Row(
                        modifier = Modifier.semantics { contentDescription = "Microphone input level" },
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(3) { bar ->
                            Box(
                                Modifier.width(2.dp).height((5 + bar * 4).dp)
                                    .background(if (bar < voiceLevel) colors.primary else colors.outline, CircleShape)
                            )
                        }
                    }
                } else Box(Modifier.size(7.dp).background(if (ClapSession.listening) colors.primary else colors.outline, CircleShape))
                Text(
                    if (ClapSession.listening) ClapSession.voiceStatus ?: "Listening for claps" else "Listening paused",
                    Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                TextButton(onClick = toggleListener) { Text(if (ClapSession.listening) "Pause" else "Listen") }
            }
            ClapSession.problem?.let {
                Text(it, Modifier.padding(horizontal = 7.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            val shape = RoundedCornerShape(26.dp)
            val canSend = draft.isNotBlank() && sendEnabled
            Row(
                Modifier.fillMaxWidth().clip(shape).background(colors.surfaceVariant).border(1.dp, colors.outlineVariant, shape)
                    .padding(start = 18.dp, top = 4.dp, end = 5.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                BasicTextField(
                    value = draft, onValueChange = setDraft, modifier = Modifier.weight(1f)
                        .semantics { contentDescription = "Message Jarvis" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    singleLine = true, cursorBrush = SolidColor(colors.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) send(draft) }),
                    decorationBox = { field ->
                        Box {
                            if (draft.isEmpty()) Text("Message Jarvis", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                            field()
                        }
                    },
                )
                IconButton(onClick = { send(draft) }, enabled = canSend, modifier = Modifier.size(48.dp)
                    .semantics { contentDescription = "Send" }) {
                Box(Modifier.size(36.dp).background(if (canSend) colors.onSurface else Color(0xFF454545), CircleShape),
                        contentAlignment = Alignment.Center) {
                        DrawGlyph(Glyph.Send, if (canSend) colors.background else colors.onSurfaceVariant, Modifier.size(21.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickAction(label: String, modifier: Modifier, action: () -> Unit) {
    val shape = RoundedCornerShape(15.dp)
    Row(
        modifier.heightIn(min = 46.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(role = Role.Button, onClick = action).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        DrawGlyph(Glyph.Forward, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.size(15.dp))
    }
}

@Composable
private fun SettingsPane(
    settings: WakeSettings,
    paired: Boolean,
    onBack: () -> Unit,
    onModel: () -> Unit,
    onApps: () -> Unit,
    onListeningChanged: () -> Unit,
    onSave: (WakeTarget, Boolean, Boolean, Float, Boolean) -> Unit,
) {
    val saved = remember { settings.target }
    var ip by rememberSaveable { mutableStateOf(saved?.address?.hostAddress.orEmpty()) }
    var mac by rememberSaveable { mutableStateOf(saved?.macAddress.orEmpty()) }
    var clap by rememberSaveable { mutableStateOf(settings.clapEnabled) }
    var voice by rememberSaveable { mutableStateOf(settings.voiceEnabled) }
    var trigger by remember { mutableStateOf(settings.voiceTrigger) }
    var settingTrigger by rememberSaveable { mutableStateOf(false) }
    var sensitivity by rememberSaveable { mutableFloatStateOf(settings.clapSensitivity) }
    var clearing by rememberSaveable { mutableStateOf(false) }
    val target = WakeTarget.parse(ip, mac)
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current

    fun applyListening() {
        settings.saveListening(clap, voice, sensitivity)
        onListeningChanged()
    }

    ScreenHeader("Settings", onBack)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Your TV", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Find the IP and Wi‑Fi MAC addresses in the TV’s network settings.", color = colors.onSurfaceVariant)
        OutlinedTextField(ip, { ip = it.take(15) }, Modifier.fillMaxWidth(), label = { Text("TV IP address") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next))
        OutlinedTextField(mac, { mac = it.take(17) }, Modifier.fillMaxWidth(), label = { Text("TV Wi‑Fi MAC address") }, singleLine = true)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (paired && saved?.macAddress == target?.macAddress) "TV paired" else "Pair for remote controls", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
            TextButton(enabled = target != null, onClick = {
                focus.clearFocus()
                if (target != null) onSave(target, clap, voice, sensitivity, true)
            }) { Text(if (paired) "Pair again" else "Pair TV") }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Text("Listening", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        OptionRow("Wake on double clap", "Two claps only send a wake signal.", clap) { clap = it; applyListening() }
        OptionRow("Offline voice commands", "Starts when Jarvis opens. Say “${trigger.display}, test voice”.", voice) {
            voice = it
            applyListening()
        }
        QuickAction("Wake phrase · ${trigger.display}", Modifier.fillMaxWidth()) { settingTrigger = true }
        Column {
            Text("Clap sensitivity", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = sensitivity,
                onValueChange = { sensitivity = it },
                onValueChangeFinished = ::applyListening,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Claps detected this session: ${ClapSession.detections}", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Button(enabled = target != null, onClick = { if (target != null) onSave(target, clap, voice, sensitivity, false) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)) { Text("Save TV settings") }
        HorizontalDivider(color = colors.outlineVariant)
        QuickAction("Installed TV apps", Modifier.fillMaxWidth(), onApps)
        QuickAction("Offline AI", Modifier.fillMaxWidth(), onModel)
        if (Conversation.messages.isNotEmpty()) TextButton(onClick = { clearing = true }) { Text("Clear chat history") }
    }
    if (settingTrigger) VoiceTriggerDialog(trigger, onClose = { settingTrigger = false }) { selected ->
        settings.saveVoiceTrigger(selected)
        trigger = selected
        settingTrigger = false
        onListeningChanged()
    }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false }, title = { Text("Clear chat history?") },
        text = { Text("This removes the messages stored on this phone.") },
        dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { Conversation.clear(); clearing = false }) { Text("Clear") } },
    )
}

@Composable
private fun OptionRow(label: String, description: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = enabled, onCheckedChange = change, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
internal fun ScreenHeader(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "Back" }) {
            DrawGlyph(Glyph.Back, MaterialTheme.colorScheme.onSurface, Modifier.size(22.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun TvPairDialog(target: WakeTarget, onClose: () -> Unit, onPaired: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var pin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Requesting a code from the TV…") }
    var waiting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(target) {
        var active = true
        TvRemote.beginPairing(context, target) { error ->
            if (active) {
                waiting = error == null
                message = error ?: "Enter the six characters displayed on the TV."
            }
        }
        onDispose { active = false; TvRemote.cancelPairing() }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() }, title = { Text("Pair TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(message)
                if (waiting) OutlinedTextField(pin, { input -> pin = input.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(6) },
                    Modifier.fillMaxWidth(), label = { Text("TV pairing code") }, singleLine = true, enabled = !busy)
            }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Close") } },
        confirmButton = { TextButton(enabled = waiting && pin.length == 6 && !busy, onClick = {
            busy = true
            TvRemote.enterCode(context, pin) { error ->
                busy = false
                if (error == null) onPaired() else message = error
            }
        }) { Text("Pair") } },
    )
}

private enum class Glyph { Send, Settings, Forward, Back }

@Composable
private fun BrandMark(modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.background(Color(0xFF202020), CircleShape)) {
        val bar = size.width * 0.06f
        listOf(0.19f, 0.35f, 0.49f, 0.30f, 0.18f).forEachIndexed { index, height ->
            val x = size.width * (0.25f + 0.125f * index)
            drawLine(accent, Offset(x, size.height * (0.5f - height / 2)), Offset(x, size.height * (0.5f + height / 2)), bar, StrokeCap.Round)
        }
    }
}

@Composable
private fun DrawGlyph(glyph: Glyph, tint: Color, modifier: Modifier) {
    Canvas(modifier) {
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        val stroke = size.width * 0.085f
        fun line(a: Offset, b: Offset) = drawLine(tint, a, b, stroke, StrokeCap.Round)
        when (glyph) {
            Glyph.Send -> {
                line(point(0.5f, 0.81f), point(0.5f, 0.22f))
                line(point(0.5f, 0.22f), point(0.24f, 0.47f))
                line(point(0.5f, 0.22f), point(0.76f, 0.47f))
            }
            Glyph.Settings -> {
                drawCircle(tint, size.width * 0.27f, style = Stroke(stroke))
                drawCircle(tint, size.width * 0.105f, style = Stroke(stroke * 0.85f))
                repeat(8) { index ->
                    val angle = index * Math.PI / 4
                    val x = cos(angle).toFloat()
                    val y = sin(angle).toFloat()
                    line(point(0.5f + 0.28f * x, 0.5f + 0.28f * y), point(0.5f + 0.40f * x, 0.5f + 0.40f * y))
                }
            }
            Glyph.Forward -> {
                line(point(0.34f, 0.22f), point(0.62f, 0.5f))
                line(point(0.62f, 0.5f), point(0.34f, 0.78f))
            }
            Glyph.Back -> {
                line(point(0.21f, 0.5f), point(0.79f, 0.5f))
                line(point(0.21f, 0.5f), point(0.46f, 0.25f))
                line(point(0.21f, 0.5f), point(0.46f, 0.75f))
            }
        }
    }
}
