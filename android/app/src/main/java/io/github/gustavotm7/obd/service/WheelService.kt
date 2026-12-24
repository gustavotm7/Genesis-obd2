package io.github.gustavotm7.obd.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.gustavotm7.obd.MainActivity
import io.github.gustavotm7.obd.R
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.wheels.WHEELS
import io.github.gustavotm7.obd.wheels.WheelEvent
import io.github.gustavotm7.obd.wheels.WheelState
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the wheel monitor alive with the screen off: a foreground service with a live
 * notification and a partial wake lock. The monitor itself lives in the app graph; this service
 * only keeps the process running and stops itself when monitoring ends.
 */
class WheelService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastUpdate = 0L
    private var watch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val wheels = graph.wheels
        if (intent?.action == ACTION_STOP) {
            wheels.stop()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, build(wheels.state.value),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (e: Exception) {
            // E.g. the demo adapter without Bluetooth permission: monitoring still runs while the
            // app is open, just not with the screen off.
            graph.logger.log(Source.SYS, name = "foreground_service_failed", rawHex = e.message ?: e.javaClass.simpleName)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OBDBench:wheels")
                .apply { setReferenceCounted(false); acquire(4 * 60 * 60 * 1000L) }
        }
        wheels.onFault = { e -> postFault(e) }
        watch?.cancel()
        watch = scope.launch {
            wheels.state.collectLatest { st ->
                if (!st.running) {
                    // About to start, or at its very end. A start shows as a new state, which cancels this.
                    wheels.join()
                    ServiceCompat.stopForeground(this@WheelService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collectLatest
                }
                val now = System.currentTimeMillis()
                if (now - lastUpdate >= 1000) {
                    lastUpdate = now
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(st))
                }
            }
        }
        return START_NOT_STICKY
    }

    /** A heads-up notification for each fault onset, so it is seen with the screen off. */
    private fun postFault(e: WheelEvent) {
        ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, FAULT_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_wheel)
            .setContentTitle("${WHEELS[e.wheel]} wheel sensor fault")
            .setContentText(e.message + ". Read and clear the ABS codes to resume it.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(e.message + ". Read and clear the ABS codes to resume it."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(FAULT_ID_BASE + (e.tMs % 1000).toInt(), n) }
    }

    override fun onDestroy() {
        graph.wheels.onFault = null
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun build(st: WheelState): Notification {
        ensureChannel(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, WheelService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val sp = st.speeds
        val text = if (sp == null) st.status else
            WHEELS.indices.joinToString("  ") { "${WHEELS[it]} ${numberShown(sp[it], "km/h")}" } +
                "  ·  %.0f fps".format(Locale.US, st.framesPerS)
        val faults = st.onsets.sum()
        val latched = WHEELS.filterIndexed { i, _ -> st.latched[i] }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_wheel)
            .setContentTitle(
                when {
                    latched.isNotEmpty() -> "Wheel monitor · ${latched.joinToString("/")} latched by ABS"
                    faults > 0 -> "Wheel monitor · $faults fault(s)"
                    else -> "Wheel monitor"
                },
            )
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL = "wheels"
        private const val NOTIFICATION_ID = 41
        private const val FAULT_CHANNEL = "wheel_faults"
        private const val FAULT_ID_BASE = 1000
        private const val ACTION_STOP = "io.github.gustavotm7.obd.STOP_WHEELS"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, WheelService::class.java))
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Wheel monitor", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Shown while the wheel speed monitor runs"
                    },
                )
            }
            if (nm.getNotificationChannel(FAULT_CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(FAULT_CHANNEL, "Wheel faults", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "A wheel speed sensor fault was detected"
                    },
                )
            }
        }
    }
}
