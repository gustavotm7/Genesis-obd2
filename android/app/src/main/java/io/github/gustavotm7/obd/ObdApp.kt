package io.github.gustavotm7.obd

import android.app.Application
import android.content.Context
import android.os.Build
import io.github.gustavotm7.obd.bt.BluetoothScanner
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** App-wide singletons. Created once per process, so the adapter link survives screen changes. */
class AppGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val profile = Vehicles.default
    val logDir = File(context.filesDir, "logs")

    /** The session CSV is created here, at app start, and used for the whole session. */
    val logger = SessionLogger(logDir, profile.id)
    val session = ElmSession(scope, logger)
    val scanner = BluetoothScanner(context)
    val prefs = context.getSharedPreferences("obd", Context.MODE_PRIVATE)

    init {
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
