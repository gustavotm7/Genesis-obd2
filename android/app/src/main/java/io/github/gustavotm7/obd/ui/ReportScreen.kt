package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.report.Inspection
import io.github.gustavotm7.obd.report.InspectionReport
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.util.unitShown
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import kotlinx.coroutines.launch

private const val HELP = "One report for the owner, a customer, or before buying a car. It uses the codes that were just read, reads what else belongs in it, " +
    "and says what it means: codes cleared not long ago, monitors that are not complete, self-tests close to their limits, ECUs from another car.\n\n" +
    "Type the VIN from the windshield or door pillar to compare it with the ECUs, and the odometer to check it against the distances the engine ECU counted. Both are optional."

/** The report: what matters first, everything else one tap away, and a PDF to send. */
@Composable
fun ReportScreen(vm: MainViewModel, onBack: () -> Unit) {
    val st by vm.reports.state.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val plate by vm.diag.plateVin.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val data = remember(st, engine, scan, plate) { vm.reports.data(engine, scan, st) }
    val findings = remember(data, Units.current) { Inspection.evaluate(data) - Inspection.codes(data) }
    var more by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.reports.read() }

    Column(Modifier.fillMaxSize()) {
        BackRow("‹ Car", "Report", HELP, onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionCard {
                val codes = Inspection.codes(data)
                val certain = st.busy == null || codes.severity == Severity.BAD
                Text(if (certain) codes.title else "No codes so far", color = if (certain) sevColor(codes.severity) else Palette.ink, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                val read = data.ecus.count { it.state == Ecu.State.READ }
                Text(st.busy ?: codes.detail.ifEmpty { "${plural(read, "ECU")} read" }, color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
                if (st.busy != null) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            st.message?.let { Text(it, color = Palette.warn) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    st.vin.ifEmpty { plate.orEmpty() }, vm.reports::setVin, Modifier.weight(1.7f), label = { Text("VIN on car", maxLines = 1) }, singleLine = true,
                    textStyle = Mono.copy(fontSize = 12.sp), shape = RoundedCornerShape(12.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                    trailingIcon = { IconButton(onClick = { camera = true }) { Icon(Symbols.camera, "Scan the VIN", Modifier.size(22.dp), tint = Palette.accent) } },
                )
                OutlinedTextField(
                    st.dash, vm.reports::setOdometer, Modifier.weight(1f), label = { Text("Dash ${unitShown("km")}", maxLines = 1) }, singleLine = true, textStyle = Mono,
                    shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            // While reading, only what is certain already: something not read yet must not look fine or missing.
            val shown = if (st.busy != null) findings.filter { it.severity == Severity.BAD } else findings
            shown.filter { it.severity == Severity.BAD || it.severity == Severity.WARN }.forEach { FindingRow(it) }
            Fine(shown.filter { it.severity == Severity.OK })
            val notes = shown.filter { it.severity == Severity.INFO }
            if (notes.isNotEmpty()) Text(
                if (more) "Notes ⌃" else "${plural(notes.size, "note")} ⌄", color = Palette.accent, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.fillMaxWidth().clickable { more = !more }.heightIn(min = 44.dp).padding(vertical = 12.dp),
            )
            if (more) notes.forEach { FindingRow(it) }
            Spacer(Modifier.height(8.dp))
        }
        ActionBar {
            BarButton("Share PDF", { scope.launch { vm.reports.writePdf()?.let { sharePdf(context, it) } } }, 1.6f, main = true, enabled = st.busy == null)
            BarButton("Text", { shareText(context, "Vehicle report", InspectionReport.text(vm.reports.report())) }, enabled = st.busy == null)
        }
    }
    if (camera) VinScannerDialog(onDismiss = { camera = false }, onResult = { vm.reports.setVin(it); camera = false })
}

/** What is in order: one line each, without explanations. */
@Composable
private fun Fine(list: List<Finding>) = Column {
    list.forEach { f ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("✓", color = Palette.ok, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp))
            Text(f.title, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
