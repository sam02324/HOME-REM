package com.home.rem.jarvis

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.home.rem.jarvis.bridge.TvAppEntry

@Composable
internal fun TvAppsPane(
    context: Context,
    tv: WakeTarget?,
    back: () -> Unit,
    onCatalog: () -> Unit,
    onLaunch: (WakeTarget, TvAppEntry) -> Unit,
) {
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var paired by remember(tv) { mutableStateOf(tv != null && InstalledApps.paired(context, tv)) }
    var apps by remember(tv) { mutableStateOf(tv?.let { InstalledApps.cached(context, it) }.orEmpty()) }
    var status by remember { mutableStateOf<String?>(null) }

    fun update(result: Result<List<TvAppEntry>>) {
        busy = false
        paired = tv != null && InstalledApps.paired(context, tv)
        result.onSuccess { entries ->
            code = ""
            apps = entries
            status = if (entries.isEmpty()) "The TV reported no launchable apps." else "${entries.size} apps available."
            onCatalog()
        }.onFailure { status = InstalledApps.message(it) }
    }

    ScreenHeader("Installed TV apps", back)
    LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (tv == null) {
            item { Text("First save the TV’s IP and Wi‑Fi MAC address in Jarvis Settings.") }
        } else {
            item {
                Text(
                    if (paired) "Type “Open” followed by an app’s name, or choose an app below."
                    else "Install and open Jarvis TV Companion on the TV. Select Show pairing code, then enter it here.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.take(22) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("TV companion code") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                )
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy && code.count(Char::isLetterOrDigit) == 14,
                        onClick = { busy = true; status = "Pairing…"; InstalledApps.pair(context, tv, code, ::update) },
                    ) { Text(if (paired) "Pair again" else "Pair companion") }
                    if (paired) TextButton(
                        enabled = !busy,
                        onClick = { busy = true; status = "Refreshing…"; InstalledApps.refresh(context, tv, ::update) },
                    ) { Text("Refresh apps") }
                }
            }
            status?.let { message -> item { Text(message, style = MaterialTheme.typography.bodyMedium) } }
            if (paired) items(apps, key = { it.packageName }) { app ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(enabled = !busy) { onLaunch(tv, app) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(app.name, style = MaterialTheme.typography.bodyLarge)
                        if (apps.count { it.name.equals(app.name, ignoreCase = true) } > 1) {
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Open", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
                HorizontalDivider()
            }
        }
    }
}
