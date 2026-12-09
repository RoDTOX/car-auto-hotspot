package com.carautohotspot.app.hotspot

import androidx.annotation.Keep
import com.carautohotspot.app.IShizukuHotspotService
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process when Shizuku is active.
 * Attempts to toggle Wi-Fi tethering via Android shell commands; if unsupported
 * on the device's OEM ROM, returns false so the app falls back to Accessibility Service.
 */
@Keep
class ShizukuHotspotUserService : IShizukuHotspotService.Stub() {

    override fun setHotspotEnabled(enable: Boolean): Boolean {
        val action = if (enable) "start" else "stop"
        val commands = listOf(
            arrayOf("cmd", "connectivity", "tethering", action, "0"),
            arrayOf("cmd", "tethering", action, "wifi")
        )

        for (cmd in commands) {
            try {
                val process = ProcessBuilder(*cmd)
                    .redirectErrorStream(true)
                    .start()
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    return true
                }
            } catch (_: Throwable) {
                // Try next command
            }
        }
        return false
    }

    override fun destroy() {
        exitProcess(0)
    }
}
