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
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Apply Android 15/16 system bar insets so content never overlaps the top status bar or nav bar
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
        updateHeroBadge()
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
                    toast("Allow Bluetooth & Notification permissions first")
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
            updateHeroBadge()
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
                .setTitle("Disconnect Delay")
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
            binding.tvCalibrationStatus.text = "Calibrating '${prefs.hotspotButtonName}'... please wait"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))

            HotspotAccessibilityService.requestCalibration(prefs.hotspotButtonName) { ok, msg ->
                if (ok) {
                    updateCalibrationStatus()
                } else {
                    binding.tvCalibrationStatus.text = "Calibration failed: $msg"
                    binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_error))
                }
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(if (ok) "Calibration Successful" else "Calibration Failed")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }

        binding.btnLearnByTap.setOnClickListener {
            if (!HotspotAccessibilityService.isServiceRunning()) {
                toast("Enable Accessibility Service first")
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            toast("Tap your Hotspot tile once in Quick Settings")
            HotspotAccessibilityService.requestLearnByTap { ok, labelOrErr, _, _ ->
                if (ok) {
                    binding.etButtonName.setText(labelOrErr)
                }
                updateCalibrationStatus()
                if (!isFinishing && !isDestroyed) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(if (ok) "Button Captured" else "Could Not Capture Button")
                        .setMessage(
                            if (ok) "Detected button '$labelOrErr'. Tap Calibrate now to verify automatic ON/OFF."
                            else labelOrErr
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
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
                toast(if (ok) msg else "Failed: $msg")
            }
        }

        binding.btnTestOff.setOnClickListener {
            HotspotOrchestrator.setHotspot(this, desiredEnabled = false, reason = "Manual Test OFF") { ok, msg ->
                toast(if (ok) msg else "Failed: $msg")
            }
        }

        binding.rowAdvancedHeader.setOnClickListener {
            val isVisible = binding.advancedContainer.visibility == View.VISIBLE
            binding.advancedContainer.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.tvAdvancedToggle.text = if (isVisible) "Show" else "Hide"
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
                updateSelectedDeviceText()
                prefs.appendLog("Target car set to ${prefs.targetDeviceName}")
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
        updateHeroBadge()

        val permsOk = hasRequiredRuntimePermissions()
        binding.tvStatusPermissions.text = if (permsOk) "Ready" else "Required for Tesla detection"
        binding.tvStatusPermissions.setTextColor(
            ContextCompat.getColor(this, if (permsOk) R.color.status_ok else R.color.status_warn)
        )
        binding.btnGrantPermissions.visibility = if (permsOk) View.GONE else View.VISIBLE

        val a11yOk = HotspotAccessibilityService.isServiceRunning()
        binding.tvStatusAccessibility.text = if (a11yOk) "Active" else "Tap Open -> Downloaded apps"
        binding.tvStatusAccessibility.setTextColor(
            ContextCompat.getColor(this, if (a11yOk) R.color.status_ok else R.color.status_warn)
        )
        binding.btnOpenAccessibility.text = if (a11yOk) "Settings" else "Open"

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvStatusBattery.text =
            if (ignoringBattery) "Unrestricted (Recommended)" else "Tap Allow so OS keeps app running"
        binding.tvStatusBattery.setTextColor(
            ContextCompat.getColor(this, if (ignoringBattery) R.color.status_ok else R.color.status_warn)
        )
        binding.btnIgnoreBattery.visibility = if (ignoringBattery) View.GONE else View.VISIBLE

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

        updateCalibrationStatus()
    }

    private fun updateHeroBadge() {
        val active = prefs.isEnabled
        binding.tvHeroBadge.text = if (active) "ACTIVE" else "PAUSED"
        binding.tvHeroBadge.setTextColor(
            ContextCompat.getColor(this, if (active) R.color.status_ok else R.color.text_secondary)
        )
    }

    private fun updateCalibrationStatus() {
        if (prefs.isCalibrated) {
            binding.tvCalibrationStatus.text = "Calibrated for '${prefs.hotspotButtonName}'"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
        } else {
            binding.tvCalibrationStatus.text = "Not calibrated yet — tap Calibrate once"
            binding.tvCalibrationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
        }
    }

    private fun refreshLogView() {
        val logs = prefs.getLogs()
        binding.tvEventLog.text = if (logs.isEmpty()) "No activity yet." else logs.joinToString("\n")
    }

    private fun updateSelectedDeviceText() {
        val name = prefs.targetDeviceName
        binding.tvSelectedDevice.text = name ?: "No Tesla selected yet"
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
