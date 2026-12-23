package io.github.gustavotm7.obd.bt

import android.annotation.SuppressLint
import android.bluetooth.le.ScanResult
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.transport.BleTransport
import java.util.regex.Pattern
import kotlinx.coroutines.launch

/**
 * Pairs the adapter through Android's companion device picker. The picker needs no location
 * permission, and once the adapter is associated the system can tell the app when it comes in
 * range (Android 12+), so the app can connect as you get in the car.
 */
object CompanionPairing {
    private val NAMES = Pattern.compile("(?i).*(veepeak|obd|elm|vlink|v-link|vgate|obdlink|ble).*")

    fun available(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    private fun cdm(ctx: Context) = ctx.getSystemService(CompanionDeviceManager::class.java)

    /** Opens the system picker; [onChooser] gets the IntentSender to launch for the result. */
    fun start(ctx: Context, onChooser: (IntentSender) -> Unit, onError: (String) -> Unit) {
        val m = cdm(ctx) ?: return onError("Companion pairing is not available on this phone")
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothLeDeviceFilter.Builder().setNamePattern(NAMES).build())
            .setSingleDevice(false)
            .build()
        val cb = object : CompanionDeviceManager.Callback() {
            @Deprecated("Android 12 and older")
            override fun onDeviceFound(chooserLauncher: IntentSender) = onChooser(chooserLauncher)
            override fun onAssociationPending(intentSender: IntentSender) = onChooser(intentSender)
            override fun onFailure(error: CharSequence?) = onError(error?.toString() ?: "Pairing failed")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            m.associate(request, ctx.mainExecutor, cb)
        } else {
            @Suppress("DEPRECATION")
            m.associate(request, cb, Handler(Looper.getMainLooper()))
        }
    }

    /** The chosen adapter's address and name from the picker's result. */
    fun result(data: Intent?): Pair<String, String>? {
        data ?: return null
        if (Build.VERSION.SDK_INT >= 33) {
            val info = data.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
            val mac = info?.deviceMacAddress?.toString()?.uppercase() ?: return null
            return mac to (info.displayName?.toString() ?: mac)
        }
        @Suppress("DEPRECATION")
        val scan = data.getParcelableExtra<ScanResult>(CompanionDeviceManager.EXTRA_DEVICE) ?: return null
        @SuppressLint("MissingPermission")
        val name = runCatching { scan.device.name }.getOrNull()
        return scan.device.address to (name ?: scan.scanRecord?.deviceName ?: scan.device.address)
    }

    /** Asks the system to report when [address] comes in range (Android 12+). */
    fun observe(ctx: Context, address: String): Boolean {
        if (Build.VERSION.SDK_INT < 31) return false
        val m = cdm(ctx) ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 36) {
                val id = m.myAssociations.firstOrNull { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }?.id
                    ?: return false
                m.startObservingDevicePresence(ObservingDevicePresenceRequest.Builder().setAssociationId(id).build())
            } else {
                @Suppress("DEPRECATION")
                m.startObservingDevicePresence(address)
            }
            true
        }.getOrDefault(false)
    }

    /** Addresses of adapters associated with this app. */
    fun associated(ctx: Context): List<String> {
        val m = cdm(ctx) ?: return emptyList()
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                m.myAssociations.mapNotNull { it.deviceMacAddress?.toString()?.uppercase() }
            } else {
                @Suppress("DEPRECATION")
                m.associations.map { it.uppercase() }
            }
        }.getOrDefault(emptyList())
    }

    fun addressFor(ctx: Context, associationId: Int): String? =
        if (Build.VERSION.SDK_INT >= 33) {
            cdm(ctx)?.myAssociations?.firstOrNull { it.id == associationId }?.deviceMacAddress?.toString()?.uppercase()
        } else {
            null
        }
}

/**
 * Bound by the system when the associated adapter comes in range. If "connect when in range" is
 * on and nothing is connected, connects to it over BLE. Nothing else happens in the background.
 */
@androidx.annotation.RequiresApi(31)
class AdapterPresenceService : CompanionDeviceService() {
    private var lastAppearMs = 0L

    @Deprecated("Android 12")
    override fun onDeviceAppeared(address: String) = appeared(address)

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= 33) appeared(associationInfo.deviceMacAddress?.toString())
    }

    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (Build.VERSION.SDK_INT >= 36 && event.event == DevicePresenceEvent.EVENT_BLE_APPEARED) {
            appeared(CompanionPairing.addressFor(this, event.associationId))
        }
    }

    @SuppressLint("MissingPermission")
    private fun appeared(address: String?) {
        address ?: return
        val now = System.currentTimeMillis()
        if (now - lastAppearMs < 10_000) return // the same event can arrive through two callbacks
        lastAppearMs = now
        val g = applicationContext.graph
        g.logger.log(Source.SYS, name = "adapter_in_range", rawHex = address)
        if (!g.prefs.getBoolean("connect_in_range", true)) return
        if (!BtPermissions.granted(this)) return
        if (g.session.state.value is SessionState.Ready || g.session.state.value is SessionState.Connecting ||
            g.session.state.value is SessionState.Initialising
        ) return
        val dev = g.scanner.remoteDevice(address.uppercase()) ?: return
        g.scope.launch { g.session.connect(BleTransport(applicationContext, dev), g.profile) }
    }
}
