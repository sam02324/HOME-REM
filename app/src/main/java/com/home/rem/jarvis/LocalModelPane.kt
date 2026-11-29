package com.home.rem.jarvis

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun LocalModelPane(model: LocalModel, back: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::installFromFile)
    }
    var removing by rememberSaveable { mutableStateOf(false) }
    ScreenHeader("Offline AI", back)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Qwen2.5 0.5B", style = MaterialTheme.typography.titleLarge)
        Text("Optional model for free-form chat. After installation, replies stay on this phone. TV controls work without the model.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!model.supported) {
            Text("This installation cannot run the model. It requires a 64-bit Android runtime. Voice and TV commands are still available.")
        } else if (model.installing) {
            LinearProgressIndicator(progress = { model.progress }, modifier = Modifier.fillMaxWidth())
            Text("Installing model · ${(model.progress * 100).toInt()}%")
            OutlinedButton(model::cancelInstallation, Modifier.fillMaxWidth()) { Text("Cancel installation") }
        } else if (model.installed) {
            Text("Installed on this phone", color = MaterialTheme.colorScheme.primary)
            Text("Return to chat and ask a short question. Replies can take longer on older phones.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { removing = true }, enabled = !model.replying, modifier = Modifier.fillMaxWidth()) { Text("Remove model") }
        } else {
            Text("491 MB download. Use Wi‑Fi and keep at least 550 MB free.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(model::installFromDownload, Modifier.fillMaxWidth().heightIn(min = 46.dp)) { Text("Download model") }
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Import downloaded file") }
        }
        model.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    if (removing) AlertDialog(
        onDismissRequest = { removing = false }, title = { Text("Remove the local model?") },
        text = { Text("This frees the model’s storage. TV settings and chat history stay on the phone.") },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { model.remove(); removing = false }) { Text("Remove") } },
    )
}
