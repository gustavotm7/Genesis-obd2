package io.github.gustavotm7.obd.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import io.github.gustavotm7.obd.util.valueTyped
import io.github.gustavotm7.obd.wheels.Calibration
import io.github.gustavotm7.obd.wheels.WheelState
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay

/**
 * Tyre circumference calibration. Uses the front wheels (not driven, so no slip) averaged over
 * 2 s. Three ways: type the circumference, compare with a speed you read (GPS app or
 * speedometer), or compare with this phone's GPS while driving steadily.
 */
@Composable
fun CalibrationView(vm: MainViewModel, st: WheelState, onBack: () -> Unit) {
    var message by remember { mutableStateOf<String?>(null) }
    fun apply(c: Double?, how: String) {
        if (c == null) {
            message = "Not applied: drive steadily above ${shown(15.0, "km/h")}, and check the value (result must be 1.5–2.6 m)."
        } else {
            vm.setCircumference(c)
            message = "Applied %.3f m (%s).".format(Locale.US, c, how)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        BigOutlinedButton("Back", onBack)
        SectionCard {
            Label("Tyre circumference")
            Text("%.3f m".format(Locale.US, st.circumferenceM), style = MaterialTheme.typography.headlineMedium)
            Text(
                "Front wheels now (2 s): " + (st.frontKmh2s?.let { shown(it, "km/h", 1) } ?: "start the monitor"),
                color = Palette.muted,
            )
            message?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Palette.warn) }
        }

        ReferenceSpeedCard(st) { ref, held -> apply(Calibration.newCircumference(st.circumferenceM, held, ref), "reference speed") }
        GpsCard(vm, st) { gpsAvg, wheelAvg -> apply(Calibration.newCircumference(st.circumferenceM, wheelAvg, gpsAvg), "phone GPS") }

        SectionCard {
            Label("Enter directly")
            var mm by remember { mutableStateOf("") }
            NumberField(mm, { mm = it }, "Circumference in mm (e.g. 1990)")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("Apply", {
                    val v = mm.toDoubleOrNull()?.div(1000)
                    apply(v?.takeIf { it in 1.5..2.6 }, "entered")
                }, Modifier.weight(1f))
                BigOutlinedButton("Reset to %.2f m".format(Locale.US, vm.defaultCircumferenceM), {
                    vm.setCircumference(vm.defaultCircumferenceM)
                    message = "Reset to the default."
                }, Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ReferenceSpeedCard(st: WheelState, onApply: (ref: Double, held: Double) -> Unit) {
    var held by remember { mutableStateOf<Double?>(null) }
    var ref by remember { mutableStateOf("") }
    SectionCard {
        Label("Compare with a speed you read")
        Text(
            "Drive steadily. Tap Hold at the moment you read the GPS app or speedometer, then type what it showed. " +
                "GPS is better: speedometers usually read a few % high.",
            color = Palette.muted,
        )
        Spacer(Modifier.height(8.dp))
        BigOutlinedButton(
            held?.let { "Held ${shown(it, "km/h", 1)} · tap to hold again" } ?: "Hold wheel speed",
            { held = st.frontKmh2s },
            enabled = st.frontKmh2s != null,
        )
        Spacer(Modifier.height(8.dp))
        NumberField(ref, { ref = it }, "Reference speed (${unitShown("km/h")})")
        Spacer(Modifier.height(8.dp))
        BigButton("Apply", {
            val r = ref.toDoubleOrNull()?.let { valueTyped(it, "km/h") }
            val h = held
            if (r != null && h != null) onApply(r, h)
        }, enabled = held != null && ref.toDoubleOrNull() != null)
    }
}

@Composable
private fun GpsCard(vm: MainViewModel, st: WheelState, onApply: (gpsAvg: Double, wheelAvg: Double) -> Unit) {
    var on by remember { mutableStateOf(false) }
    val gpsKmh by vm.gps.kmh.collectAsStateWithLifecycle()
    val status by vm.gps.status.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) { vm.gps.start(); on = true }
    }
    DisposableEffect(Unit) { onDispose { vm.gps.stop() } }

    // Pairs of (gps, wheels) sampled every 0.5 s over the last 5 s.
    val samples = remember { mutableStateListOf<Pair<Double, Double>>() }
    val latestWheel by rememberUpdatedState(st.frontKmh2s)
    val latestGps by rememberUpdatedState(gpsKmh)
    LaunchedEffect(on) {
        samples.clear()
        while (on) {
            val g = latestGps
            val w = latestWheel
            if (g != null && w != null) {
                samples.add(g to w)
                while (samples.size > 10) samples.removeAt(0)
            }
            delay(500)
        }
    }
    val gAvg = samples.map { it.first }.average()
    val wAvg = samples.map { it.second }.average()
    val steady = samples.size >= 10 && gAvg >= 30 &&
        samples.all { abs(it.first / gAvg - 1) < 0.02 && abs(it.second / wAvg - 1) < 0.02 }

    SectionCard {
        Label("Compare with this phone's GPS")
        Text("Hold a steady speed above ${shown(30.0, "km/h")} on a straight, flat road for 5 s.", color = Palette.muted)
        Spacer(Modifier.height(8.dp))
        if (!on) {
            BigOutlinedButton("Use phone GPS", {
                launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            })
        } else {
            Text(
                "GPS ${numberShown(gpsKmh, "km/h", 1)}  ·  wheels ${shown(st.frontKmh2s, "km/h", 1)}",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(status + if (steady) " · steady" else " · waiting for 5 s of steady speed", color = Palette.muted)
            Spacer(Modifier.height(8.dp))
            BigButton(
                if (steady) "Apply (GPS ${numberShown(gAvg, "km/h", 1)} vs wheels ${numberShown(wAvg, "km/h", 1)})" else "Apply",
                { onApply(gAvg, wAvg) },
                enabled = steady,
            )
        }
    }
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() || it == '.' }) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}
