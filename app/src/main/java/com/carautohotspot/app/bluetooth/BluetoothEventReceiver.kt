package com.carautohotspot.app.bluetooth

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.carautohotspot.app.data.AppPrefs

/**
 * Manifest-registered receiver to wake the monitoring service if the OS killed it before a BT event.
 */
class BluetoothEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (BluetoothMonitorService.isRunning) return

        val prefs = AppPrefs(context)
        if (!prefs.isEnabled) return

        val action = intent.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED
        ) {
            return
        }

        @Suppress("DEPRECATION")
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return

        val targetAddr = prefs.targetDeviceAddress ?: return
        if (!device.address.equals(targetAddr, ignoreCase = true)) return

        val deviceName = try {
            device.name
        } catch (_: SecurityException) {
            null
        }

        val forwardIntent = Intent(context, BluetoothMonitorService::class.java).apply {
            this.action = BluetoothMonitorService.ACTION_BT_EVENT_FORWARD
            putExtra(BluetoothMonitorService.EXTRA_EVENT_ACTION, action)
            putExtra(BluetoothMonitorService.EXTRA_DEVICE_ADDRESS, device.address)
            putExtra(BluetoothMonitorService.EXTRA_DEVICE_NAME, deviceName)
        }
        ContextCompat.startForegroundService(context, forwardIntent)
    }
}
