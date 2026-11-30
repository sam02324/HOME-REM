package com.home.rem.jarvis

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun VoiceTriggerDialog(current: VoiceTrigger, onClose: () -> Unit, onSave: (VoiceTrigger) -> Unit) {
    var draft by remember(current) { mutableStateOf(current.display) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun save() {
        val trigger = VoiceTrigger.parse(draft)
        if (trigger == null) {
            error = "Enter a word or phrase using English letters."
            return
        }
        checking = true
        scope.launch {
            try {
                val missing = withContext(Dispatchers.IO) { trigger.unknownWords(context) }
                if (missing.isEmpty()) onSave(trigger)
                else error = "The offline model doesn’t know “${missing.joinToString(", ")}”. Try a phonetic spelling using familiar words."
            } catch (_: IOException) {
                error = "Couldn’t check the offline vocabulary. Try saving again."
            } finally {
                checking = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!checking) onClose() },
        title = { Text("Change wake phrase") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Say your wake phrase before a command, such as “Friday, pause the TV”.")
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(VoiceTrigger.MaxLength); error = null },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !checking,
                    label = { Text("Wake phrase") },
                    supportingText = error?.let { message -> { Text(message) } },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    singleLine = true,
                )
                if (draft != VoiceTrigger.Default.display) {
                    TextButton(enabled = !checking, onClick = { draft = VoiceTrigger.Default.display; error = null }) {
                        Text("Use Jarvis")
                    }
                }
            }
        },
        dismissButton = { TextButton(enabled = !checking, onClick = onClose) { Text("Cancel") } },
        confirmButton = { TextButton(enabled = !checking && draft.isNotBlank(), onClick = ::save) { Text("Save phrase") } },
    )
}
