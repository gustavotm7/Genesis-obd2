package io.github.gustavotm7.obd

import android.app.Application
import android.content.Context
import android.os.Build
import io.github.gustavotm7.obd.bt.BluetoothScanner
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.WheelMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** App-wide singletons. Created once per process, so the adapter link survives screen changes. */
class AppGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = context.getSharedPreferences("obd", Context.MODE_PRIVATE)

    /** Chosen on the Connect tab; changing it starts a new session (and session CSV). */
    val profile = Vehicles.byId(
        // Installs from before "Any car" existed were set up for the Genesis: keep them on it.
        prefs.getString("vehicle", null) ?: if (prefs.contains("last_addr")) Vehicles.GenesisBK2.id else null,
    )
    val logDir = File(context.filesDir, "logs")

    /** The session CSV is created here, at app start, and used for the whole session. */
    val logger = SessionLogger(logDir, profile.id)
    val session = ElmSession(scope, logger)
    val scanner = BluetoothScanner(context)

    /** Auto-connect is tried once per process, not on every screen rotation. */
    @Volatile var autoConnectTried = false

    /** Tyre circumference in metres, calibrated per vehicle. */
    var circumferenceM: Double
        get() = prefs.getFloat("circ_${profile.id}", (profile.wheels?.defaultCircumferenceM ?: 2.0).toFloat()).toDouble()
        set(v) {
            prefs.edit().putFloat("circ_${profile.id}", v.toFloat()).apply()
            wheels.setCircumference(v)
        }

    val wheels = WheelMonitor(scope, session, logger, profile, circumferenceM)
    val abs = io.github.gustavotm7.obd.diag.AbsDiagnostics(session, logger, profile)
    val obd = io.github.gustavotm7.obd.obd.ObdService(
        session, logger, profile,
        initialTuning = io.github.gustavotm7.obd.obd.LinkTuning.decode(prefs.getString("tuning_${profile.id}", null)),
        saveTuning = { prefs.edit().putString("tuning_${profile.id}", it.encode()).apply() },
    )
    val explorer = io.github.gustavotm7.obd.can.CanExplorer(session, logger, profile) { obd.restoreCommands() }
    /** Modules found per car (by VIN) and which ones to read in routine scans. */
    val moduleStore = io.github.gustavotm7.obd.diag.ModuleStore(
        get = { prefs.getString(it, null) },
        put = { k, v -> prefs.edit().apply { if (v == null) remove(k) else putString(k, v) }.apply() },
    )
    val modules = io.github.gustavotm7.obd.diag.ModuleScanner(
        session, logger, profile,
        restore = { obd.restoreCommands() },
        bus = { obd.isCan to obd.is29 },
        protocol = { obd.protocolNumber ?: profile.initCommands.firstOrNull { it.startsWith("ATSP") }?.removePrefix("ATSP") },
        vinSource = { obd.cachedVin() },
        store = moduleStore,
    )

    /** Signals mapped with the CAN explorer, saved per vehicle profile. */
    var mappings: List<io.github.gustavotm7.obd.vehicles.SignalMapping>
        get() = io.github.gustavotm7.obd.vehicles.SignalMapping.decodeAll(prefs.getString("mappings_${profile.id}", "") ?: "")
        set(v) { prefs.edit().putString("mappings_${profile.id}", io.github.gustavotm7.obd.vehicles.SignalMapping.encodeAll(v)).apply() }

    /** Code descriptions the user imported, per make (e.g. "codes_HYUNDAI_KIA"). */
    fun codeList(brand: io.github.gustavotm7.obd.vin.Brand): Map<String, String> =
        io.github.gustavotm7.obd.diag.DtcDescriptions.parseList(prefs.getString("codes_${brand.name}", "") ?: "").first

    fun saveCodeList(brand: io.github.gustavotm7.obd.vin.Brand, list: Map<String, String>) {
        prefs.edit().putString("codes_${brand.name}", io.github.gustavotm7.obd.diag.DtcDescriptions.encodeList(list)).apply()
    }

    /** User-defined PIDs, saved per vehicle profile. */
    var customPids: List<io.github.gustavotm7.obd.obd.CustomPid>
        get() = io.github.gustavotm7.obd.obd.CustomPids.all
        set(v) {
            prefs.edit().putString("custom_${profile.id}", io.github.gustavotm7.obd.obd.CustomPid.encodeAll(v)).apply()
            io.github.gustavotm7.obd.obd.CustomPids.all = v
        }

    init {
        // A car-specific profile knows its maker before the VIN is read.
        val brand = io.github.gustavotm7.obd.diag.ScanPlan.brandFor(io.github.gustavotm7.obd.vin.Brand.OTHER, profile)
        io.github.gustavotm7.obd.diag.DtcDescriptions.useFor(brand, codeList(brand))
        io.github.gustavotm7.obd.obd.CustomPids.all =
            io.github.gustavotm7.obd.obd.CustomPid.decodeAll(prefs.getString("custom_${profile.id}", "") ?: "")
        logger.log(
            Source.SYS,
            name = "app_start",
            rawHex = "v${BuildConfig.VERSION_NAME} Android ${Build.VERSION.RELEASE} ${Build.MANUFACTURER} ${Build.MODEL}",
            value = profile.id,
        )
    }
}

class ObdApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

val Context.graph: AppGraph get() = (applicationContext as ObdApp).graph
