package io.github.gustavotm7.obd.control

import android.content.Context
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.elm.AdapterInfo
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.fileStamp
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.report.InspectionData
import io.github.gustavotm7.obd.report.PdfReport
import io.github.gustavotm7.obd.report.ReportInput
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.util.retyped
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.util.valueTyped
import io.github.gustavotm7.obd.vin.Vin
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The report on the connected car: for the owner, a customer, or before buying. It uses the codes
 * that were just read, reads what else belongs in it, and writes it as a PDF or text.
 */
class ReportController(
    private val g: AppGraph,
    private val context: Context,
    private val diag: DiagnosticsController,
    private val vinLookup: VinLookupController,
) {
    /** Read only for the report. */
    data class Extra(
        val distanceSinceClearKm: Int?, val warmupsSinceClear: Int?, val minutesSinceClear: Int?, val distanceWithMilKm: Int?,
        val batteryV: Double?, val monitors: MonitorTests.Report?, val readAt: Long,
    )

    data class State(
        /** Typed by the user; both optional. */
        val vin: String = "",
        /** In the units shown. */
        val dash: String = "",
        val extra: Extra? = null,
        val busy: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    private val adapter: AdapterInfo? get() = (g.session.state.value as? SessionState.Ready)?.info

    fun newConnection() {
        job?.cancel()
        _state.value = State()
    }

    fun setVin(text: String) {
        val v = text.uppercase()
        _state.update { it.copy(vin = v) }
        if (Vin.isValidFormat(v)) diag.setPlateVin(v)
    }

    fun setOdometer(text: String) = _state.update { it.copy(dash = text.filter(Char::isDigit).take(7)) }

    /** What was typed keeps its meaning. */
    fun unitsChanged(from: Units, to: Units) = _state.update { it.copy(dash = retyped(it.dash, "km", from, to).substringBefore('.')) }

    /** Read lately, and no codes were cleared since: distances and monitor tests start again with a clear. */
    private fun fresh(e: Extra?) = e != null &&
        e.readAt > maxOf(System.currentTimeMillis() - DiagnosticsController.FRESH_MS, diag.scan.value.cleared?.timeMs ?: 0)

    /** Reads what is missing. What was read a few minutes ago is used as it is. */
    @Synchronized
    fun read() {
        if (_state.value.busy != null || adapter == null) return
        _state.update { it.copy(busy = "Reading codes", message = null) }
        job = g.scope.launch {
            try {
                diag.readRest()
                val left = diag.scan.value.message
                if (!fresh(_state.value.extra)) {
                    val now = System.currentTimeMillis()
                    _state.update { it.copy(busy = "Reading monitor tests") }
                    val v = g.obd.readFacts(listOf(0x21, 0x30, 0x31, 0x4D, 0x4E)).mapValues { it.value.value.toInt() }
                    val volts = g.obd.voltage()
                    // Modes 05, 06 and 09 are optional on many cars.
                    val monitors = try {
                        g.obd.monitorReport { p -> _state.update { it.copy(busy = p) } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    _state.update { it.copy(extra = Extra(v[0x31], v[0x30], v[0x4E], v[0x21], volts, monitors, now)) }
                }
                _state.update { it.copy(message = left) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = "Not finished: ${e.text}") }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    /** Everything known now, as the report judges it. */
    fun data(e: DiagnosticsController.Engine = diag.engine.value, s: DiagnosticsController.Scan = diag.scan.value, st: State = _state.value): InspectionData {
        val ecus = diag.ecus(e, s)
        return InspectionData(
            vinEcu = e.vin, vinOnCar = st.vin.ifBlank { diag.plateVin.value.orEmpty() }.ifBlank { null }, dashKm = st.dash.toDoubleOrNull()?.let { valueTyped(it, "km").roundToInt() },
            ecus = ecus, onlyEngine = s.summary?.takeIf { it.mode == "none" }?.notes?.firstOrNull(), readiness = e.readiness, info = e.info,
            distanceSinceClearKm = st.extra?.distanceSinceClearKm, warmupsSinceClear = st.extra?.warmupsSinceClear, minutesSinceClear = st.extra?.minutesSinceClear,
            distanceWithMilKm = st.extra?.distanceWithMilKm, batteryV = st.extra?.batteryV, monitors = st.extra?.monitors, monitorsUnread = st.extra != null && st.extra.monitors == null,
            cleared = s.cleared?.compare(ecus),
        )
    }

    fun report(): ReportInput {
        val d = data()
        return ReportInput(
            createdMs = System.currentTimeMillis(), profileName = g.profile.displayName, data = d, appVersion = BuildConfig.VERSION_NAME,
            protocol = diag.detectedProtocol() ?: adapter?.protocol, adapter = adapter?.let { "${it.version} · ${it.transport}" },
            recalls = vinLookup.recallsFor(d.vinEcu), simulated = adapter?.simulated == true,
        )
    }

    /** Writes the report as a PDF in the app's cache (shared through the file provider). Null if that failed, which [state] says. */
    suspend fun writePdf(): File? = withContext(Dispatchers.IO) {
        val r = report()
        val car = (r.data.vinEcu ?: g.profile.id).filter { it.isLetterOrDigit() }
        try {
            PdfReport.write(context, r, File(File(context.cacheDir, "reports"), "OBDBench_${car}_${fileStamp(r.createdMs)}.pdf"))
        } catch (e: IOException) {
            _state.update { it.copy(message = "The PDF could not be written: ${e.text}") }
            null
        }
    }
}
