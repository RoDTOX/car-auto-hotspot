package com.tesla.autohotspot.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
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
import com.tesla.autohotspot.R
import com.tesla.autohotspot.bluetooth.BluetoothMonitorService
import com.tesla.autohotspot.data.AppPrefs
import com.tesla.autohotspot.databinding.ActivityMainBinding
import com.tesla.autohotspot.hotspot.HotspotAccessibilityService
import com.tesla.autohotspot.hotspot.HotspotOrchestrator
import com.tesla.autohotspot.hotspot.ShizukuHotspotController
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

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppPrefs.KEY_EVENT_LOG) {
            runOnUiThread { refreshLogView() }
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
        refreshAll()
        refreshLogView()
    }

    override fun onPause() {
        prefs.unregisterListener(prefsListener)
        super.onPause()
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
        updateDelayText()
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
            updateHeroBadge()
        }

        binding.switchAutoOff.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoOffOnDisconnect = isChecked
            updateHomeSummary()
        }

        binding.btnChangeDelay.setOnClickListener {
            val options = intArrayOf(0, 5, 15, 30, 60)
            val labels = options.map { if (it == 0) "Instant (0s)" else "${it}s" }.toTypedArray()
            val currentIdx = options.indexOf(prefs.disconnectDelaySec).coerceAtLeast(0)

            MaterialAlertDialogBuilder(this)
                .setTitle("Disconnect Delay")
                .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                    prefs.disconnectDelaySec = options[which]
                    updateDelayText()
                    updateHomeSummary()
                    dialog.dismiss()
                }
                .show()
        }

        binding.btnRecheckHealth.setOnClickListener {
            refreshAll()
            toast("System check complete")
        }

        binding.btnHealthFix.setOnClickListener {
            currentFixAction?.invoke()
        }

        binding.btnTestOn.setOnClickListener {
            if (!prefs.isCalibrated) {
                toast("Calibrate your Hotspot button first")
                forceSetupMode = true
                updateViewMode()
                return@setOnClickListener
            }
            HotspotOrchestrator.setHotspot(this, desiredEnabled = true, reason = "Manual Test ON") { ok, msg ->
                if (!ok) toast(msg)
            }
        }

        binding.btnTestOff.setOnClickListener {
            if (!prefs.isCalibrated) {
                toast("Calibrate your Hotspot button first")
                forceSetupMode = true
                updateViewMode()
                return@setOnClickListener
            }
            HotspotOrchestrator.setHotspot(this, desiredEnabled = false, reason = "Manual Test OFF") { ok, msg ->
                if (!ok) toast(msg)
            }
        }

        binding.btnOpenSetup.setOnClickListener {
            forceSetupMode = true
            updateViewMode()
        }

        binding.btnToggleAdvanced.setOnClickListener {
            val showing = binding.cardAdvanced.visibility == View.VISIBLE
            binding.cardAdvanced.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnToggleAdvanced.text = if (showing) "Advanced" else "Hide Advanced"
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

        // --- Setup View Listeners ---
        binding.btnGrantPermissions.setOnClickListener {
            requestRuntimePermissions()
        }

        binding.btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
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
        updateHeroBadge()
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
        binding.tvStatusPermissions.text = if (permsOk) "Ready" else "Required to detect Tesla"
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
        binding.tvHomeCarName.text = prefs.targetDeviceName ?: "Tesla"
        updateHomeSummary()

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
                    message = "Bluetooth or Notification permission was revoked. Grant it so the app can detect your Tesla.",
                    fixLabel = "Grant Permissions"
                ) { requestRuntimePermissions() }
            }
            !btEnabled -> {
                showHealthWarning(
                    title = "Bluetooth is turned off",
                    message = "Turn on Bluetooth so your phone can connect to your Tesla and start Hotspot automatically.",
                    fixLabel = "Open Bluetooth Settings"
                ) { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            }
            !HotspotAccessibilityService.isServiceRunning() -> {
                showHealthWarning(
                    title = "Accessibility Service stopped",
                    message = "Android paused the Accessibility Service. Re-enable 'Tesla Auto Hotspot' under Downloaded apps.",
                    fixLabel = "Re-enable Accessibility"
                ) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
            prefs.targetDeviceAddress == null -> {
                showHealthWarning(
                    title = "No Tesla selected",
                    message = "Pick your Tesla from paired Bluetooth devices so the app knows when you enter the car.",
                    fixLabel = "Select Tesla"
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
                binding.tvHealthTitle.text = "Automation is paused"
                binding.tvHealthTitle.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
                binding.tvHealthMessage.text = "Everything is configured. Turn on the switch below to resume automatic Hotspot."
                binding.btnHealthFix.visibility = View.GONE
                currentFixAction = null
            }
            else -> {
                binding.cardHealth.setCardBackgroundColor(ContextCompat.getColor(this, R.color.status_ok_bg))
                binding.cardHealth.strokeColor = ContextCompat.getColor(this, R.color.status_ok_border)
                binding.ivHealthIcon.setImageResource(R.drawable.ic_check_circle)
                binding.tvHealthTitle.text = "Everything is ready"
                binding.tvHealthTitle.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                binding.tvHealthMessage.text =
                    "Monitoring ${prefs.targetDeviceName}. Hotspot turns ON when you enter your Tesla."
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

    private fun updateHeroBadge() {
        val showSetup = forceSetupMode || !isCoreSetupComplete()
        when {
            showSetup -> {
                binding.tvHeroBadge.text = "SETUP"
                binding.tvHeroBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_primary_text))
            }
            prefs.isEnabled -> {
                binding.tvHeroBadge.text = "ACTIVE"
                binding.tvHeroBadge.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            }
            else -> {
                binding.tvHeroBadge.text = "PAUSED"
                binding.tvHeroBadge.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }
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
            ?.sortedByDescending { (it.name ?: "").contains("tesla", ignoreCase = true) }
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
            .setTitle("Select Your Tesla")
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
        binding.tvEventLog.text = if (logs.isEmpty()) "No activity yet." else logs.joinToString("\n")
    }

    private fun updateDelayText() {
        val sec = prefs.disconnectDelaySec
        binding.tvDisconnectDelay.text =
            if (sec == 0) "Disconnect delay: Instant (0s)" else "Disconnect delay: ${sec}s"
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

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
