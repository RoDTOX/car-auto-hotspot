package com.tesla.autohotspot.hotspot

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.tesla.autohotspot.data.AppPrefs
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AccessibilityService that toggles Mobile Hotspot on stock Android / ColorOS 16.
 *
 * Strategy:
 * 1. Quick Settings tile (fastest): pulls down Quick Settings, finds the Hotspot tile by
 *    configurable keywords across all active windows (ColorOS Control Center compatible),
 *    verifies its current ON/OFF state, clicks only if needed, then dismisses the shade.
 * 2. Settings screen fallback: if tile is not on the first QS page, launches Tether Settings,
 *    locates the Hotspot switch, toggles if needed, and navigates back.
 */
class HotspotAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val isBusy = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppPrefs(this).appendLog("[Accessibility] Service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand polling is used during active toggle requests to keep idle CPU usage near zero.
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun executeHotspotRequest(
        desiredEnabled: Boolean,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!isBusy.compareAndSet(false, true)) {
            onComplete(false, "Accessibility toggle already in progress")
            return
        }

        val wakeLock = acquireBriefWakeLock()
        val finish: (Boolean, String) -> Unit = { ok, msg ->
            try {
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Throwable) {
            }
            isBusy.set(false)
            onComplete(ok, msg)
        }

        // Pull down Quick Settings first
        val openedQs = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        if (!openedQs) {
            trySettingsFallback(desiredEnabled, finish)
            return
        }

        pollQuickSettings(desiredEnabled, attempt = 0, finish = finish)
    }

    private fun pollQuickSettings(
        desiredEnabled: Boolean,
        attempt: Int,
        finish: (Boolean, String) -> Unit
    ) {
        handler.postDelayed({
            val keywords = AppPrefs(this).getTileKeywords()
            val match = findMatchingNodeAcrossWindows(keywords)

            if (match != null) {
                val currentUiState = inferNodeEnabledState(match)
                if (currentUiState != null && currentUiState == desiredEnabled) {
                    dismissShade()
                    finish(true, "Hotspot already ${if (desiredEnabled) "ON" else "OFF"} (QS verified)")
                    return@postDelayed
                }

                val clicked = clickNodeOrParent(match)
                if (clicked) {
                    handler.postDelayed({
                        dismissShade()
                        finish(true, "Hotspot toggled ${if (desiredEnabled) "ON" else "OFF"} via Quick Settings")
                    }, 450L)
                } else {
                    dismissShade()
                    trySettingsFallback(desiredEnabled, finish)
                }
                return@postDelayed
            }

            if (attempt < MAX_QS_ATTEMPTS) {
                pollQuickSettings(desiredEnabled, attempt + 1, finish)
            } else {
                dismissShade()
                handler.postDelayed({
                    trySettingsFallback(desiredEnabled, finish)
                }, 300L)
            }
        }, QS_POLL_INTERVAL_MS)
    }

    private fun trySettingsFallback(
        desiredEnabled: Boolean,
        finish: (Boolean, String) -> Unit
    ) {
        val launched = launchTetherSettings()
        if (!launched) {
            finish(false, "Hotspot tile not found and could not open Tether Settings")
            return
        }
        pollSettingsScreen(desiredEnabled, attempt = 0, finish = finish)
    }

    private fun pollSettingsScreen(
        desiredEnabled: Boolean,
        attempt: Int,
        finish: (Boolean, String) -> Unit
    ) {
        handler.postDelayed({
            val keywords = AppPrefs(this).getTileKeywords()
            val match = findMatchingNodeAcrossWindows(keywords)
            if (match != null) {
                val switchNode = findAssociatedSwitch(match)
                val targetNode = switchNode ?: match
                val currentState = inferNodeEnabledState(targetNode)

                if (currentState != null && currentState == desiredEnabled) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    finish(true, "Hotspot already ${if (desiredEnabled) "ON" else "OFF"} (Settings verified)")
                    return@postDelayed
                }

                val clicked = clickNodeOrParent(targetNode)
                if (clicked) {
                    handler.postDelayed({
                        performGlobalAction(GLOBAL_ACTION_BACK)
                        finish(true, "Hotspot toggled ${if (desiredEnabled) "ON" else "OFF"} via Settings")
                    }, 500L)
                } else {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    finish(false, "Found Hotspot row in Settings but could not click it")
                }
                return@postDelayed
            }

            if (attempt < MAX_SETTINGS_ATTEMPTS) {
                pollSettingsScreen(desiredEnabled, attempt + 1, finish)
            } else {
                performGlobalAction(GLOBAL_ACTION_BACK)
                finish(false, "Hotspot control not found in Quick Settings or Tether Settings")
            }
        }, SETTINGS_POLL_INTERVAL_MS)
    }

    private fun launchTetherSettings(): Boolean {
        val intents = listOf(
            Intent("android.settings.TETHER_SETTINGS").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            Intent(Intent.ACTION_MAIN).apply {
                component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                return true
            } catch (_: Throwable) {
                // Try next intent
            }
        }
        return false
    }

    private fun findMatchingNodeAcrossWindows(keywords: List<String>): AccessibilityNodeInfo? {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { window ->
                window.root?.let { roots.add(it) }
            }
        } catch (_: Throwable) {
        }
        rootInActiveWindow?.let { roots.add(it) }

        for (root in roots) {
            val found = dfsFindByKeywords(root, keywords)
            if (found != null) return found
        }
        return null
    }

    private fun dfsFindByKeywords(
        node: AccessibilityNodeInfo?,
        keywords: List<String>
    ): AccessibilityNodeInfo? {
        if (node == null) return null

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val combined = "$text $desc".lowercase()

        if (combined.isNotBlank() && keywords.any { kw -> combined.contains(kw.lowercase()) }) {
            // Avoid matching our own app's UI text if MainActivity is open during a manual test
            val pkg = node.packageName?.toString().orEmpty()
            if (pkg != packageName) {
                return node
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = dfsFindByKeywords(child, keywords)
            if (match != null) return match
        }
        return null
    }

    private fun findAssociatedSwitch(labelNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        // Walk up up to 3 parents and look for a checkable / Switch widget in that row
        var container: AccessibilityNodeInfo? = labelNode.parent
        repeat(3) {
            val current = container ?: return null
            val sw = findCheckableDescendant(current)
            if (sw != null) return sw
            container = current.parent
        }
        return null
    }

    private fun findCheckableDescendant(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isCheckable) return node
        val cls = node.className?.toString().orEmpty()
        if (cls.contains("Switch", ignoreCase = true) || cls.contains("CheckBox", ignoreCase = true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findCheckableDescendant(child)
            if (found != null) return found
        }
        return null
    }

    private fun inferNodeEnabledState(node: AccessibilityNodeInfo): Boolean? {
        // 1. Direct checkable / selected properties on node or clickable parent
        val candidates = listOfNotNull(node, node.parent, node.parent?.parent)
        for (c in candidates) {
            if (c.isCheckable) {
                return c.isChecked
            }
        }

        // 2. stateDescription / contentDescription keywords (EN & RO, ColorOS / AOSP)
        for (c in candidates) {
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.stateDescription?.toString()?.lowercase().orEmpty()
            } else {
                ""
            }
            val desc = c.contentDescription?.toString()?.lowercase().orEmpty()
            val combined = "$stateDesc $desc"

            if (combined.contains("dezactivat") || combined.contains("oprit") ||
                combined.contains("inactiv") || Regex("\\boff\\b").containsMatchIn(combined)
            ) {
                return false
            }
            if (combined.contains("activat") || combined.contains("pornit") ||
                combined.contains("active") || Regex("\\bon\\b").containsMatchIn(combined)
            ) {
                return true
            }
        }

        // 3. ColorOS Quick Settings tiles often use isSelected when ON
        for (c in candidates) {
            if (c.isClickable && c.isSelected) {
                return true
            }
        }

        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        repeat(5) {
            val target = current ?: return false
            if (target.isClickable && target.isEnabled) {
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
            }
            current = target.parent
        }
        return false
    }

    private fun dismissShade() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireBriefWakeLock(): PowerManager.WakeLock? {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
            if (pm.isInteractive) return null
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "TeslaAutoHotspot:QsWakeLock"
            )
            wl.acquire(5_000L)
            wl
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        @Volatile
        private var instance: HotspotAccessibilityService? = null

        private const val QS_POLL_INTERVAL_MS = 350L
        private const val MAX_QS_ATTEMPTS = 6
        private const val SETTINGS_POLL_INTERVAL_MS = 450L
        private const val MAX_SETTINGS_ATTEMPTS = 6

        fun isServiceRunning(): Boolean = instance != null

        fun requestHotspotState(
            desiredEnabled: Boolean,
            onComplete: (Boolean, String) -> Unit
        ) {
            val service = instance
            if (service == null) {
                onComplete(false, "Accessibility Service is not enabled")
                return
            }
            service.executeHotspotRequest(desiredEnabled, onComplete)
        }
    }
}
