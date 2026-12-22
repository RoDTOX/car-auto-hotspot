package com.carautohotspot.app.bluetooth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.carautohotspot.app.R
import com.carautohotspot.app.data.AppPrefs
import com.carautohotspot.app.hotspot.HotspotOrchestrator
import com.carautohotspot.app.hotspot.HotspotStateChecker
import com.carautohotspot.app.ui.MainActivity

/**
 * Foreground Service keeping Bluetooth monitoring alive on ColorOS / Android 16.
 * Listens for target Car Bluetooth connect/disconnect events with configurable disconnect debounce.
 */
class BluetoothMonitorService : Service() {

    private lateinit var prefs: AppPrefs
    private val handler = Handler(Looper.getMainLooper())
    private var pendingDisconnectBlipRunnable: Runnable? = null
    private var pendingDisconnectRunnable: Runnable? = null
    private var lastEventAction: String? = null
    private var lastEventTimeMs: Long = 0L

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handleBluetoothIntent(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        createNotificationChannel()
        startForegroundCompat(buildNotification("Monitoring: ${prefs.targetDeviceName ?: "No car selected"}"))

        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(this, btReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        isRunning = true
        prefs.appendLog("[BT Service] Monitoring started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!prefs.isEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_BT_EVENT_FORWARD -> {
                val eventAction = intent.getStringExtra(EXTRA_EVENT_ACTION)
                val deviceAddress = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                val deviceName = intent.getStringExtra(EXTRA_DEVICE_NAME)
                if (eventAction != null && deviceAddress != null) {
                    processDeviceEvent(eventAction, deviceAddress, deviceName)
                }
            }
            ACTION_REFRESH_NOTIFICATION -> {
                updateNotification("Monitoring: ${prefs.targetDeviceName ?: "No car selected"}")
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        pendingDisconnectBlipRunnable?.let { handler.removeCallbacks(it) }
        pendingDisconnectBlipRunnable = null
        pendingDisconnectRunnable?.let { handler.removeCallbacks(it) }
        pendingDisconnectRunnable = null
        try {
            unregisterReceiver(btReceiver)
        } catch (_: Throwable) {
        }
        prefs.appendLog("[BT Service] Monitoring stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleBluetoothIntent(intent: Intent) {
        val action = intent.action ?: return
        val device = getParcelableDevice(intent) ?: return
        val address = device.address ?: return
        val name = try {
            device.name
        } catch (_: SecurityException) {
            null
        }
        processDeviceEvent(action, address, name)
    }

    private fun processDeviceEvent(action: String, deviceAddress: String, deviceName: String?) {
        if (!prefs.isEnabled) return
        val targetAddr = prefs.targetDeviceAddress ?: return
        if (!deviceAddress.equals(targetAddr, ignoreCase = true)) return

        val now = System.currentTimeMillis()
        if (action == lastEventAction && (now - lastEventTimeMs) < 2_500L) {
            return
        }
        lastEventAction = action
        lastEventTimeMs = now

        val label = deviceName ?: prefs.targetDeviceName ?: deviceAddress

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val cancelledBlip = cancelPendingDisconnectBlip()
                val cancelledPendingOff = cancelPendingDisconnect()

                if ((cancelledBlip || cancelledPendingOff) && HotspotStateChecker.isHotspotEnabled(this) == true) {
                    updateNotification("Connected to $label - Hotspot ON")
                    return
                }

                prefs.appendLog("[BT] Connected to $label")
                updateNotification("Connected to $label - Hotspot ON")
                HotspotOrchestrator.setHotspot(this, desiredEnabled = true, reason = "BT Connected: $label")
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                cancelPendingDisconnectBlip()
                cancelPendingDisconnect(silent = true)

                val blipRunnable = Runnable {
                    pendingDisconnectBlipRunnable = null
                    handleConfirmedDisconnect(label)
                }
                pendingDisconnectBlipRunnable = blipRunnable
                handler.postDelayed(blipRunnable, BLIP_GUARD_MS)
            }
        }
    }

    private fun handleConfirmedDisconnect(label: String) {
        prefs.appendLog("[BT] Disconnected from $label")
        if (!prefs.autoOffOnDisconnect) {
            updateNotification("Monitoring: $label (auto-off disabled)")
            return
        }

        val delaySec = prefs.disconnectDelaySec.coerceAtLeast(0)
        val remainingMs = (delaySec * 1000L - BLIP_GUARD_MS).coerceAtLeast(0L)
        if (remainingMs == 0L) {
            triggerHotspotOff(label)
        } else {
            val remainingSec = ((remainingMs + 999L) / 1000L).toInt()
            prefs.appendLog("[BT] Waiting ${remainingSec}s before turning Hotspot OFF...")
            updateNotification("Disconnected - Hotspot OFF in ${remainingSec}s")
            val runnable = Runnable { triggerHotspotOff(label) }
            pendingDisconnectRunnable = runnable
            handler.postDelayed(runnable, remainingMs)
        }
    }

    private fun triggerHotspotOff(label: String) {
        pendingDisconnectRunnable = null
        updateNotification("Monitoring: $label")
        HotspotOrchestrator.setHotspot(this, desiredEnabled = false, reason = "BT Disconnected: $label")
    }

    private fun cancelPendingDisconnectBlip(): Boolean {
        val r = pendingDisconnectBlipRunnable ?: return false
        handler.removeCallbacks(r)
        pendingDisconnectBlipRunnable = null
        return true
    }

    private fun cancelPendingDisconnect(silent: Boolean = false): Boolean {
        val r = pendingDisconnectRunnable ?: return false
        handler.removeCallbacks(r)
        pendingDisconnectRunnable = null
        if (!silent) {
            prefs.appendLog("[BT] Cancelled pending Hotspot OFF (reconnected)")
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun getParcelableDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hotspot_notif)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Car Bluetooth Monitoring",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Bluetooth monitoring active for automatic Car Hotspot control"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        private const val CHANNEL_ID = "car_bt_monitor_channel"
        private const val NOTIFICATION_ID = 101
        private const val BLIP_GUARD_MS = 2_500L

        const val ACTION_BT_EVENT_FORWARD = "com.carautohotspot.app.BT_EVENT_FORWARD"
        const val ACTION_REFRESH_NOTIFICATION = "com.carautohotspot.app.REFRESH_NOTIFICATION"
        const val EXTRA_EVENT_ACTION = "extra_event_action"
        const val EXTRA_DEVICE_ADDRESS = "extra_device_address"
        const val EXTRA_DEVICE_NAME = "extra_device_name"

        fun start(context: Context) {
            val intent = Intent(context, BluetoothMonitorService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BluetoothMonitorService::class.java))
        }
    }
}
