package com.carautohotspot.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.carautohotspot.app.R
import com.carautohotspot.app.bluetooth.BluetoothMonitorService
import com.carautohotspot.app.data.AppPrefs
import com.carautohotspot.app.databinding.ActivityMainBinding
import com.carautohotspot.app.hotspot.HotspotAccessibilityService
import com.carautohotspot.app.hotspot.HotspotOrchestrator
import com.carautohotspot.app.hotspot.ShizukuHotspotController
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs

    private var forceSetupMode = false
    private var currentFixAction: (() -> Unit)? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshAll()
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuHotspotController.SHIZUKU_REQUEST_CODE) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                prefs.appendLog("[Shizuku] Permission ${if (granted) "granted" else "denied"}")
                refreshAll()
            }
        }

    private val uiHandler = Handler(Looper.getMainLooper())
    private var lastBroadcastHotspotState: Boolean? = null

    private val hotspotPollRunnable = object : Runnable {
        override fun run() {
            refreshHotspotPill()
            uiHandler.postDelayed(this, 1_500L)
        }
    }

    private val wifiApReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == "android.net.wifi.WIFI_AP_STATE_CHANGED") {
                val state = intent.getIntExtra("wifi_state", -1)
                val overrideState = when (state) {
                    13 -> true   // WIFI_AP_STATE_ENABLED
                    11 -> false  // WIFI_AP_STATE_DISABLED
                    else -> null
                }
                if (overrideState != null) {
                    lastBroadcastHotspotState = overrideState
                }
                refreshHotspotPill(overrideState)
            }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppPrefs.KEY_EVENT_LOG) {
            runOnUiThread {
                refreshLogView()
                refreshHotspotPill()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(top = bars.top, bottom = bars.bottom)
            insets
        }

        prefs = AppPrefs(this)
        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }

        bindInitialState()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        prefs.registerListener(prefsListener)
        val apFilter = IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED")
        ContextCompat.registerReceiver(this, wifiApReceiver, apFilter, ContextCompat.RECEIVER_EXPORTED)
        uiHandler.removeCallbacks(hotspotPollRunnable)
        uiHandler.postDelayed(hotspotPollRunnable, 1_500L)
        refreshAll()
        refreshLogView()
    }

    override fun onPause() {
        uiHandler.removeCallbacks(hotspotPollRunnable)
        try {
            unregisterReceiver(wifiApReceiver)
        } catch (_: Throwable) {
        }
        prefs.unregisterListener(prefsListener)
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshHotspotPill()
        }
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun bindInitialState() {
        binding.switchMaster.isChecked = prefs.isEnabled
        binding.switchHybridShizuku.isChecked = prefs.preferShizuku
        binding.switchAutoOff.isChecked = prefs.autoOffOnDisconnect
        binding.etButtonName.setText(prefs.hotspotButtonName)
        syncDelayChip()
    }

    private fun setupListeners() {
        // --- Home View Listeners ---
        binding.switchMaster.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                if (!hasRequiredRuntimePermissions()) {
                    binding.switchMaster.isChecked = false
                    requestRuntimePermissions()
                    return@setOnCheckedChangeListener
                }
                if (prefs.targetDeviceAddress == null) {
                    binding.switchMaster.isChecked = false
                    showBluetoothDevicePicker()
                    return@setOnCheckedChangeListener
                }
                prefs.isEnabled = true
                BluetoothMonitorService.start(this)
            } else {
                prefs.isEnabled = false
                BluetoothMonitorService.stop(this)
            }
            refreshHealthCard()
        }

        binding.switchAutoOff.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoOffOnDisconnect = isChecked
            updateHomeSummary()
        }

        binding.chipGroupDelay.setOnCheckedStateChangeListener { _, checkedIds ->
            val selectedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val sec = when (selectedId) {
                R.id.chipDelay0 -> 0
                R.id.chipDelay15 -> 15
                R.id.chipDelay30 -> 30
                R.id.chipDelay60 -> 60
                else -> 15
            }
            if (prefs.disconnectDelaySec != sec) {
                prefs.disconnectDelaySec = sec
                updateHomeSummary()
            }
        }

        binding.cardHealth.setOnClickListener {
            refreshAll()
        }

        binding.btnHealthFix.setOnClickListener {
            currentFixAction?.invoke()
        }

        binding.btnTestOn.setOnClickListener {
            if (!prefs.isCalibrated) {
                toast("Calibrate your Hotspot button first")
                return@setOnClickListener
            }
            HotspotOrchestrator.setHotspot(this, desiredEnabled = true, reason = "Manual Test ON") { _, msg ->
                toast(msg)
            }
        }

        binding.btnTestOff.setOnClickListener {
            if (!prefs.isCalibrated) {
                toast("Calibrate your Hotspot button first")
                return@setOnClickListener
            }
            HotspotOrchestrator.setHotspot(this, desiredEnabled = false, reason = "Manual Test OFF") { _, msg ->
                toast(msg)
            }
        }

        binding.btnOpenSetup.setOnClickListener {
            forceSetupMode = true
            updateViewMode()
        }

        binding.btnToggleAdvanced.setOnClickListener {
            val showing = binding.cardAdvanced.visibility == View.VISIBLE
            binding.cardAdvanced.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnToggleAdvanced.text = if (showing) "Advanced" else "Hide"
        }

        binding.switchHybridShizuku.setOnCheckedChangeListener { _, isChecked ->
            prefs.preferShizuku = isChecked
        }

        binding.btnRequestShizuku.setOnClickListener {
            if (ShizukuHotspotController.getStatus() == ShizukuHotspotController.Status.NO_PERMISSION) {
                ShizukuHotspotController.requestPermission()
            }
        }

        binding.btnClearLog.setOnClickListener {
            prefs.clearLogs()
            refreshLogView()
        }

        binding.btnResetConfig.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Reset Configuration?")
                .setMessage("This clears your selected car, Hotspot calibration, and preferences so you can set up the app from scratch.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset") { _, _ ->
                    BluetoothMonitorService.stop(this)
                    prefs.resetAll()
                    forceSetupMode = true
                    binding.cardAdvanced.visibility = View.GONE
                    binding.btnToggleAdvanced.text = "Advanced"
                    bindInitialState()
                    refreshAll()
                    refreshLogView()
                    toast("Configuration reset")
                }
                .show()
        }

        // --- Setup View Listeners ---
        binding.btnGrantPermissions.setOnClickListener {
            requestRuntimePermissions()
        }

        binding.btnOpenAccessibility.setOnClickListener {
            showAccessibilityDisclosureAndOpenSettings()
        }

        binding.btnSelectDevice.setOnClickListener {
            if (!hasBluetoothConnectPermission()) {
                requestRuntimePermissions()
                return@setOnClickListener
            }
            showBluetoothDevicePicker()
        }

        binding.btnIgnoreBattery.setOnClickListener {
            openBatteryOptimizationSettings()
        }

        binding.btnRunCalibration.setOnClickListener {
            if (!HotspotAccessibilityService.isServiceRunning()) {
                binding.tvCalibrationStatus.text = "Enable Accessibility Service (Step 2) first"
                binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_error))
                showAccessibilityDisclosureAndOpenSettings()
                return@setOnClickListener
            }
            val name = binding.etButtonName.text?.toString().orEmpty().trim()
            prefs.hotspotButtonName = name
            binding.etButtonName.setText(prefs.hotspotButtonName)
            binding.tvCalibrationStatus.text = "Calibrating '${prefs.hotspotButtonName}'... please wait"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))

            HotspotAccessibilityService.requestCalibration(prefs.hotspotButtonName) { ok, msg ->
                if (ok) {
                    binding.tvCalibrationStatus.text = "Calibrated for '${prefs.hotspotButtonName}'"
                    binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                    // Auto-enable master switch on first successful setup if car & perms are ready
                    if (isCoreSetupComplete() && !prefs.isEnabled) {
                        prefs.isEnabled = true
                        binding.switchMaster.isChecked = true
                        BluetoothMonitorService.start(this)
                    }
                    refreshAll()
                } else {
                    binding.tvCalibrationStatus.text = "Failed: $msg"
                    binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_error))
                }
            }
        }

        binding.btnLearnByTap.setOnClickListener {
            if (!HotspotAccessibilityService.isServiceRunning()) {
                binding.tvCalibrationStatus.text = "Enable Accessibility Service (Step 2) first"
                binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_error))
                showAccessibilityDisclosureAndOpenSettings()
                return@setOnClickListener
            }
            binding.tvCalibrationStatus.text = "Tap your Hotspot tile once in Quick Settings..."
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
            HotspotAccessibilityService.requestLearnByTap { ok, labelOrErr, _, _ ->
                if (ok) {
                    binding.etButtonName.setText(labelOrErr)
                    binding.tvCalibrationStatus.text = "Captured '$labelOrErr' — now tap Calibrate"
                    binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                } else {
                    binding.tvCalibrationStatus.text = "Failed: $labelOrErr"
                    binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_error))
                }
            }
        }

        binding.btnFinishSetup.setOnClickListener {
            forceSetupMode = false
            if (isCoreSetupComplete() && !prefs.isEnabled) {
                prefs.isEnabled = true
                binding.switchMaster.isChecked = true
                BluetoothMonitorService.start(this)
            }
            updateViewMode()
            refreshHealthCard()
        }
    }

    private fun refreshAll() {
        refreshSetupChecklist()
        refreshHomeInfo()
        refreshHealthCard()
        updateViewMode()
    }

    private fun isCoreSetupComplete(): Boolean {
        return hasRequiredRuntimePermissions() &&
            HotspotAccessibilityService.isServiceRunning() &&
            prefs.targetDeviceAddress != null &&
            prefs.isCalibrated
    }

    private fun updateViewMode() {
        val showSetup = forceSetupMode || !isCoreSetupComplete()
        binding.setupViewContainer.visibility = if (showSetup) View.VISIBLE else View.GONE
        binding.homeViewContainer.visibility = if (showSetup) View.GONE else View.VISIBLE
        binding.btnFinishSetup.visibility = if (isCoreSetupComplete()) View.VISIBLE else View.GONE
    }

    private fun refreshSetupChecklist() {
        val permsOk = hasRequiredRuntimePermissions()
        binding.tvStatusPermissions.text = if (permsOk) "Ready" else "Required to detect your car"
        binding.tvStatusPermissions.setTextColor(
            ContextCompat.getColor(this, if (permsOk) R.color.status_ok else R.color.status_warn)
        )
        binding.btnGrantPermissions.visibility = if (permsOk) View.GONE else View.VISIBLE

        val a11yOk = HotspotAccessibilityService.isServiceRunning()
        binding.tvStatusAccessibility.text = if (a11yOk) "Active" else "Tap Open -> Downloaded apps"
        binding.tvStatusAccessibility.setTextColor(
            ContextCompat.getColor(this, if (a11yOk) R.color.status_ok else R.color.status_warn)
        )
        binding.btnOpenAccessibility.visibility = if (a11yOk) View.GONE else View.VISIBLE

        val carName = prefs.targetDeviceName
        val carOk = prefs.targetDeviceAddress != null
        binding.tvSetupCarStatus.text = if (carOk) "$carName" else "Not selected yet"
        binding.tvSetupCarStatus.setTextColor(
            ContextCompat.getColor(this, if (carOk) R.color.status_ok else R.color.status_warn)
        )
        binding.btnSelectDevice.text = if (carOk) "Change" else "Select"

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvStatusBattery.text = if (batteryOk) "Unrestricted (OK)" else "Recommended on Oppo / ColorOS"
        binding.tvStatusBattery.setTextColor(
            ContextCompat.getColor(this, if (batteryOk) R.color.status_ok else R.color.status_warn)
        )
        binding.btnIgnoreBattery.visibility = if (batteryOk) View.GONE else View.VISIBLE

        if (prefs.isCalibrated) {
            binding.tvCalibrationStatus.text = "Calibrated for '${prefs.hotspotButtonName}'"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
        } else {
            binding.tvCalibrationStatus.text = "Not calibrated yet — tap Calibrate once"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
        }

        val completedSteps = listOf(permsOk, a11yOk, carOk, batteryOk, prefs.isCalibrated).count { it }
        binding.tvSetupProgress.text = "$completedSteps of 5 ready"
        binding.tvSetupProgress.setTextColor(
            ContextCompat.getColor(this, if (completedSteps == 5) R.color.status_ok else R.color.accent_primary)
        )
    }

    private fun refreshHomeInfo() {
        binding.tvHomeCarName.text = prefs.targetDeviceName ?: "My Car"
        updateHomeSummary()
        refreshHotspotPill()

        val verName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: ""
        val commitTag = com.carautohotspot.app.BuildConfig.GIT_COMMIT
        val dirtySuffix = if (commitTag.endsWith("-dirty")) " (dirty)" else ""
        binding.tvFooterVersion.text = if (verName.isNotEmpty()) {
            "Car Auto Hotspot • v$verName$dirtySuffix • 100% Local"
        } else {
            "Car Auto Hotspot • 100% Local"
        }

        val shizukuStatus = ShizukuHotspotController.getStatus()
        when (shizukuStatus) {
            ShizukuHotspotController.Status.READY -> {
                binding.tvStatusShizuku.text = "Shizuku: Ready (silent mode)"
                binding.tvStatusShizuku.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                binding.btnRequestShizuku.visibility = View.GONE
            }
            ShizukuHotspotController.Status.NO_PERMISSION -> {
                binding.tvStatusShizuku.text = "Shizuku: Running (needs permission)"
                binding.tvStatusShizuku.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                binding.btnRequestShizuku.visibility = View.VISIBLE
            }
            ShizukuHotspotController.Status.NOT_RUNNING -> {
                binding.tvStatusShizuku.text = "Shizuku: Not running (using Accessibility)"
                binding.tvStatusShizuku.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                binding.btnRequestShizuku.visibility = View.GONE
            }
        }
    }

    private fun refreshHotspotPill(overrideState: Boolean? = null) {
        val hotspotOn = overrideState
            ?: com.carautohotspot.app.hotspot.HotspotStateChecker.isHotspotEnabled(this)
            ?: lastBroadcastHotspotState
        when (hotspotOn) {
            true -> {
                binding.tvLiveHotspotState.text = "● ON"
                binding.tvLiveHotspotState.setBackgroundResource(R.drawable.bg_status_pill_on)
                binding.tvLiveHotspotState.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            }
            false -> {
                binding.tvLiveHotspotState.text = "● OFF"
                binding.tvLiveHotspotState.setBackgroundResource(R.drawable.bg_status_pill)
                binding.tvLiveHotspotState.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            }
            null -> {
                binding.tvLiveHotspotState.text = "● —"
                binding.tvLiveHotspotState.setBackgroundResource(R.drawable.bg_status_pill)
                binding.tvLiveHotspotState.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }
    }

    private fun updateHomeSummary() {
        val offText = if (prefs.autoOffOnDisconnect) {
            if (prefs.disconnectDelaySec == 0) "Auto-off immediately" else "Auto-off after ${prefs.disconnectDelaySec}s"
        } else {
            "Auto-off disabled"
        }
        binding.tvHomeHotspotSummary.text = "Button: ${prefs.hotspotButtonName} • $offText"
    }

    private fun refreshHealthCard() {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btEnabled = btManager?.adapter?.isEnabled == true
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)

        when {
            !hasRequiredRuntimePermissions() -> {
                showHealthWarning(
                    title = "Permissions needed",
                    message = "Bluetooth or Notification permission was revoked. Grant it so the app can detect your car.",
                    fixLabel = "Grant Permissions"
                ) { requestRuntimePermissions() }
            }
            !btEnabled -> {
                showHealthWarning(
                    title = "Bluetooth is turned off",
                    message = "Turn on Bluetooth so your phone can connect to your car and start Hotspot automatically.",
                    fixLabel = "Open Bluetooth Settings"
                ) { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            }
            !HotspotAccessibilityService.isServiceRunning() -> {
                showHealthWarning(
                    title = "Accessibility Service stopped",
                    message = "Android paused the Accessibility Service. Re-enable 'Car Auto Hotspot' under Downloaded apps.",
                    fixLabel = "Re-enable Accessibility"
                ) { showAccessibilityDisclosureAndOpenSettings() }
            }
            prefs.targetDeviceAddress == null -> {
                showHealthWarning(
                    title = "No car selected",
                    message = "Pick your car from paired Bluetooth devices so the app knows when you enter the car.",
                    fixLabel = "Select Car"
                ) { showBluetoothDevicePicker() }
            }
            !prefs.isCalibrated -> {
                showHealthWarning(
                    title = "Hotspot button not calibrated",
                    message = "Run quick calibration once so the app reliably toggles '${prefs.hotspotButtonName}'.",
                    fixLabel = "Calibrate Now"
                ) {
                    forceSetupMode = true
                    updateViewMode()
                }
            }
            !batteryOk -> {
                showHealthWarning(
                    title = "Battery restriction active",
                    message = "Your phone may pause this app in the background. Allow unrestricted battery usage for reliable detection.",
                    fixLabel = "Allow Background Activity"
                ) { openBatteryOptimizationSettings() }
            }
            !prefs.isEnabled -> {
                binding.cardHealth.setCardBackgroundColor(ContextCompat.getColor(this, R.color.bg_card))
                binding.cardHealth.strokeColor = ContextCompat.getColor(this, R.color.border_card)
                binding.ivHealthIcon.setImageResource(R.drawable.ic_info_circle)
                binding.tvHealthTitle.text = "Paused"
                binding.tvHealthTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                binding.tvHealthMessage.text = "Turn on the switch below to resume."
                binding.btnHealthFix.visibility = View.GONE
                currentFixAction = null
            }
            else -> {
                binding.cardHealth.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_ok_bg))
                binding.cardHealth.strokeColor = ContextCompat.getColor(this, R.color.status_ok_border)
                binding.ivHealthIcon.setImageResource(R.drawable.ic_check_circle)
                binding.tvHealthTitle.text = "Ready"
                binding.tvHealthTitle.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                binding.tvHealthMessage.text = "Watching for ${prefs.targetDeviceName}."
                binding.btnHealthFix.visibility = View.GONE
                currentFixAction = null
            }
        }
    }

    private fun showHealthWarning(
        title: String,
        message: String,
        fixLabel: String,
        action: () -> Unit
    ) {
        binding.cardHealth.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_warn_bg))
        binding.cardHealth.strokeColor = ContextCompat.getColor(this, R.color.status_warn_border)
        binding.ivHealthIcon.setImageResource(R.drawable.ic_info_circle)
        binding.tvHealthTitle.text = title
        binding.tvHealthTitle.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
        binding.tvHealthMessage.text = message
        binding.btnHealthFix.text = fixLabel
        binding.btnHealthFix.visibility = View.VISIBLE
        currentFixAction = action
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            toast("Enable Bluetooth first")
            return
        }

        val bonded = adapter.bondedDevices
            ?.sortedBy { (it.name ?: "zzz").lowercase() }
            .orEmpty()

        if (bonded.isEmpty()) {
            toast("No paired Bluetooth devices found")
            return
        }

        val labels = bonded.map { dev ->
            val name = dev.name ?: "Unknown Device"
            "$name\n${dev.address}"
        }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle("Select Your Car")
            .setItems(labels) { _, which ->
                val selected = bonded[which]
                prefs.targetDeviceAddress = selected.address
                prefs.targetDeviceName = selected.name ?: selected.address
                prefs.appendLog("Target car set to ${prefs.targetDeviceName}")
                if (prefs.isEnabled) {
                    val refreshIntent = Intent(this, BluetoothMonitorService::class.java).apply {
                        action = BluetoothMonitorService.ACTION_REFRESH_NOTIFICATION
                    }
                    ContextCompat.startForegroundService(this, refreshIntent)
                }
                refreshAll()
            }
            .show()
    }

    private fun refreshLogView() {
        val logs = prefs.getLogs()
        val relevant = logs.firstOrNull { line ->
            !line.contains("Service connected", ignoreCase = true) &&
                !line.contains("[Boot]", ignoreCase = true)
        }
        binding.tvLastActivity.text = relevant ?: "Waiting for car connection..."
        if (logs.isEmpty()) {
            binding.tvEventLog.text = "No activity yet."
            return
        }

        val colorError = ContextCompat.getColor(this, R.color.status_error)
        val colorWarn = ContextCompat.getColor(this, R.color.status_warn)
        val colorOk = ContextCompat.getColor(this, R.color.status_ok)
        val colorNormal = ContextCompat.getColor(this, R.color.text_secondary)

        val sb = SpannableStringBuilder()
        logs.forEachIndexed { index, line ->
            val start = sb.length
            sb.append(line)
            val end = sb.length

            val lower = line.lowercase()
            val color = when {
                lower.contains("failed") || lower.contains("error") ||
                    lower.contains("not found") || lower.contains("not enabled") ||
                    lower.contains("could not") || lower.contains("did not") ||
                    lower.contains("denied") -> colorError

                lower.contains("cancelled") || lower.contains("superseded") ||
                    lower.contains("queued") || lower.contains("unsupported") ||
                    lower.contains("falling back") || lower.contains("skipping") ||
                    lower.contains("blocked") || lower.contains("retry") ||
                    lower.contains("waiting") || lower.contains("timed out") -> colorWarn

                lower.contains("toggled on") || lower.contains("calibrated") ||
                    lower.contains("granted") || lower.contains("monitoring started") -> colorOk

                else -> colorNormal
            }

            sb.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (index < logs.lastIndex) sb.append("\n")
        }
        binding.tvEventLog.text = sb
    }

    private fun syncDelayChip() {
        val chipId = when (prefs.disconnectDelaySec) {
            0 -> R.id.chipDelay0
            30 -> R.id.chipDelay30
            60 -> R.id.chipDelay60
            else -> R.id.chipDelay15
        }
        binding.chipGroupDelay.check(chipId)
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun hasRequiredRuntimePermissions(): Boolean {
        val btOk = hasBluetoothConnectPermission()
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return btOk && notifOk
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun showAccessibilityDisclosureAndOpenSettings() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_accessibility_disclosure, null)
        val miniQsShade = dialogView.findViewById<View>(R.id.miniQsShade)
        val miniHotspotTile = dialogView.findViewById<View>(R.id.miniHotspotTile)
        val stepRows = listOf<View>(
            dialogView.findViewById(R.id.rowStep1),
            dialogView.findViewById(R.id.rowStep2),
            dialogView.findViewById(R.id.rowStep3),
            dialogView.findViewById(R.id.rowStep4)
        )
        val stepChecks = listOf<View>(
            dialogView.findViewById(R.id.checkStep1),
            dialogView.findViewById(R.id.checkStep2),
            dialogView.findViewById(R.id.checkStep3),
            dialogView.findViewById(R.id.checkStep4)
        )

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .create()

        dialogView.findViewById<View>(R.id.btnDisclosureDecline).setOnClickListener {
            dialog.dismiss()
        }
        dialogView.findViewById<View>(R.id.btnDisclosureAgree).setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        val animHandler = Handler(Looper.getMainLooper())
        var step = 0

        val animRunnable = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) return

                // Highlight active step row and show checkmarks for completed steps
                stepRows.forEachIndexed { idx, row ->
                    row.setBackgroundResource(if (idx == step) R.drawable.bg_step_active else 0)
                }
                stepChecks.forEachIndexed { idx, check ->
                    check.visibility = if (idx < step) View.VISIBLE else View.INVISIBLE
                }

                when (step) {
                    0 -> {
                        // Step 1: Slide Quick Settings shade down
                        miniHotspotTile.setBackgroundResource(R.drawable.bg_qs_tile_off)
                        miniHotspotTile.scaleX = 1f
                        miniHotspotTile.scaleY = 1f
                        miniQsShade.translationY = -120f
                        miniQsShade.alpha = 0f
                        miniQsShade.animate().translationY(0f).alpha(1f).setDuration(420).start()
                    }
                    1 -> {
                        // Step 2: Highlight/pulse the Hotspot tile
                        miniHotspotTile.animate().scaleX(1.18f).scaleY(1.18f).setDuration(300).start()
                    }
                    2 -> {
                        // Step 3: Tap Hotspot ON (turns Electric Blue)
                        miniHotspotTile.setBackgroundResource(R.drawable.bg_qs_tile_on)
                        miniHotspotTile.animate().scaleX(1f).scaleY(1f).setDuration(250).start()
                    }
                    3 -> {
                        // Step 4: Slide Quick Settings shade back up
                        stepChecks[3].visibility = View.VISIBLE
                        miniQsShade.animate().translationY(-120f).alpha(0f).setDuration(420).start()
                    }
                }

                step = (step + 1) % 4
                animHandler.postDelayed(this, 1250L)
            }
        }

        dialog.setOnShowListener {
            animHandler.post(animRunnable)
        }
        dialog.setOnDismissListener {
            animHandler.removeCallbacksAndMessages(null)
        }
        dialog.show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
