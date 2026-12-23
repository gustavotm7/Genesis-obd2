package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.TermLine
import io.github.gustavotm7.obd.elm.SessionState

/** Quick buttons: a label and the commands it sends, in order. */
private data class Quick(val label: String, val commands: List<String>)

private val QUICK = listOf(
    Quick("ATI", listOf("ATI")),
    Quick("Voltage", listOf("ATRV")),
    Quick("Protocol", listOf("ATDP")),
    Quick("0100", listOf("0100")),
    Quick("RPM", listOf("010C")),
    Quick("Speed", listOf("010D")),
    Quick("Coolant", listOf("0105")),
    Quick("Codes", listOf("03")),
    Quick("VIN", listOf("0902")),
    Quick("ABS mode", listOf("ATH0", "ATCAF1", "ATSH7D1", "ATCRA7D9")),
    Quick("ABS codes", listOf("18 00 FF 00")),
    Quick("Engine mode", listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP6", "ATAT1")),
)

@Composable
fun TerminalScreen(vm: MainViewModel) {
    val lines by vm.terminal.lines.collectAsStateWithLifecycle()
    val history by vm.terminal.history.collectAsStateWithLifecycle()
    val pending by vm.terminal.pending.collectAsStateWithLifecycle()
    val state by vm.session.state.collectAsStateWithLifecycle()
    val busy by vm.session.busy.collectAsStateWithLifecycle()
    val connected = state is SessionState.Ready

    var input by rememberSaveable { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    fun send() {
        vm.terminal.submit(listOf(input))
        input = ""
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            itemsIndexed(lines) { _, l ->
                val color = when (l.kind) {
                    TermLine.Kind.CMD -> Palette.fl
                    TermLine.Kind.REPLY -> Palette.ink
                    TermLine.Kind.ERROR -> Palette.bad
                    TermLine.Kind.INFO -> Palette.muted
                }
                Text(if (l.kind == TermLine.Kind.CMD) "> ${l.text}" else l.text, style = Mono, color = color)
            }
        }

        if (!connected) {
            Text(
                "Connect to the adapter (or the demo) to send commands.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                color = Palette.warn,
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(QUICK) { q ->
                AssistChip(
                    onClick = { vm.terminal.submit(q.commands) },
                    label = { Text(q.label) },
                    enabled = connected,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                IconButton(onClick = { showHistory = true }, enabled = history.isNotEmpty(), modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.List, contentDescription = "History")
                }
                DropdownMenu(expanded = showHistory, onDismissRequest = { showHistory = false }) {
                    history.forEach { h ->
                        DropdownMenuItem(text = { Text(h, style = Mono) }, onClick = {
                            input = h
                            showHistory = false
                        })
                    }
                }
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it.uppercase() },
                modifier = Modifier.weight(1f),
                singleLine = true,
                textStyle = Mono,
                placeholder = { Text("ATI, 0100, 18 00 FF 00…", style = Mono) },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { send() }),
                shape = RoundedCornerShape(12.dp),
            )
            FilledIconButton(onClick = ::send, modifier = Modifier.padding(start = 6.dp).size(52.dp)) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
            }
            IconButton(onClick = vm.terminal::clear, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.Delete, contentDescription = "Clear")
            }
        }
        if (busy) Text("Adapter busy…", Modifier.padding(start = 16.dp, bottom = 4.dp), color = Palette.muted)
    }

    pending?.let { p ->
        AlertDialog(
            onDismissRequest = vm.terminal::cancel,
            title = { Text(p.title) },
            text = { Text("${p.warning}\n\nCommand: ${p.command}") },
            confirmButton = {
                TextButton(onClick = vm.terminal::confirm, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Send", color = Palette.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = vm.terminal::cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
            },
        )
    }
}
