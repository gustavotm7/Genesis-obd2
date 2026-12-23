package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.gustavotm7.obd.BuildConfig
import kotlinx.coroutines.launch

/** Shown until the first adapter is connected: what to do, and a way to look around without one. */
@Composable
fun FirstRunCard(onConnect: () -> Unit, onDemo: () -> Unit) {
    SectionCard {
        Text("Start here", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        listOf(
            "Plug an ELM327-type adapter into the car's OBD port.",
            "Switch the ignition on. The engine can stay off.",
            "Connect. The app finds the protocol and reads every system it can reach.",
        ).forEachIndexed { i, t -> Text("${i + 1}.  $t", style = MaterialTheme.typography.bodyMedium) }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Connect", onConnect, Modifier.weight(1f))
            BigOutlinedButton("Try a demo car", onDemo, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "The app only reads. The one thing it can change is erasing fault codes, and it always asks first. " +
                "While driving, leave the phone to a passenger.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
    }
}

@Composable
fun CrashCard(vm: MainViewModel) {
    var reporting by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Text("The app closed unexpectedly last time", style = MaterialTheme.typography.titleMedium, color = Palette.warn)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Share a report", { reporting = true }, Modifier.weight(1f))
            BigOutlinedButton("Dismiss", vm::forgetCrash, Modifier.weight(1f))
        }
    }
    if (reporting) ProblemDialog(vm, onDone = { shared -> reporting = false; if (shared) vm.forgetCrash() })
}

/** App version and the way to report a problem; at the end of the connection sheet. */
@Composable
fun HelpCard(vm: MainViewModel) {
    var reporting by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Label("Help")
        Text("OBD Bench ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        Spacer(Modifier.height(8.dp))
        BigOutlinedButton("Report a problem", { reporting = true })
    }
    if (reporting) ProblemDialog(vm, onDone = { reporting = false })
}

@Composable
private fun ProblemDialog(vm: MainViewModel, onDone: (shared: Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var what by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        containerColor = Palette.card,
        title = { Text("Report a problem") },
        text = {
            Column {
                OutlinedTextField(
                    what, { what = it }, Modifier.fillMaxWidth(),
                    label = { Text("What did you do, and what happened?") }, minLines = 3,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Makes a text file with this, your phone model, the adapter and the end of the session log. " +
                        "The car's serial number and GPS positions are left out. You choose who gets it.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    shareFiles(context, listOf(vm.problemReport(what)), "text/plain")
                    onDone(true)
                }
            }) { Text("Share") }
        },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Cancel") } },
    )
}
