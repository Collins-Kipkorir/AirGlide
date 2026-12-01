package com.example.airglide

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.switchmaterial.SwitchMaterial
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), AirGlideBleManager.BleEventListener {

    private lateinit var tvConnectionStatus: TextView
    private lateinit var statusIndicator: View
    private lateinit var btnConnect: Button
    private lateinit var btnDisconnect: Button
    private lateinit var btnForget: Button
    private lateinit var tvReceivedCommand: TextView
    private lateinit var switchCallHandling: SwitchMaterial
    private lateinit var switchVolumeControl: SwitchMaterial
    private lateinit var switchTiktokScroll: SwitchMaterial
    private lateinit var switchAnnounceCaller: SwitchMaterial
    private lateinit var switchEarbudsOnly: SwitchMaterial
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var btnOpenAccessibility: Button

    // Diagnostic Mode UI
    private lateinit var switchDiagnosticMode: SwitchMaterial
    private lateinit var switchShowAllNotifications: SwitchMaterial
    private lateinit var tvNotificationStatus: TextView
    private lateinit var btnOpenNotificationSettings: Button
    private lateinit var tvDiagnosticEntries: TextView

    // Last Call Diagnostic UI & Build Stamp
    private lateinit var tvLastCallDiagnostic: TextView
    private lateinit var tvBuildStamp: TextView

    // Setup Card UI (Top)
    private lateinit var cardSetup: View
    private lateinit var tvSetupBt: TextView
    private lateinit var btnFixBt: Button
    private lateinit var tvSetupAccessibility: TextView
    private lateinit var btnFixAccessibility: Button
    private lateinit var tvSetupNotification: TextView
    private lateinit var btnFixNotification: Button

    // Permissions & troubleshooting section (Bottom)
    private lateinit var btnShowWelcomeAgain: Button

    private lateinit var bleManager: AirGlideBleManager
    private val prefs by lazy { getSharedPreferences("prefs_airglide", MODE_PRIVATE) }
    private var isUpdatingSwitch = false

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        var allGranted = true
        permissions.entries.forEach { entry ->
            if (!entry.value) {
                allGranted = false
            }
        }
        if (allGranted) {
            startBleScanAction()
        } else {
            Toast.makeText(this, "Bluetooth permissions are required to connect to AirGlide.", Toast.LENGTH_LONG).show()
        }
        updateSetupCardUI()
        updateTroubleshootingUI()
    }

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        isUpdatingSwitch = true
        if (allGranted) {
            prefs.edit().putBoolean("key_call_handling", true).apply()
            switchCallHandling.isChecked = true
            Toast.makeText(this, "Call handling enabled", Toast.LENGTH_SHORT).show()
        } else {
            switchCallHandling.isChecked = false
            prefs.edit().putBoolean("key_call_handling", false).apply()
            Toast.makeText(this, "Call handling permission denied. Switch turned off.", Toast.LENGTH_LONG).show()
        }
        isUpdatingSwitch = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        initViews()
        setupListeners()
        loadSettingsState()

        // Set build stamp at bottom
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        tvBuildStamp.text = "Build: ${dateFormat.format(Date())}"

        bleManager = AirGlideBleManager.getInstance(applicationContext)
        updateConnectionStateUI(AirGlideBleManager.ConnectionState.DISCONNECTED, "Disconnected")

        // Setup notification diagnostic callback
        AirGlideNotificationListenerService.Companion.DiagnosticStore.onEntriesUpdated = { entries ->
            runOnUiThread {
                if (entries.isEmpty()) {
                    tvDiagnosticEntries.text = getString(R.string.diagnostic_waiting)
                } else {
                    tvDiagnosticEntries.text = entries.joinToString("\n\n")
                }
            }
        }

        // Setup last call diagnostic callback
        AirGlideBleManager.Companion.CallDiagnosticStore.onDiagnosticsUpdated = { diagnostics ->
            runOnUiThread {
                if (diagnostics.isEmpty()) {
                    tvLastCallDiagnostic.text = getString(R.string.last_call_diagnostic_empty)
                } else {
                    tvLastCallDiagnostic.text = diagnostics.joinToString("\n\n")
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bleManager.addListener(this)
        updateAccessibilityStatusUI()
        updateNotificationStatusUI()
        updateSetupCardUI()
        updateTroubleshootingUI()

        val currentEntries = AirGlideNotificationListenerService.Companion.DiagnosticStore.getEntries()
        if (currentEntries.isNotEmpty()) {
            tvDiagnosticEntries.text = currentEntries.joinToString("\n\n")
        }

        val currentDiags = AirGlideBleManager.Companion.CallDiagnosticStore.getDiagnostics()
        if (currentDiags.isNotEmpty()) {
            tvLastCallDiagnostic.text = currentDiags.joinToString("\n\n")
        }
    }

    override fun onPause() {
        super.onPause()
        bleManager.removeListener(this)
    }

    private fun initViews() {
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        statusIndicator = findViewById(R.id.statusIndicator)
        btnConnect = findViewById(R.id.btnConnect)
        btnDisconnect = findViewById(R.id.btnDisconnect)
        btnForget = findViewById(R.id.btnForget)
        tvReceivedCommand = findViewById(R.id.tvReceivedCommand)
        switchCallHandling = findViewById(R.id.switchCallHandling)
        switchVolumeControl = findViewById(R.id.switchVolumeControl)
        switchTiktokScroll = findViewById(R.id.switchTiktokScroll)
        switchAnnounceCaller = findViewById(R.id.switchAnnounceCaller)
        switchEarbudsOnly = findViewById(R.id.switchEarbudsOnly)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)

        // Diagnostic Mode UI
        switchDiagnosticMode = findViewById(R.id.switchDiagnosticMode)
        switchShowAllNotifications = findViewById(R.id.switchShowAllNotifications)
        tvNotificationStatus = findViewById(R.id.tvNotificationStatus)
        btnOpenNotificationSettings = findViewById(R.id.btnOpenNotificationSettings)
        tvDiagnosticEntries = findViewById(R.id.tvDiagnosticEntries)

        // Last Call Diagnostic UI & Build Stamp
        tvLastCallDiagnostic = findViewById(R.id.tvLastCallDiagnostic)
        tvBuildStamp = findViewById(R.id.tvBuildStamp)

        // Setup Card UI (Top)
        cardSetup = findViewById(R.id.cardSetup)
        tvSetupBt = findViewById(R.id.tvSetupBt)
        btnFixBt = findViewById(R.id.btnFixBt)
        tvSetupAccessibility = findViewById(R.id.tvSetupAccessibility)
        btnFixAccessibility = findViewById(R.id.btnFixAccessibility)
        tvSetupNotification = findViewById(R.id.tvSetupNotification)
        btnFixNotification = findViewById(R.id.btnFixNotification)

        // Permissions & troubleshooting section (Bottom)
        btnShowWelcomeAgain = findViewById(R.id.btnShowWelcomeAgain)
    }

    private fun loadSettingsState() {
        isUpdatingSwitch = true
        val isCallHandlingSaved = prefs.getBoolean("key_call_handling", false)
        switchCallHandling.isChecked = isCallHandlingSaved

        val isVolumeControlSaved = prefs.getBoolean("key_volume_control", false)
        switchVolumeControl.isChecked = isVolumeControlSaved

        val isTiktokSaved = prefs.getBoolean("key_tiktok_scroll", false)
        switchTiktokScroll.isChecked = isTiktokSaved

        val isAnnounceSaved = prefs.getBoolean("key_announce_caller_name", false)
        switchAnnounceCaller.isChecked = isAnnounceSaved

        val isEarbudsOnlySaved = prefs.getBoolean("key_announce_earbuds_only", true)
        switchEarbudsOnly.isChecked = isEarbudsOnlySaved

        val isDiagnosticSaved = prefs.getBoolean("key_diagnostic_mode", false)
        switchDiagnosticMode.isChecked = isDiagnosticSaved

        val isShowAllSaved = prefs.getBoolean("key_show_all_notifications", false)
        switchShowAllNotifications.isChecked = isShowAllSaved
        isUpdatingSwitch = false
    }

    private fun setupListeners() {
        btnConnect.setOnClickListener {
            if (!bleManager.isBluetoothEnabled()) {
                Toast.makeText(this, "Please enable Bluetooth to connect.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            checkAndRequestPermissions()
        }

        btnDisconnect.setOnClickListener {
            bleManager.disconnect()
        }

        btnForget.setOnClickListener {
            bleManager.forgetDevice()
            Toast.makeText(this, "Device forgotten. Auto-reconnect stopped.", Toast.LENGTH_SHORT).show()
        }

        switchCallHandling.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            if (isChecked) {
                val permissions = arrayOf(
                    Manifest.permission.ANSWER_PHONE_CALLS,
                    Manifest.permission.READ_PHONE_STATE
                )
                val missing = permissions.any {
                    ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing) {
                    isUpdatingSwitch = true
                    buttonView.isChecked = false
                    isUpdatingSwitch = false
                    callPermissionLauncher.launch(permissions)
                } else {
                    prefs.edit().putBoolean("key_call_handling", true).apply()
                    Toast.makeText(this, "Call handling enabled", Toast.LENGTH_SHORT).show()
                }
            } else {
                prefs.edit().putBoolean("key_call_handling", false).apply()
                Toast.makeText(this, "Call handling disabled", Toast.LENGTH_SHORT).show()
            }
        }

        switchVolumeControl.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("key_volume_control", isChecked).apply()
            if (isChecked) {
                Toast.makeText(this, "Volume control enabled", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Volume control disabled", Toast.LENGTH_SHORT).show()
            }
        }

        switchTiktokScroll.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("key_tiktok_scroll", isChecked).apply()
            if (isChecked) {
                if (!isAccessibilityServiceEnabled()) {
                    Toast.makeText(this, "Accessibility service is off. Please enable it below.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Hands-Free Scrolling enabled", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Hands-Free Scrolling disabled", Toast.LENGTH_SHORT).show()
            }
            updateSetupCardUI()
            updateTroubleshootingUI()
        }

        switchAnnounceCaller.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("key_announce_caller_name", isChecked).apply()
            if (isChecked) {
                Toast.makeText(this, "Caller name announcement enabled", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Caller name announcement disabled", Toast.LENGTH_SHORT).show()
            }
        }

        switchEarbudsOnly.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("key_announce_earbuds_only", isChecked).apply()
        }

        switchDiagnosticMode.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("key_diagnostic_mode", isChecked).apply()
            if (isChecked) {
                if (!isNotificationListenerEnabled()) {
                    Toast.makeText(this, "Notification access is off. Please enable it below.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Diagnostic mode enabled", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Diagnostic mode disabled", Toast.LENGTH_SHORT).show()
            }
        }

        switchShowAllNotifications.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingSwitch) return@setOnCheckedChangeListener
            prefs.edit().putBoolean("key_show_all_notifications", isChecked).apply()
            if (isChecked) {
                Toast.makeText(this, "Show all notifications enabled", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Show all notifications disabled", Toast.LENGTH_SHORT).show()
            }
        }

        btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open accessibility settings", Toast.LENGTH_SHORT).show()
            }
        }

        btnOpenNotificationSettings.setOnClickListener {
            openNotificationSettingsSafe()
        }

        // Setup Card Fix buttons
        btnFixBt.setOnClickListener {
            checkAndRequestPermissions()
        }
        btnFixAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open accessibility settings", Toast.LENGTH_SHORT).show()
            }
        }
        btnFixNotification.setOnClickListener {
            openNotificationSettingsSafe()
        }

        // Show welcome screen again button
        btnShowWelcomeAgain.setOnClickListener {
            prefs.edit().putBoolean("key_first_run_shown", false).apply()
            findViewById<View>(R.id.layoutFirstRunOverlay).visibility = View.VISIBLE
        }
    }

    private fun openNotificationSettingsSafe() {
        try {
            val opened = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                        data = android.net.Uri.fromParts("package", packageName, null)
                    }
                    startActivity(intent)
                    true
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
            if (!opened) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        } catch (_: Exception) {
            Toast.makeText(this, "Could not open notification settings", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponentName = ComponentName(this, AirGlideAccessibilityService::class.java)
        val enabledServicesSetting = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false

        val colonSplitter = TextUtils.SimpleStringSplitter(':')
        colonSplitter.setString(enabledServicesSetting)
        while (colonSplitter.hasNext()) {
            val componentNameString = colonSplitter.next()
            val enabledComponent = ComponentName.unflattenFromString(componentNameString)
            if (enabledComponent != null && enabledComponent == expectedComponentName) {
                return true
            }
        }
        return false
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabledListeners = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val componentName = ComponentName(this, AirGlideNotificationListenerService::class.java)
        return enabledListeners.contains(componentName.flattenToString())
    }

    private fun hasBluetoothPermissions(): Boolean {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun updateSetupCardUI() {
        val hasBt = hasBluetoothPermissions()
        val hasAccessibility = isAccessibilityServiceEnabled()
        val hasNotification = isNotificationListenerEnabled()

        if (hasBt && hasAccessibility && hasNotification) {
            cardSetup.visibility = View.GONE
        } else {
            cardSetup.visibility = View.VISIBLE
            findViewById<View>(R.id.layoutSetupBt).visibility = if (hasBt) View.GONE else View.VISIBLE
            findViewById<View>(R.id.layoutSetupAccessibility).visibility = if (hasAccessibility) View.GONE else View.VISIBLE
            findViewById<View>(R.id.layoutSetupNotification).visibility = if (hasNotification) View.GONE else View.VISIBLE
        }
    }

    private fun updateTroubleshootingUI() {
        // First-run overlay
        val isFirstRunShown = prefs.getBoolean("key_first_run_shown", false)
        val layoutFirstRunOverlay = findViewById<View>(R.id.layoutFirstRunOverlay)
        if (!isFirstRunShown) {
            layoutFirstRunOverlay.visibility = View.VISIBLE
        } else {
            layoutFirstRunOverlay.visibility = View.GONE
        }
        findViewById<Button>(R.id.btnFirstRunContinue).setOnClickListener {
            prefs.edit().putBoolean("key_first_run_shown", true).apply()
            layoutFirstRunOverlay.visibility = View.GONE
        }

        // Troubleshooting timestamps
        findViewById<TextView>(R.id.tvTroubleProcessStart).text = "Process started: ${AirGlideStatusStore.formatTime(AirGlideStatusStore.processStartTime)}"
        val lastDiscText = if (AirGlideStatusStore.lastDisconnectTime == 0L) "None" else "${AirGlideStatusStore.formatTime(AirGlideStatusStore.lastDisconnectTime)} (${AirGlideStatusStore.lastDisconnectReason})"
        findViewById<TextView>(R.id.tvTroubleLastDisconnect).text = "Last disconnect: $lastDiscText"
        findViewById<TextView>(R.id.tvTroubleAccessSince).text = "Accessibility service connected since: ${AirGlideStatusStore.formatTime(AirGlideStatusStore.accessibilityConnectedTime)}"
        findViewById<TextView>(R.id.tvTroubleNotifSince).text = "Notification listener connected since: ${AirGlideStatusStore.formatTime(AirGlideStatusStore.notificationConnectedTime)}"

        // 1. Accessibility Service row
        val tvTroubleAccessibilityStatus = findViewById<TextView>(R.id.tvTroubleAccessibilityStatus)
        val tvTroubleAccessibilityHint = findViewById<TextView>(R.id.tvTroubleAccessibilityHint)
        val btnTroubleAccessibility = findViewById<Button>(R.id.btnTroubleAccessibility)

        val isAccessEnabled = isAccessibilityServiceEnabled()
        val isAccessConnected = AirGlideAccessibilityService.instance != null
        if (!isAccessEnabled) {
            tvTroubleAccessibilityStatus.text = "Status: off"
            tvTroubleAccessibilityHint.visibility = View.GONE
        } else if (!isAccessConnected) {
            tvTroubleAccessibilityStatus.text = "Status: on but not connected"
            tvTroubleAccessibilityHint.text = "Switch AirGlide off and on on that page"
            tvTroubleAccessibilityHint.visibility = View.VISIBLE
        } else {
            tvTroubleAccessibilityStatus.text = "Status: connected"
            tvTroubleAccessibilityHint.visibility = View.GONE
        }
        btnTroubleAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open accessibility settings", Toast.LENGTH_SHORT).show()
            }
        }

        // 2. Notification Access row
        val tvTroubleNotificationStatus = findViewById<TextView>(R.id.tvTroubleNotificationStatus)
        val tvTroubleNotificationHint = findViewById<TextView>(R.id.tvTroubleNotificationHint)
        val btnTroubleNotification = findViewById<Button>(R.id.btnTroubleNotification)

        val isNotifEnabled = isNotificationListenerEnabled()
        val isNotifConnected = AirGlideNotificationListenerService.instance != null
        if (!isNotifEnabled) {
            tvTroubleNotificationStatus.text = "Status: Not listening"
            tvTroubleNotificationHint.visibility = View.GONE
        } else if (!isNotifConnected) {
            tvTroubleNotificationStatus.text = "Status: on but not listening"
            tvTroubleNotificationHint.text = "Switch AirGlide off and on on that page"
            tvTroubleNotificationHint.visibility = View.VISIBLE
            AirGlideNotificationListenerService.requestRebindService(this)
        } else {
            tvTroubleNotificationStatus.text = "Status: Listening"
            tvTroubleNotificationHint.visibility = View.GONE
        }
        btnTroubleNotification.setOnClickListener {
            openNotificationSettingsSafe()
        }

        // 3. Bluetooth Permission row
        val tvTroubleBtStatus = findViewById<TextView>(R.id.tvTroubleBtStatus)
        val btnTroubleBt = findViewById<Button>(R.id.btnTroubleBt)
        if (hasBluetoothPermissions()) {
            tvTroubleBtStatus.text = "Status: Granted"
            btnTroubleBt.text = "Check"
        } else {
            tvTroubleBtStatus.text = "Status: Missing"
            btnTroubleBt.text = "Grant Permission"
        }
        btnTroubleBt.setOnClickListener {
            checkAndRequestPermissions()
        }

        // 4. Keep Running (App details settings) row
        val btnTroubleAppDetails = findViewById<Button>(R.id.btnTroubleAppDetails)
        btnTroubleAppDetails.setOnClickListener {
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.fromParts("package", packageName, null)
                }
                startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open app settings", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateAccessibilityStatusUI() {
        val enabled = isAccessibilityServiceEnabled()
        if (enabled) {
            tvAccessibilityStatus.text = getString(R.string.accessibility_status_on)
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
            btnOpenAccessibility.visibility = View.GONE
        } else {
            tvAccessibilityStatus.text = getString(R.string.accessibility_status_off)
            tvAccessibilityStatus.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
            btnOpenAccessibility.visibility = View.VISIBLE
        }
    }

    private fun updateNotificationStatusUI() {
        val enabled = isNotificationListenerEnabled()
        if (enabled) {
            tvNotificationStatus.text = getString(R.string.notification_status_on)
            tvNotificationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
            btnOpenNotificationSettings.visibility = View.GONE
        } else {
            tvNotificationStatus.text = getString(R.string.notification_status_off)
            tvNotificationStatus.setTextColor(ContextCompat.getColor(this, R.color.status_disconnected))
            btnOpenNotificationSettings.visibility = View.VISIBLE
        }
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missing = permissions.any {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing) {
            bluetoothPermissionLauncher.launch(permissions.toTypedArray())
        } else {
            startBleScanAction()
            Toast.makeText(this, "Bluetooth permissions are already granted.", Toast.LENGTH_SHORT).show()
        }
        updateSetupCardUI()
        updateTroubleshootingUI()
    }

    private fun startBleScanAction() {
        bleManager.startScan()
    }

    override fun onConnectionStateChanged(state: AirGlideBleManager.ConnectionState, message: String) {
        updateConnectionStateUI(state, message)
    }

    override fun onCommandReceived(commandName: String, rawByte: Byte) {
        val displayStr = "Command received: \"$commandName\" (byte: '$rawByte' / 0x%02X)".format(rawByte)
        tvReceivedCommand.text = displayStr
        Toast.makeText(this, "AirGlide: $commandName", Toast.LENGTH_SHORT).show()
    }

    private fun updateConnectionStateUI(state: AirGlideBleManager.ConnectionState, message: String) {
        tvConnectionStatus.text = message
        when (state) {
            AirGlideBleManager.ConnectionState.DISCONNECTED -> {
                statusIndicator.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_disconnected)
                btnConnect.isEnabled = true
                btnConnect.text = getString(R.string.btn_scan_connect)
                btnDisconnect.isEnabled = false
            }
            AirGlideBleManager.ConnectionState.SCANNING -> {
                statusIndicator.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_scanning)
                btnConnect.isEnabled = false
                btnConnect.text = "Scanning…"
                btnDisconnect.isEnabled = true
            }
            AirGlideBleManager.ConnectionState.CONNECTING -> {
                statusIndicator.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_scanning)
                btnConnect.isEnabled = false
                btnConnect.text = message
                btnDisconnect.isEnabled = true
            }
            AirGlideBleManager.ConnectionState.CONNECTED -> {
                statusIndicator.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_connected)
                btnConnect.isEnabled = false
                btnConnect.text = "Connected"
                btnDisconnect.isEnabled = true
                tvReceivedCommand.text = "Connected to AirGlide. Waiting for gestures..."
            }
            AirGlideBleManager.ConnectionState.ERROR -> {
                statusIndicator.backgroundTintList = ContextCompat.getColorStateList(this, R.color.status_disconnected)
                btnConnect.isEnabled = true
                btnConnect.text = getString(R.string.btn_scan_connect)
                btnDisconnect.isEnabled = false
            }
        }
    }
}
