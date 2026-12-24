package io.github.gustavotm7.obd.control

import android.content.Context
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.elm.AdapterCheck
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.fileStamp
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.support.CarRecord
import io.github.gustavotm7.obd.support.Scrub
import io.github.gustavotm7.obd.util.text
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Checks the adapter, and writes what this car answered as a file that can be shared. */
class RecordController(private val g: AppGraph, private val context: Context, private val diag: DiagnosticsController) {
    data class State(val adapter: List<AdapterCheck.Result> = emptyList(), val busy: String? = null, val message: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun newConnection() = _state.update { State(busy = it.busy) }

    fun checkAdapter() {
        if (_state.value.busy != null) return
        g.scope.launch { step("Checking the adapter…") { check() } }
    }

    private suspend fun check(): List<AdapterCheck.Result> {
        g.obd.cachedVin() // on "any car" this finds the protocol first
        return AdapterCheck.run(g.session, g.obd.isCan, g.obd.restoreCommands()).also { r -> _state.update { it.copy(adapter = r) } }
    }

    private suspend fun <T> step(label: String, block: suspend () -> T): T? {
        _state.update { it.copy(busy = label, message = null) }
        try {
            return block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(message = e.text) }
            return null
        } finally {
            _state.update { it.copy(busy = null) }
        }
    }

    /** The record of the connected car: reads what was not read yet, then writes it. Null (with a message) if that fails. */
    suspend fun write(): File? {
        val info = (g.session.state.value as? SessionState.Ready)?.info
        if (info == null) {
            _state.update { it.copy(message = NOT_CONNECTED) }
            return null
        }
        return step("Reading what is missing…") {
            diag.readRest()
            val scan = diag.scan.value
            scan.message?.let { throw IOException(it) }
            val checks = _state.value.adapter.ifEmpty { check() }
            val vin = diag.engine.value.vin ?: scan.vin
            val number = g.obd.protocolNumber ?: info.protocolNumber.trim().removePrefix("A")
            val name = listOfNotNull(vin?.let { diag.codeListBrand().label }, vin?.let { ObdService.modelYear(it)?.toString() }).joinToString(" ").ifEmpty { "Unknown car" }
            val facts = linkedMapOf(
                "car" to name + if (info.simulated) " (demo, not a real car)" else "",
                "profile" to g.profile.id,
                "protocol" to "$number ${ObdService.PROTOCOLS[number].orEmpty()}".trim(),
                "adapter" to "${info.version} · ${info.description}" + (info.stn?.let { " · $it" } ?: ""),
                "app" to BuildConfig.VERSION_NAME,
                "scan" to (scan.summary?.mode ?: "stopped"),
            )
            checks.forEachIndexed { i, r -> facts["adapter check ${i + 1}"] = r.toString() }
            val modules = scan.modules.map { m ->
                "${m.req} ${m.resp} ${m.protocol ?: "-"} ${m.name} · part ${m.partNumber ?: "not given"} · " + when {
                    m.codes?.ok != true -> "codes NOT read"
                    else -> "${m.codes.codes.size} code(s)"
                }
            }
            withContext(Dispatchers.IO) {
                g.logger.flush()
                val record = CarRecord.fromLog(g.logger.file.readLines(), facts, modules, vin)
                val dir = File(context.cacheDir, "reports").apply { mkdirs() }
                File(dir, "OBDBench_car_${name.filter { it.isLetterOrDigit() }}_${fileStamp(System.currentTimeMillis())}.txt").apply { writeText(Scrub.text(record.encode())) }
            }
        }
    }
}
