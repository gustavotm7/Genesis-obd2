package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.workflows.Check
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Readout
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

/** One guided test on one page: what to do now with the live value, the steps below it, then the result. */
@Composable
fun WorkflowScreen(wf: Workflow, tool: Tool, onClose: () -> Unit, onRestart: () -> Unit) {
    val st by wf.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    KeepScreenOn(!st.done)
    Column(Modifier.fillMaxSize()) {
        BackRow(if (st.done) "‹ Back" else "✕ Cancel", wf.title, tool.help, onClose)
        val findings = st.findings
        val step = st.step
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                st.error != null -> SectionCard {
                    Text("Stopped", color = Palette.bad, style = MaterialTheme.typography.titleMedium)
                    Text(st.error!!)
                }
                findings != null -> Results(findings)
                step != null -> StepCard(wf, step)
                else -> LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (wf.steps.size > 1 && step != null) StepList(wf.steps, st.results, step.index)
            Spacer(Modifier.height(8.dp))
        }
        when {
            st.done -> ActionBar {
                BarButton("Done", onClose, main = true)
                BarButton("Run again", onRestart)
                if (findings != null) BarButton("Share", {
                    val text = wf.title + "\n" + findings.joinToString("\n") { "[${sevLabel(it.severity)}] ${it.title}" + if (it.detail.isNotEmpty()) "\n    ${it.detail}" else "" }
                    shareText(context, wf.title, text)
                })
            }
            step?.primary != null || step?.secondary != null -> ActionBar {
                step.primary?.let { BarButton(it, { wf.act(UserAction.PRIMARY) }, 1.4f, main = true) }
                step.secondary?.let { BarButton(it, { wf.act(UserAction.SECONDARY) }) }
            }
        }
    }
}

@Composable
private fun StepCard(wf: Workflow, v: StepView) = SectionCard {
    Text(v.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    if (v.text.isNotEmpty()) Text(v.text, style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
    v.big?.let { Text(it, fontSize = 46.sp, lineHeight = 54.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp), maxLines = 1) }
    v.progress?.let {
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth())
    }
    if (v.checks.isNotEmpty()) Checks(wf, v.checks)
    if (v.readouts.isNotEmpty()) Readouts(v.readouts)
    v.inputHint?.let { hint ->
        var text by remember(hint, v.index) { mutableStateOf(v.inputValue) }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            text, { text = it; wf.input = it }, Modifier.fillMaxWidth(), label = { Text(hint) }, singleLine = true, textStyle = Mono,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp),
        )
    }
}

/** Short values two to a row; sentences one below the other. */
@Composable
private fun ColumnScope.Readouts(list: List<Readout>) {
    Spacer(Modifier.height(6.dp))
    if (list.any { it.value.length > 18 }) {
        list.forEach { r ->
            Column(Modifier.padding(vertical = 5.dp)) {
                Text(r.label, fontWeight = FontWeight.SemiBold, color = r.severity?.let(::sevColor) ?: Palette.ink)
                Text(r.value, style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
            }
        }
        return
    }
    list.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            row.forEach { r ->
                Column(Modifier.weight(1f)) {
                    Text(r.label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                    Text(r.value, style = Mono.copy(fontSize = 16.sp, lineHeight = 21.sp), fontWeight = FontWeight.SemiBold, color = r.severity?.let(::sevColor) ?: Palette.ink)
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Checks(wf: Workflow, list: List<Check>) {
    var ticked by remember(list) { mutableStateOf(wf.ticked) }
    list.forEachIndexed { i, c ->
        val toggle = { ticked = if (i in ticked) ticked - i else ticked + i; wf.ticked = ticked }
        Row(Modifier.fillMaxWidth().clickable(onClick = toggle).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(i in ticked, { toggle() })
            Column(Modifier.weight(1f)) {
                Text(c.title, fontWeight = FontWeight.SemiBold, color = if (i in ticked) Palette.warn else Palette.ink)
                Text(c.text, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            }
        }
    }
}

/** All steps, with what the finished ones measured. */
@Composable
private fun StepList(names: List<String>, results: Map<Int, String>, current: Int) = Column {
    names.forEachIndexed { i, name ->
        if (i > 0) HorizontalDivider(color = Palette.line)
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            val done = i in results
            // Not green: a finished step may well have measured something bad.
            val color = if (done || i == current) Palette.accent else Palette.line
            Box(Modifier.size(14.dp).clip(CircleShape).background(if (done) color else Palette.bg).border(2.dp, color, CircleShape))
            Spacer(Modifier.width(12.dp))
            Text(name, Modifier.weight(1f), color = if (done || i == current) Palette.ink else Palette.muted)
            Text(results[i] ?: if (i < current) "skipped" else "", style = Mono.copy(fontSize = 15.sp), color = if (done) Palette.ink else Palette.muted)
        }
    }
}

@Composable
private fun Results(findings: List<Finding>) {
    findings.firstOrNull()?.let { v ->
        SectionCard {
            Text(sevLabel(v.severity).uppercase(), color = sevColor(v.severity), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(v.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            if (v.detail.isNotEmpty()) Text(v.detail, style = MaterialTheme.typography.bodyMedium)
        }
    }
    findings.drop(1).forEach { FindingRow(it) }
}

@Composable
fun FindingRow(f: Finding) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Box(Modifier.padding(top = 2.dp).width(64.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))) { Pill(sevLabel(f.severity), sevColor(f.severity)) }
    Column(Modifier.weight(1f)) {
        Text(f.title, style = MaterialTheme.typography.bodyLarge)
        if (f.detail.isNotEmpty()) Text(f.detail, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
    }
}
