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
    val profile = Vehicles.byId(prefs.getString("vehicle", null))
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
    val explorer = io.github.gustavotm7.obd.can.CanExplorer(session, logger, profile)
    val modules = io.github.gustavotm7.obd.diag.ModuleScanner(session, logger, profile)

    /** Signals mapped with the CAN explorer, saved per vehicle profile. */
    var mappings: List<io.github.gustavotm7.obd.vehicles.SignalMapping>
        get() = io.github.gustavotm7.obd.vehicles.SignalMapping.decodeAll(prefs.getString("mappings_${profile.id}", "") ?: "")
        set(v) { prefs.edit().putString("mappings_${profile.id}", io.github.gustavotm7.obd.vehicles.SignalMapping.encodeAll(v)).apply() }

    /** User-defined PIDs, saved per vehicle profile. */
    var customPids: List<io.github.gustavotm7.obd.obd.CustomPid>
        get() = io.github.gustavotm7.obd.obd.CustomPids.all
        set(v) {
            prefs.edit().putString("custom_${profile.id}", io.github.gustavotm7.obd.obd.CustomPid.encodeAll(v)).apply()
            io.github.gustavotm7.obd.obd.CustomPids.all = v
        }

    init {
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
