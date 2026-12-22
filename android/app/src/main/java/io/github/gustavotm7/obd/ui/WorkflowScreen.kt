package io.github.gustavotm7.obd.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import io.github.gustavotm7.obd.workflows.StepView
import io.github.gustavotm7.obd.workflows.UserAction
import io.github.gustavotm7.obd.workflows.Workflow

fun sevColor(s: Severity) = when (s) {
    Severity.BAD -> Palette.bad
    Severity.WARN -> Palette.warn
    Severity.OK -> Palette.ok
    Severity.INFO -> Palette.muted
}

fun sevLabel(s: Severity) = when (s) {
    Severity.BAD -> "Problem"
    Severity.WARN -> "Check"
    Severity.OK -> "OK"
    Severity.INFO -> "Note"
}

/** Runs one guided workflow: steps with live readouts, then the findings. */
@Composable
fun WorkflowScreen(
    wf: Workflow,
    onClose: () -> Unit,
    onRestart: () -> Unit,
    /** Offered on the results when the workflow can make a PDF report (the pre-purchase check). */
    onPdf: ((List<Finding>) -> Unit)? = null,
) {
    val st by wf.state.collectAsStateWithLifecycle()
    val hostView = LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        hostView.keepScreenOn = true
        onDispose { hostView.keepScreenOn = false }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClose).heightIn(min = 44.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(if (st.done) "‹ Tools" else "✕ Cancel", color = Palette.accent, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(12.dp))
            Text(wf.title, style = MaterialTheme.typography.titleSmall, color = Palette.muted)
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val findings = st.findings
            when {
                st.error != null -> SectionCard {
                    Text("Stopped", color = Palette.bad, style = MaterialTheme.typography.titleMedium)
                    Text(st.error!!)
                    Spacer(Modifier.height(10.dp))
                    BigButton("Run again", onRestart)
                }
                findings != null -> Results(wf.title, findings, onClose, onRestart, onPdf)
                st.step != null -> Step(wf, st.step!!)
                else -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun Step(wf: Workflow, v: StepView) {
    // Step dots
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 1..v.count) {
            Box(Modifier.size(if (i == v.index) 10.dp else 8.dp).clip(CircleShape).background(if (i <= v.index) Palette.accent else Palette.line))
        }
        Spacer(Modifier.width(6.dp))
        Text("Step ${v.index} of ${v.count}", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
    }
    SectionCard {
        Text(v.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(v.instruction, style = MaterialTheme.typography.bodyLarge)
        v.progress?.let {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
        }
        if (v.readouts.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            v.readouts.forEach { r ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.label, color = Palette.muted, modifier = Modifier.width(110.dp))
                    Text(r.value, style = Mono.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold, color = r.severity?.let { sevColor(it) } ?: Palette.ink)
                }
            }
        }
        v.inputHint?.let { hint ->
            var text by remember(v) { mutableStateOf(v.inputValue) }
            var scanning by remember { mutableStateOf(false) }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.uppercase(); wf.input = text },
                    label = { Text(hint) },
                    singleLine = true,
                    textStyle = Mono,
                    keyboardOptions = if (v.numeric) KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
                    else KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                )
                if (v.scanVin) BigOutlinedButton("Scan", { scanning = true }, Modifier.width(96.dp))
            }
            if (scanning) {
                VinScannerDialog(onDismiss = { scanning = false }, onResult = { vin ->
                    text = vin
                    wf.input = vin
                    scanning = false
                })
            }
        }
    }
    if (v.primary != null || v.secondary != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            v.primary?.let { BigButton(it, { wf.act(UserAction.Primary) }, Modifier.weight(1f)) }
            v.secondary?.let { BigOutlinedButton(it, { wf.act(UserAction.Secondary) }, Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Results(title: String, findings: List<Finding>, onClose: () -> Unit, onRestart: () -> Unit, onPdf: ((List<Finding>) -> Unit)?) {
    val context = LocalContext.current
    val verdict = findings.firstOrNull()
    verdict?.let { v ->
        SectionCard {
            Text(sevLabel(v.severity).uppercase(), color = sevColor(v.severity), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(v.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (v.detail.isNotEmpty()) Text(v.detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
    findings.drop(1).forEach { f ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Box(Modifier.padding(top = 2.dp).width(64.dp)) { Pill(sevLabel(f.severity), sevColor(f.severity)) }
            Column(Modifier.weight(1f)) {
                Text(f.title, style = MaterialTheme.typography.bodyLarge)
                if (f.detail.isNotEmpty()) Text(f.detail, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    onPdf?.let { pdf -> BigButton("PDF report", { pdf(findings) }) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BigOutlinedButton(if (onPdf != null) "Share text" else "Share", {
            val text = title + "\n" + findings.joinToString("\n") { "[${sevLabel(it.severity)}] ${it.title}" + if (it.detail.isNotEmpty()) "\n    ${it.detail}" else "" }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, text)
            }
            context.startActivity(Intent.createChooser(send, "Share result"))
        }, Modifier.weight(1f))
        BigOutlinedButton("Run again", onRestart, Modifier.weight(1f))
    }
    BigButton("Done", onClose)
}
