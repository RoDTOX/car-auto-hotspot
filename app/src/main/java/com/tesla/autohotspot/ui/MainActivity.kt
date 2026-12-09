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
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshStatuses()
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuHotspotController.SHIZUKU_REQUEST_CODE) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                prefs.appendLog("[Shizuku] Permission ${if (granted) "granted" else "denied"}")
                refreshStatuses()
            }
        }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppPrefs.KEY_EVENT_LOG) {
            runOnUiThread { refreshLogView() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
        refreshStatuses()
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
        updateSelectedDeviceText()
        updateDelayText()
        updateCalibrationStatus()
    }

    private fun setupListeners() {
        binding.switchMaster.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                if (!hasRequiredRuntimePermissions()) {
                    binding.switchMaster.isChecked = false
                    requestRuntimePermissions()
                    toast("Grant Bluetooth & Notification permissions first")
                    return@setOnCheckedChangeListener
                }
                if (prefs.targetDeviceAddress == null) {
                    binding.switchMaster.isChecked = false
                    toast("Select your Tesla Bluetooth device first")
                    showBluetoothDevicePicker()
                    return@setOnCheckedChangeListener
                }
                prefs.isEnabled = true
                BluetoothMonitorService.start(this)
            } else {
                prefs.isEnabled = false
                BluetoothMonitorService.stop(this)
            }
        }

        binding.btnSelectDevice.setOnClickListener {
            if (!hasBluetoothConnectPermission()) {
                requestRuntimePermissions()
                return@setOnClickListener
            }
            showBluetoothDevicePicker()
        }

        binding.switchHybridShizuku.setOnCheckedChangeListener { _, isChecked ->
            prefs.preferShizuku = isChecked
        }

        binding.switchAutoOff.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoOffOnDisconnect = isChecked
        }

        binding.btnChangeDelay.setOnClickListener {
            val options = intArrayOf(0, 5, 15, 30, 60)
            val labels = options.map { if (it == 0) "Instant (0s)" else "${it}s" }.toTypedArray()
            val currentIdx = options.indexOf(prefs.disconnectDelaySec).coerceAtLeast(0)

            MaterialAlertDialogBuilder(this)
                .setTitle("Disconnect Delay (Debounce)")
                .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                    prefs.disconnectDelaySec = options[which]
                    updateDelayText()
                    dialog.dismiss()
                }
                .show()
        }

        binding.btnRunCalibration.setOnClickListener {
            if (!HotspotAccessibilityService.isServiceRunning()) {
                toast("Enable Accessibility Service first")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            val name = binding.etButtonName.text?.toString().orEmpty().trim()
            prefs.hotspotButtonName = name
            binding.etButtonName.setText(prefs.hotspotButtonName)
            toast("Running calibration - do not touch screen...")
            HotspotAccessibilityService.requestCalibration(prefs.hotspotButtonName) { ok, msg ->
                updateCalibrationStatus()
                toast(msg)
            }
        }

        binding.btnLearnByTap.setOnClickListener {
            if (!HotspotAccessibilityService.isServiceRunning()) {
                toast("Enable Accessibility Service first")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            toast("Tap your Hotspot button once in Quick Settings")
            HotspotAccessibilityService.requestLearnByTap { ok, labelOrErr, cx, cy ->
                if (ok) {
                    binding.etButtonName.setText(labelOrErr)
                    toast("Captured '$labelOrErr' at ($cx,$cy). Tap Run Calibration to verify!")
                } else {
                    toast(labelOrErr)
                }
                updateCalibrationStatus()
            }
        }

        binding.btnGrantPermissions.setOnClickListener {
            requestRuntimePermissions()
        }

        binding.btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        binding.btnRequestShizuku.setOnClickListener {
            when (ShizukuHotspotController.getStatus()) {
                ShizukuHotspotController.Status.NOT_RUNNING -> {
                    toast("Shizuku is not running. Accessibility Service will be used.")
                }
                ShizukuHotspotController.Status.NO_PERMISSION -> {
                    ShizukuHotspotController.requestPermission()
                }
                ShizukuHotspotController.Status.READY -> {
                    toast("Shizuku is ready")
                }
            }
        }

        binding.btnIgnoreBattery.setOnClickListener {
            openBatteryOptimizationSettings()
        }

        binding.btnTestOn.setOnClickListener {
            HotspotOrchestrator.setHotspot(this, desiredEnabled = true, reason = "Manual Test ON") { ok, msg ->
                toast(if (ok) "ON: $msg" else "Failed: $msg")
            }
        }

        binding.btnTestOff.setOnClickListener {
            HotspotOrchestrator.setHotspot(this, desiredEnabled = false, reason = "Manual Test OFF") { ok, msg ->
                toast(if (ok) "OFF: $msg" else "Failed: $msg")
            }
        }

        binding.btnClearLog.setOnClickListener {
            prefs.clearLogs()
            refreshLogView()
        }
    }

    @SuppressLint("MissingPermission")
    private fun showBluetoothDevicePicker() {
        val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            toast("Please enable Bluetooth first")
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
            .setTitle("Select Tesla Bluetooth Device")
            .setItems(labels) { _, which ->
                val selected = bonded[which]
                prefs.targetDeviceAddress = selected.address
                prefs.targetDeviceName = selected.name ?: selected.address
                updateSelectedDeviceText()
                prefs.appendLog("Target car set to ${prefs.targetDeviceName} (${selected.address})")
                if (prefs.isEnabled) {
                    val refreshIntent = Intent(this, BluetoothMonitorService::class.java).apply {
                        action = BluetoothMonitorService.ACTION_REFRESH_NOTIFICATION
                    }
                    ContextCompat.startForegroundService(this, refreshIntent)
                }
            }
            .show()
    }

    private fun refreshStatuses() {
        // 1. Runtime permissions
        val permsOk = hasRequiredRuntimePermissions()
        binding.tvStatusPermissions.text =
            if (permsOk) "BT & Notifications: OK" else "BT & Notifications: Missing"
        binding.tvStatusPermissions.setTextColor(
            ContextCompat.getColor(this, if (permsOk) R.color.status_ok else R.color.status_error)
        )
        binding.btnGrantPermissions.isEnabled = !permsOk

        // 2. Accessibility Service
        val a11yOk = HotspotAccessibilityService.isServiceRunning()
        binding.tvStatusAccessibility.text =
            if (a11yOk) "Accessibility Service: Active" else "Accessibility Service: Disabled"
        binding.tvStatusAccessibility.setTextColor(
            ContextCompat.getColor(this, if (a11yOk) R.color.status_ok else R.color.status_error)
        )

        // 3. Shizuku (optional)
        val shizukuStatus = ShizukuHotspotController.getStatus()
        when (shizukuStatus) {
            ShizukuHotspotController.Status.READY -> {
                binding.tvStatusShizuku.text = "Shizuku (Optional): Ready"
                binding.tvStatusShizuku.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
                binding.btnRequestShizuku.isEnabled = false
            }
            ShizukuHotspotController.Status.NO_PERMISSION -> {
                binding.tvStatusShizuku.text = "Shizuku (Optional): Needs permission"
                binding.tvStatusShizuku.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                binding.btnRequestShizuku.isEnabled = true
            }
            ShizukuHotspotController.Status.NOT_RUNNING -> {
                binding.tvStatusShizuku.text = "Shizuku (Optional): Not running (using Accessibility)"
                binding.tvStatusShizuku.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
                binding.btnRequestShizuku.isEnabled = true
            }
        }

        // 4. Battery optimization
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvStatusBattery.text =
            if (ignoringBattery) "Battery Optimization: Unrestricted (OK)"
            else "Battery Optimization: Restricted (ColorOS may kill app)"
        binding.tvStatusBattery.setTextColor(
            ContextCompat.getColor(this, if (ignoringBattery) R.color.status_ok else R.color.status_warn)
        )
        binding.btnIgnoreBattery.isEnabled = !ignoringBattery
        updateCalibrationStatus()
    }

    private fun updateCalibrationStatus() {
        if (prefs.isCalibrated) {
            val mode = if (prefs.calibratedUseGesture) "Gesture tap" else "Accessibility click"
            binding.tvCalibrationStatus.text =
                "Calibration: Done ('${prefs.hotspotButtonName}' via $mode)"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
        } else {
            binding.tvCalibrationStatus.text =
                "Calibration: Not calibrated yet (enter button name & tap Run Calibration)"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
        }
    }

    private fun refreshLogView() {
        val logs = prefs.getLogs()
        binding.tvEventLog.text = if (logs.isEmpty()) "No events yet." else logs.joinToString("\n")
    }

    private fun updateSelectedDeviceText() {
        val name = prefs.targetDeviceName
        val addr = prefs.targetDeviceAddress
        binding.tvSelectedDevice.text = if (name != null && addr != null) {
            "Target car: $name ($addr)"
        } else {
            "Target car: Not selected"
        }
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
