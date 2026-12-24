package io.github.gustavotm7.obd

import android.app.Application
import android.content.Context
import android.os.Build
import android.telephony.TelephonyManager
import io.github.gustavotm7.obd.bt.BluetoothScanner
import io.github.gustavotm7.obd.can.CanExplorer
import io.github.gustavotm7.obd.control.AppControllers
import io.github.gustavotm7.obd.diag.ClearedCodes
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.diag.ModuleStore
import io.github.gustavotm7.obd.diag.ScanPlan
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.obd.CustomPids
import io.github.gustavotm7.obd.obd.LinkTuning
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.support.Support
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.vehicles.SignalMapping
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.wheels.WheelMonitor
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** App-wide singletons. Created once per process, so the adapter link survives screen changes. */
class AppGraph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = app.getSharedPreferences("obd", Context.MODE_PRIVATE)

    init {
        // A new install shows the units of the phone's country. One from before there was a choice stays metric.
        val saved = Units.entries.firstOrNull { it.name == prefs.getString("units", null) }
        saveUnits(saved ?: if (prefs.all.isEmpty()) Units.of(country(app)) else Units.METRIC)
    }

    fun saveUnits(u: Units) {
        Units.current = u
        prefs.edit().putString("units", u.name).apply()
    }

    /** Where the phone is at home. Its SIM card knows better than its language, which is often "English (US)" elsewhere. */
    private fun country(app: Application): String {
        // Throws on a tablet without a phone in it.
        val sim = runCatching { app.getSystemService(TelephonyManager::class.java).run { simCountryIso.ifEmpty { networkCountryIso } } }.getOrNull()
        return if (sim.isNullOrEmpty()) Locale.getDefault().country else sim
    }

    /** Chosen on the Connect tab; changing it starts a new session (and session CSV). */
    val profile = Vehicles.byId(
        // Installs from before "Any car" existed were set up for the Genesis: keep them on it.
        prefs.getString("vehicle", null) ?: if (prefs.contains("last_addr")) Vehicles.GenesisBK2.id else null,
    )
    val logDir = File(app.filesDir, "logs")

    /** The session CSV is created here, at app start, and used for the whole session. */
    val logger = SessionLogger(logDir, profile.id)
    val session = ElmSession(scope, logger)
    val scanner = BluetoothScanner(app)

    /** Tyre circumference in metres, calibrated per vehicle. */
    var circumferenceM: Double
        get() = prefs.getFloat("circ_${profile.id}", (profile.wheels?.defaultCircumferenceM ?: 2.0).toFloat()).toDouble()
        set(v) {
            prefs.edit().putFloat("circ_${profile.id}", v.toFloat()).apply()
            wheels.setCircumference(v)
        }

    val wheels = WheelMonitor(scope, session, logger, profile, circumferenceM)
    val obd = ObdService(
        session, logger, profile,
        initialTuning = LinkTuning.decode(prefs.getString("tuning_${profile.id}", null)),
        saveTuning = { prefs.edit().putString("tuning_${profile.id}", it.encode()).apply() },
    )
    val explorer = CanExplorer(session, logger, profile) { obd.restoreCommands() }
    /** Modules found per car (by VIN) and which ones to read in routine scans. */
    val moduleStore = ModuleStore(
        get = { prefs.getString(it, null) },
        put = { k, v -> prefs.edit().apply { if (v == null) remove(k) else putString(k, v) }.apply() },
    )
    val modules = ModuleScanner(
        session, logger, profile,
        restore = { obd.restoreCommands() },
        bus = { obd.isCan to obd.is29 },
        protocol = { obd.protocolNumber ?: profile.initCommands.firstOrNull { it.startsWith("ATSP") }?.removePrefix("ATSP") },
        vinSource = { obd.cachedVin() },
        store = moduleStore,
    )

    /** Signals mapped with the CAN explorer, saved per vehicle profile. */
    var mappings: List<SignalMapping>
        get() = SignalMapping.decodeAll(prefs.getString("mappings_${profile.id}", "") ?: "")
        set(v) { prefs.edit().putString("mappings_${profile.id}", SignalMapping.encodeAll(v)).apply() }

    /** Code descriptions the user imported, per make (e.g. "codes_HYUNDAI_KIA"). */
    fun codeList(brand: Brand): Map<String, String> =
        DtcDescriptions.parseList(prefs.getString("codes_${brand.name}", "") ?: "").first

    fun saveCodeList(brand: Brand, list: Map<String, String>) {
        prefs.edit().putString("codes_${brand.name}", DtcDescriptions.encodeList(list)).apply()
    }

    private fun clearedKey(vin: String?) = "cleared_" + (vin ?: profile.id)

    /** What was stored when codes were last cleared on this car. */
    fun clearedCodes(vin: String?): ClearedCodes? = ClearedCodes.decode(prefs.getString(clearedKey(vin), null))

    fun saveClearedCodes(vin: String?, c: ClearedCodes?) {
        prefs.edit().apply { if (c == null) remove(clearedKey(vin)) else putString(clearedKey(vin), c.encode()) }.apply()
    }

    /** User-defined PIDs, saved per vehicle profile. */
    var customPids: List<CustomPid>
        get() = CustomPids.all
        set(v) {
            prefs.edit().putString("custom_${profile.id}", CustomPid.encodeAll(v)).apply()
            CustomPids.all = v
        }

    init {
        // A car-specific profile knows its maker before the VIN is read.
        val brand = ScanPlan.brandFor(Brand.OTHER, profile)
        DtcDescriptions.useFor(brand, codeList(brand))
        CustomPids.all =
            CustomPid.decodeAll(prefs.getString("custom_${profile.id}", "") ?: "")
        logger.log(
            Source.SYS,
            name = "app_start",
            rawHex = "v${BuildConfig.VERSION_NAME} Android ${Build.VERSION.RELEASE} ${Build.MANUFACTURER} ${Build.MODEL}",
            value = profile.id,
        )
        logger.log(Source.SYS, name = "units", value = Units.current.name)
    }

    /** The actions and state behind the screens. Last: it uses everything above. */
    val controllers = AppControllers(this, app)
}

/** Open so that a test can start it with another vehicle. */
open class ObdApp : Application() {
    lateinit var graph: AppGraph
        private set
    lateinit var support: Support
        private set

    override fun onCreate() {
        super.onCreate()
        support = Support(this).apply { install() } // first, so a crash while starting is kept too
        graph = AppGraph(this)
    }
}

val Context.graph: AppGraph get() = (applicationContext as ObdApp).graph
