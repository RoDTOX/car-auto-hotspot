package com.carautohotspot.app.hotspot

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.carautohotspot.app.data.AppPrefs
import java.util.concurrent.Executors

/**
 * Hybrid Hotspot Orchestrator:
 * 1. Checks current hotspot state to avoid redundant toggles.
 * 2. If Hybrid/Shizuku is enabled and Shizuku is running + authorized, attempts silent Shizuku toggle.
 * 3. Automatically falls back to HotspotAccessibilityService (primary path on Oppo Find X8 Pro).
 */
object HotspotOrchestrator {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun setHotspot(
        context: Context,
        desiredEnabled: Boolean,
        reason: String,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        val prefs = AppPrefs(appContext)
        val actionLabel = if (desiredEnabled) "ON" else "OFF"
        prefs.appendLog("Request Hotspot $actionLabel ($reason)")

        executor.execute {
            // Do NOT skip as "already ON/OFF" if an opposite Accessibility toggle is currently in flight!
            // That prevents the race where an in-flight OFF hasn't clicked yet while a newer ON arrives.
            val inFlight = HotspotAccessibilityService.isToggleInProgress()
            val currentState = HotspotStateChecker.isHotspotEnabled(appContext)
            if (!inFlight && currentState != null && currentState == desiredEnabled) {
                val msg = "Hotspot already $actionLabel - skipping"
                prefs.appendLog(msg)
                notifyResult(onResult, true, msg)
                return@execute
            }

            // 1. Try Shizuku if enabled and ready
            if (prefs.preferShizuku && ShizukuHotspotController.getStatus() == ShizukuHotspotController.Status.READY) {
                prefs.appendLog("[Shizuku] Attempting silent toggle $actionLabel...")
                val shizukuOk = ShizukuHotspotController.trySetHotspot(appContext, desiredEnabled)
                if (shizukuOk) {
                    val msg = "[Shizuku] Hotspot turned $actionLabel"
                    prefs.appendLog(msg)
                    notifyResult(onResult, true, msg)
                    return@execute
                } else {
                    prefs.appendLog("[Shizuku] Command unsupported on this ROM, falling back to Accessibility")
                }
            }

            // 2. Accessibility Service (primary / fallback)
            mainHandler.post {
                HotspotAccessibilityService.requestHotspotState(desiredEnabled) { ok, detail ->
                    prefs.appendLog("[Accessibility] $detail")
                    notifyResult(onResult, ok, detail)
                }
            }
        }
    }

    private fun notifyResult(
        callback: ((Boolean, String) -> Unit)?,
        success: Boolean,
        message: String
    ) {
        if (callback == null) return
        mainHandler.post { callback(success, message) }
    }
}
