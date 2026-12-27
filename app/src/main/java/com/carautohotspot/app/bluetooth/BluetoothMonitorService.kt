package com.carautohotspot.app.bluetooth

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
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
    private var pendingRetryDesiredState: Boolean? = null
    private var pendingRetryLabel: String? = null
    private var lastEventAction: String? = null
    private var lastEventTimeMs: Long = 0L

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                handleUserUnlocked()
            } else {
                handleBluetoothIntent(intent)
            }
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
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, btReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        isRunning = true
        prefs.appendLog("[BT Service] Monitoring started")

        handler.postDelayed({
            checkAlreadyConnectedTarget()
        }, 700L)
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
                if (pendingRetryDesiredState == false) {
                    clearPendingRetry()
                }

                if ((cancelledBlip || cancelledPendingOff) && HotspotStateChecker.isHotspotEnabled(this) == true) {
                    updateNotification("Connected to $label - Hotspot ON")
                    return
                }

                prefs.appendLog("[BT] Connected to $label")
                updateNotification("Connected to $label - Hotspot ON")
                triggerHotspotWithRetry(desiredEnabled = true, label = label, reason = "BT Connected: $label")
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
        if (pendingRetryDesiredState == true) {
            clearPendingRetry()
        }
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
        triggerHotspotWithRetry(desiredEnabled = false, label = label, reason = "BT Disconnected: $label")
    }

    private fun triggerHotspotWithRetry(desiredEnabled: Boolean, label: String, reason: String) {
        HotspotOrchestrator.setHotspot(this, desiredEnabled = desiredEnabled, reason = reason) { ok, _ ->
            if (!ok) {
                pendingRetryDesiredState = desiredEnabled
                pendingRetryLabel = label
                val stateLabel = if (desiredEnabled) "ON" else "OFF"
                updateNotification("Pending Hotspot $stateLabel (unlock phone to retry)")
            } else if (pendingRetryDesiredState == desiredEnabled) {
                clearPendingRetry()
            }
        }
    }

    private fun handleUserUnlocked() {
        val desired = pendingRetryDesiredState ?: return
        val label = pendingRetryLabel ?: prefs.targetDeviceName ?: "Car"
        clearPendingRetry()

        if (!prefs.isEnabled) return
        val currentState = HotspotStateChecker.isHotspotEnabled(this)
        if (currentState != null && currentState == desired) return

        // If retrying ON, verify target car is still connected
        if (desired && !isTargetCarCurrentlyConnected()) {
            return
        }

        val stateLabel = if (desired) "ON" else "OFF"
        prefs.appendLog("[BT Service] Phone unlocked - retrying Hotspot $stateLabel")
        updateNotification(if (desired) "Connected to $label - Hotspot ON" else "Monitoring: $label")
        triggerHotspotWithRetry(desiredEnabled = desired, label = label, reason = "Unlock retry: $label")
    }

    private fun checkAlreadyConnectedTarget() {
        if (!prefs.isEnabled) return
        val targetAddr = prefs.targetDeviceAddress ?: return
        if (!isTargetCarCurrentlyConnected()) return

        val currentState = HotspotStateChecker.isHotspotEnabled(this)
        if (currentState == true) return

        val label = prefs.targetDeviceName ?: targetAddr
        prefs.appendLog("[BT Service] Car already connected ($label) - starting Hotspot")
        updateNotification("Connected to $label - Hotspot ON")
        triggerHotspotWithRetry(desiredEnabled = true, label = label, reason = "Already connected: $label")
    }

    @SuppressLint("MissingPermission")
    private fun isTargetCarCurrentlyConnected(): Boolean {
        val targetAddr = prefs.targetDeviceAddress ?: return false
        return try {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
            val adapter = btManager.adapter ?: return false
            if (!adapter.isEnabled) return false

            val bonded = adapter.bondedDevices.orEmpty()
            val targetDevice = bonded.firstOrNull { it.address.equals(targetAddr, ignoreCase = true) }
            if (targetDevice != null) {
                val isConnectedMethod = targetDevice.javaClass.getMethod("isConnected")
                val connected = isConnectedMethod.invoke(targetDevice) as? Boolean
                if (connected == true) return true
            }

            val gattConnected = btManager.getConnectedDevices(BluetoothProfile.GATT)
            gattConnected.any { it.address.equals(targetAddr, ignoreCase = true) }
        } catch (_: Throwable) {
            false
        }
    }

    private fun clearPendingRetry() {
        pendingRetryDesiredState = null
        pendingRetryLabel = null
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
