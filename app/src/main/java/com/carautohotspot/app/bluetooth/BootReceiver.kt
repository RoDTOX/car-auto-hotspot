package com.carautohotspot.app.bluetooth

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.carautohotspot.app.data.AppPrefs

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val prefs = AppPrefs(context)
            if (prefs.isEnabled) {
                prefs.appendLog("[Boot] Restarting Bluetooth monitor service")
                BluetoothMonitorService.start(context)
            }
        }
    }
}
