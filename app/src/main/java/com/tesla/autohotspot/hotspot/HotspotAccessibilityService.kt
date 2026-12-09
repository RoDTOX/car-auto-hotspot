package com.tesla.autohotspot.hotspot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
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
 * Features:
 * - Calibration Wizard: pulls down Quick Settings, locates the Hotspot tile by user's label,
 *   tests ACTION_CLICK (with automatic dispatchGesture coordinate fallback), learns exact
 *   ON and OFF UI signatures, restores OFF state, and saves the calibrated profile.
 * - Learn by Tap (zero extra permissions): pulls down Quick Settings and listens for a single
 *   user tap on the Hotspot button to auto-capture its exact label and screen coordinates.
 * - Normal operation: uses learned ON/OFF signatures + ACTION_CLICK or dispatchGesture,
 *   with Tether Settings screen as secondary fallback.
 */
class HotspotAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val isBusy = AtomicBoolean(false)

    // Learn-by-Tap state
    @Volatile
    private var isLearningTap = false
    private var learnTapCallback: ((Boolean, String, Int, Int) -> Unit)? = null
    private var learnTapTimeoutRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppPrefs(this).appendLog("[Accessibility] Service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isLearningTap || event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED) return

        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == packageName) return

        val source = event.source ?: return
        val rect = Rect()
        source.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return

        val label = extractBestLabel(source)
        if (label.isBlank()) return

        val cx = rect.centerX()
        val cy = rect.centerY()
        val viewId = source.viewIdResourceName

        finishLearnTap(true, label, cx, cy, viewId)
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

    // -------------------------------------------------------------------------
    // Learn by Tap (watches 1 user tap on Quick Settings tile)
    // -------------------------------------------------------------------------

    fun startLearnByTap(onResult: (Boolean, String, Int, Int) -> Unit) {
        if (!isBusy.compareAndSet(false, true)) {
            onResult(false, "Service busy", -1, -1)
            return
        }

        val prefs = AppPrefs(this)
        prefs.appendLog("[Learn] Opening Quick Settings - tap your Hotspot button once")
        isLearningTap = true
        learnTapCallback = onResult

        val timeout = Runnable {
            finishLearnTap(false, "Timed out waiting for tap (15s)", -1, -1, null)
        }
        learnTapTimeoutRunnable = timeout
        handler.postDelayed(timeout, 15_000L)

        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
    }

    private fun finishLearnTap(
        success: Boolean,
        labelOrError: String,
        cx: Int,
        cy: Int,
        viewId: String?
    ) {
        if (!isLearningTap) return
        isLearningTap = false
        learnTapTimeoutRunnable?.let { handler.removeCallbacks(it) }
        learnTapTimeoutRunnable = null

        val callback = learnTapCallback
        learnTapCallback = null
        isBusy.set(false)

        if (success) {
            val prefs = AppPrefs(this)
            prefs.hotspotButtonName = labelOrError
            prefs.calibratedCenterX = cx
            prefs.calibratedCenterY = cy
            prefs.calibratedViewId = viewId
            prefs.appendLog("[Learn] Captured '$labelOrError' at ($cx, $cy)")
            handler.postDelayed({ dismissShade() }, 400L)
        } else {
            AppPrefs(this).appendLog("[Learn] $labelOrError")
        }

        handler.post {
            callback?.invoke(success, labelOrError, cx, cy)
        }
    }

    // -------------------------------------------------------------------------
    // Calibration Wizard (AutoHotspot-style ON -> check -> OFF -> Done)
    // -------------------------------------------------------------------------

    fun runCalibration(
        buttonName: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!isBusy.compareAndSet(false, true)) {
            onComplete(false, "Another Accessibility operation is in progress")
            return
        }

        val prefs = AppPrefs(this)
        val targetLabel = buttonName.trim().ifEmpty { prefs.hotspotButtonName }
        prefs.hotspotButtonName = targetLabel
        prefs.appendLog("[Calibrate] Starting calibration for '$targetLabel'...")

        val finish: (Boolean, String) -> Unit = { ok, msg ->
            dismissShade()
            isBusy.set(false)
            prefs.appendLog("[Calibrate] $msg")
            handler.post { onComplete(ok, msg) }
        }

        if (!performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) {
            finish(false, "Could not open Quick Settings")
            return
        }

        findTileForCalibration(targetLabel, attempt = 0, finish = finish)
    }

    private fun findTileForCalibration(
        targetLabel: String,
        attempt: Int,
        finish: (Boolean, String) -> Unit
    ) {
        handler.postDelayed({
            val node = findMatchingNodeAcrossWindows(listOf(targetLabel))
            if (node == null) {
                if (attempt < MAX_QS_ATTEMPTS) {
                    findTileForCalibration(targetLabel, attempt + 1, finish)
                } else {
                    finish(false, "Button '$targetLabel' not found in Quick Settings. Put it on page 1 or use Learn by Tap.")
                }
                return@postDelayed
            }

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val cx = rect.centerX()
            val cy = rect.centerY()
            val viewId = node.viewIdResourceName
            val initialSig = buildNodeSignature(node)
            val initialHotspotState = HotspotStateChecker.isHotspotEnabled(this)

            AppPrefs(this).appendLog("[Calibrate] Found '$targetLabel' at ($cx,$cy), testing click...")

            // Step 1: Try ACTION_CLICK first
            val actionClicked = clickNodeOrParent(node)
            if (actionClicked) {
                verifyFirstToggle(
                    targetLabel = targetLabel,
                    cx = cx,
                    cy = cy,
                    viewId = viewId,
                    initialSig = initialSig,
                    initialHotspotState = initialHotspotState,
                    usedGesture = false,
                    finish = finish
                )
            } else {
                // Node not clickable via Accessibility -> immediately test dispatchGesture
                AppPrefs(this).appendLog("[Calibrate] ACTION_CLICK unavailable, testing tap gesture at ($cx,$cy)...")
                tapAtCoordinates(cx, cy) {
                    verifyFirstToggle(
                        targetLabel = targetLabel,
                        cx = cx,
                        cy = cy,
                        viewId = viewId,
                        initialSig = initialSig,
                        initialHotspotState = initialHotspotState,
                        usedGesture = true,
                        finish = finish
                    )
                }
            }
        }, QS_POLL_INTERVAL_MS)
    }

    private fun verifyFirstToggle(
        targetLabel: String,
        cx: Int,
        cy: Int,
        viewId: String?,
        initialSig: String,
        initialHotspotState: Boolean?,
        usedGesture: Boolean,
        finish: (Boolean, String) -> Unit
    ) {
        handler.postDelayed({
            val updatedNode = findMatchingNodeAcrossWindows(listOf(targetLabel))
            val afterSig = updatedNode?.let { buildNodeSignature(it) } ?: initialSig
            val afterHotspotState = HotspotStateChecker.isHotspotEnabled(this)

            val sigChanged = afterSig != initialSig
            val netChanged = initialHotspotState != null && afterHotspotState != null && afterHotspotState != initialHotspotState

            if (!sigChanged && !netChanged && !usedGesture && cx > 0 && cy > 0) {
                // ACTION_CLICK was ignored by ColorOS -> retry with dispatchGesture!
                AppPrefs(this).appendLog("[Calibrate] ACTION_CLICK had no effect, switching to gesture tap...")
                tapAtCoordinates(cx, cy) {
                    verifyFirstToggle(
                        targetLabel = targetLabel,
                        cx = cx,
                        cy = cy,
                        viewId = viewId,
                        initialSig = initialSig,
                        initialHotspotState = initialHotspotState,
                        usedGesture = true,
                        finish = finish
                    )
                }
                return@postDelayed
            }

            if (!sigChanged && !netChanged) {
                finish(false, "Tapped '$targetLabel' but Hotspot state did not change")
                return@postDelayed
            }

            // Determine which signature is ON and which is OFF
            val isNowOn = afterHotspotState
                ?: updatedNode?.let { inferNodeEnabledState(it, useCalibrated = false) }
                ?: true

            val onSig = if (isNowOn) afterSig else initialSig
            val offSig = if (isNowOn) initialSig else afterSig

            AppPrefs(this).appendLog("[Calibrate] Step 1 OK (Hotspot=${if (isNowOn) "ON" else "OFF"}). Restoring OFF...")

            // Step 2: Toggle back if currently ON so we finish cleanly with Hotspot OFF
            if (isNowOn) {
                val restoreAction: () -> Unit = {
                    handler.postDelayed({
                        val finalNode = findMatchingNodeAcrossWindows(listOf(targetLabel))
                        val finalSig = finalNode?.let { buildNodeSignature(it) }
                        AppPrefs(this).saveCalibration(
                            buttonName = targetLabel,
                            centerX = cx,
                            centerY = cy,
                            viewId = viewId,
                            onSignature = onSig,
                            offSignature = finalSig ?: offSig,
                            useGesture = usedGesture
                        )
                        val modeStr = if (usedGesture) "Gesture tap" else "Accessibility click"
                        finish(true, "Done! Calibrated '$targetLabel' ($modeStr)")
                    }, 1600L)
                }

                if (usedGesture || updatedNode == null || !clickNodeOrParent(updatedNode)) {
                    tapAtCoordinates(cx, cy) { restoreAction() }
                } else {
                    restoreAction()
                }
            } else {
                AppPrefs(this).saveCalibration(
                    buttonName = targetLabel,
                    centerX = cx,
                    centerY = cy,
                    viewId = viewId,
                    onSignature = onSig,
                    offSignature = offSig,
                    useGesture = usedGesture
                )
                val modeStr = if (usedGesture) "Gesture tap" else "Accessibility click"
                finish(true, "Done! Calibrated '$targetLabel' ($modeStr)")
            }
        }, 1800L)
    }

    // -------------------------------------------------------------------------
    // Normal Runtime Toggle (triggered by Tesla BT connect/disconnect or Manual Test)
    // -------------------------------------------------------------------------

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
            val prefs = AppPrefs(this)
            val keywords = prefs.getTileKeywords()
            val match = findMatchingNodeAcrossWindows(keywords)

            if (match != null) {
                val currentUiState = inferNodeEnabledState(match, useCalibrated = true)
                if (currentUiState != null && currentUiState == desiredEnabled) {
                    dismissShade()
                    finish(true, "Hotspot already ${if (desiredEnabled) "ON" else "OFF"} (QS verified)")
                    return@postDelayed
                }

                val rect = Rect()
                match.getBoundsInScreen(rect)
                val cx = if (rect.width() > 0) rect.centerX() else prefs.calibratedCenterX
                val cy = if (rect.height() > 0) rect.centerY() else prefs.calibratedCenterY

                if (prefs.calibratedUseGesture && cx > 0 && cy > 0) {
                    tapAtCoordinates(cx, cy) {
                        handler.postDelayed({
                            dismissShade()
                            finish(true, "Hotspot toggled ${if (desiredEnabled) "ON" else "OFF"} via calibrated gesture")
                        }, 450L)
                    }
                    return@postDelayed
                }

                val clicked = clickNodeOrParent(match)
                if (clicked) {
                    handler.postDelayed({
                        dismissShade()
                        finish(true, "Hotspot toggled ${if (desiredEnabled) "ON" else "OFF"} via Quick Settings")
                    }, 450L)
                } else if (cx > 0 && cy > 0) {
                    tapAtCoordinates(cx, cy) {
                        handler.postDelayed({
                            dismissShade()
                            finish(true, "Hotspot toggled ${if (desiredEnabled) "ON" else "OFF"} via tap gesture")
                        }, 450L)
                    }
                } else {
                    dismissShade()
                    trySettingsFallback(desiredEnabled, finish)
                }
                return@postDelayed
            }

            if (attempt < MAX_QS_ATTEMPTS) {
                pollQuickSettings(desiredEnabled, attempt + 1, finish)
            } else {
                // If calibrated coordinates exist, try direct gesture tap before Settings fallback
                if (prefs.isCalibrated && prefs.calibratedCenterX > 0 && prefs.calibratedCenterY > 0) {
                    tapAtCoordinates(prefs.calibratedCenterX, prefs.calibratedCenterY) {
                        handler.postDelayed({
                            dismissShade()
                            finish(true, "Hotspot toggled ${if (desiredEnabled) "ON" else "OFF"} via saved coordinates")
                        }, 450L)
                    }
                } else {
                    dismissShade()
                    handler.postDelayed({
                        trySettingsFallback(desiredEnabled, finish)
                    }, 300L)
                }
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
                val currentState = inferNodeEnabledState(targetNode, useCalibrated = false)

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

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun tapAtCoordinates(x: Int, y: Int, onDone: () -> Unit) {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                onDone()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                onDone()
            }
        }, null)
        if (!dispatched) {
            onDone()
        }
    }

    private fun buildNodeSignature(node: AccessibilityNodeInfo): String {
        val target = findClickableOrSelf(node)
        val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            target.stateDescription?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val desc = target.contentDescription?.toString()?.trim().orEmpty()
        val text = target.text?.toString()?.trim().orEmpty()
        return "chk=${target.isChecked}|sel=${target.isSelected}|st=$stateDesc|cd=$desc|tx=$text"
    }

    private fun findClickableOrSelf(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var cur: AccessibilityNodeInfo? = node
        repeat(4) {
            val candidate = cur ?: return node
            if (candidate.isClickable) return candidate
            cur = candidate.parent
        }
        return node
    }

    private fun extractBestLabel(node: AccessibilityNodeInfo): String {
        val stateWords = setOf("on", "off", "activat", "dezactivat", "pornit", "oprit")

        // 1. Prefer contentDescription (on ColorOS 16, Switch.text is "On"/"Off" while contentDescription is "Personal hotspot")
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) {
            val cleaned = desc.substringBefore(",").trim()
            if (cleaned.isNotEmpty() && cleaned.lowercase() !in stateWords) {
                return cleaned
            }
        }

        // 2. Direct text if it is not just a state word ("On"/"Off")
        val directText = node.text?.toString()?.trim().orEmpty()
        if (directText.isNotEmpty() && directText.lowercase() !in stateWords) {
            return directText
        }

        // 3. Search sibling/child TextViews inside the parent tile container
        val container = node.parent ?: node
        val found = findNonStateText(container, stateWords)
        if (found != null) return found

        return ""
    }

    private fun findNonStateText(node: AccessibilityNodeInfo?, stateWords: Set<String>): String? {
        if (node == null) return null
        val t = node.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty() && t.lowercase() !in stateWords) return t
        for (i in 0 until node.childCount) {
            val res = findNonStateText(node.getChild(i), stateWords)
            if (res != null) return res
        }
        return null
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

        val matches = mutableListOf<AccessibilityNodeInfo>()
        for (root in roots) {
            dfsCollectByKeywords(root, keywords, matches)
        }
        if (matches.isEmpty()) return null

        // Rank matches:
        // 1. Checkable & clickable (e.g. ColorOS 16 android.widget.Switch with desc="Personal hotspot")
        // 2. Clickable
        // 3. Plain label TextView -> resolve its sibling Switch inside the tile container
        val best = matches.maxByOrNull { node ->
            var score = 0
            if (node.isCheckable) score += 100
            if (node.isClickable) score += 50
            val cls = node.className?.toString().orEmpty()
            if (cls.contains("Switch", ignoreCase = true) || cls.contains("CompoundButton", ignoreCase = true)) {
                score += 40
            }
            score
        } ?: return null

        if (!best.isCheckable && !best.isClickable) {
            findAssociatedSwitch(best)?.let { return it }
        }
        return best
    }

    private fun dfsCollectByKeywords(
        node: AccessibilityNodeInfo?,
        keywords: List<String>,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val combined = "$text $desc".lowercase()

        if (combined.isNotBlank() && keywords.any { kw -> combined.contains(kw.lowercase()) }) {
            val pkg = node.packageName?.toString().orEmpty()
            if (pkg != packageName) {
                out.add(node)
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            dfsCollectByKeywords(child, keywords, out)
        }
    }

    private fun findAssociatedSwitch(labelNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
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

    private fun inferNodeEnabledState(node: AccessibilityNodeInfo, useCalibrated: Boolean): Boolean? {
        // 0. Check learned calibration signatures first (most accurate for OEM ROMs like ColorOS)
        if (useCalibrated) {
            val prefs = AppPrefs(this)
            val onSig = prefs.calibratedOnSignature
            val offSig = prefs.calibratedOffSignature
            if (!onSig.isNullOrBlank() && !offSig.isNullOrBlank() && onSig != offSig) {
                val currentSig = buildNodeSignature(node)
                if (currentSig == onSig) return true
                if (currentSig == offSig) return false
            }
        }

        // 1. Direct checkable property on node or clickable parent
        val candidates = listOfNotNull(node, node.parent, node.parent?.parent)
        for (c in candidates) {
            if (c.isCheckable) {
                return c.isChecked
            }
        }

        // 2. text / stateDescription / contentDescription keywords (EN & RO)
        for (c in candidates) {
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.stateDescription?.toString()?.lowercase().orEmpty()
            } else {
                ""
            }
            val textVal = c.text?.toString()?.trim()?.lowercase().orEmpty()
            val desc = c.contentDescription?.toString()?.lowercase().orEmpty()
            val combined = "$textVal $stateDesc $desc"

            if (textVal == "off" || textVal == "oprit" || textVal == "dezactivat" ||
                combined.contains("dezactivat") || combined.contains("oprit") ||
                combined.contains("inactiv") || Regex("\\boff\\b").containsMatchIn(combined)
            ) {
                return false
            }
            if (textVal == "on" || textVal == "pornit" || textVal == "activat" ||
                combined.contains("activat") || combined.contains("pornit") ||
                Regex("\\bon\\b").containsMatchIn(combined)
            ) {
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

    private fun isSystemUiShadeOpen(): Boolean {
        val activePkg = rootInActiveWindow?.packageName?.toString().orEmpty()
        if (activePkg == "com.android.systemui") return true
        return try {
            windows?.any { w ->
                w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM &&
                    w.root?.packageName?.toString() == "com.android.systemui" &&
                    (w.root?.let { dfsHasQuickSettingsNode(it) } == true)
            } == true
        } catch (_: Throwable) {
            false
        }
    }

    private fun dfsHasQuickSettingsNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val id = node.viewIdResourceName.orEmpty()
        if (id.contains("qs", ignoreCase = true) || id.contains("tile", ignoreCase = true)) {
            return true
        }
        for (i in 0 until node.childCount) {
            if (dfsHasQuickSettingsNode(node.getChild(i))) return true
        }
        return false
    }

    private fun swipeUpToCloseShade() {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val startY = dm.heightPixels * 0.85f
        val endY = dm.heightPixels * 0.25f
        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 180L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun dismissShade() {
        // 1. Standard Android 12+ action
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }

        // 2. ColorOS 16 split Control Center often ignores DISMISS_NOTIFICATION_SHADE -> verify & send BACK
        handler.postDelayed({
            if (isSystemUiShadeOpen()) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                // 3. Final fallback: physical swipe-up gesture if Control Center is still visible
                handler.postDelayed({
                    if (isSystemUiShadeOpen()) {
                        swipeUpToCloseShade()
                    }
                }, 250L)
            }
        }, 250L)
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

        fun requestCalibration(
            buttonName: String,
            onComplete: (Boolean, String) -> Unit
        ) {
            val service = instance
            if (service == null) {
                onComplete(false, "Enable Accessibility Service first")
                return
            }
            service.runCalibration(buttonName, onComplete)
        }

        fun requestLearnByTap(
            onResult: (Boolean, String, Int, Int) -> Unit
        ) {
            val service = instance
            if (service == null) {
                onResult(false, "Enable Accessibility Service first", -1, -1)
                return
            }
            service.startLearnByTap(onResult)
        }
    }
}
