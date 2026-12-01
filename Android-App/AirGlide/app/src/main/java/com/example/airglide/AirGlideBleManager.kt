package com.example.airglide

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.UUID

@SuppressLint("MissingPermission")
class AirGlideBleManager private constructor(private val context: Context) {

    interface BleEventListener {
        fun onConnectionStateChanged(state: ConnectionState, message: String)
        fun onCommandReceived(commandName: String, rawByte: Byte)
    }

    interface ForegroundServiceListener {
        fun onStatusChanged(statusText: String)
    }

    enum class ConnectionState {
        DISCONNECTED, SCANNING, CONNECTING, CONNECTED, ERROR
    }

    companion object {
        private const val TAG = "AirGlideBle"
        val SERVICE_UUID: UUID = UUID.fromString("6e4a1d10-7c3b-4f6a-9a21-3d5e8b9c0a11")
        val CHARACTERISTIC_UUID: UUID = UUID.fromString("6e4a1d11-7c3b-4f6a-9a21-3d5e8b9c0a11")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val SCAN_TIMEOUT_MS = 10000L

        @SuppressLint("StaticFieldLeak")
        private var INSTANCE: AirGlideBleManager? = null

        fun getInstance(context: Context): AirGlideBleManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AirGlideBleManager(context.applicationContext).also { INSTANCE = it }
            }
        }

        object CallDiagnosticStore {
            private val diagnostics = mutableListOf<String>()
            var onDiagnosticsUpdated: ((List<String>) -> Unit)? = null

            fun addDiagnostic(msg: String) {
                Log.d("AirGlideCall", msg)
                diagnostics.add(0, msg)
                if (diagnostics.size > 3) {
                    diagnostics.removeAt(diagnostics.size - 1)
                }
                onDiagnosticsUpdated?.invoke(diagnostics.toList())
            }

            fun getDiagnostics(): List<String> = diagnostics.toList()
        }
    }

    private val bluetoothManager: BluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager.adapter
    private var bluetoothGatt: BluetoothGatt? = null
    private var isScanning = false
    private val handler = Handler(Looper.getMainLooper())
    private val retryHandler = Handler(Looper.getMainLooper())
    private val connectingTimeoutHandler = Handler(Looper.getMainLooper())
    private var retryAttempt = 0
    private var isForgetPressed = false

    private val listeners = mutableListOf<BleEventListener>()
    private var serviceListener: ForegroundServiceListener? = null

    fun addListener(listener: BleEventListener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: BleEventListener) {
        listeners.remove(listener)
    }

    fun setServiceListener(listener: ForegroundServiceListener) {
        serviceListener = listener
    }

    private fun notifyStateChanged(state: ConnectionState, message: String) {
        Log.d(TAG, "Connection state changed: $state, message: $message")
        handler.post {
            for (l in listeners) {
                l.onConnectionStateChanged(state, message)
            }
            serviceListener?.onStatusChanged(message)
        }
    }

    private fun notifyCommand(commandName: String, rawByte: Byte) {
        handler.post {
            for (l in listeners) {
                l.onCommandReceived(commandName, rawByte)
            }
        }
    }

    private val prefs = context.getSharedPreferences("prefs_airglide", Context.MODE_PRIVATE)
    private val scanTimeoutRunnable = Runnable { stopScanInternal() }

    private val connectingTimeoutRunnable = Runnable {
        Log.w(TAG, "Connection attempt timed out after 15s. Closing GATT and retrying.")
        AirGlideStatusStore.lastDisconnectTime = System.currentTimeMillis()
        AirGlideStatusStore.lastDisconnectReason = "TIMEOUT_15S"
        bluetoothGatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {}
        }
        bluetoothGatt = null
        notifyStateChanged(ConnectionState.CONNECTING, "Retry in 2 s")
        handler.postDelayed({
            startAutoReconnect()
        }, 2000L)
    }

    private fun startConnectingTimeoutCheck() {
        connectingTimeoutHandler.removeCallbacks(connectingTimeoutRunnable)
        connectingTimeoutHandler.postDelayed(connectingTimeoutRunnable, 15000L)
    }

    private fun cancelConnectingTimeoutCheck() {
        connectingTimeoutHandler.removeCallbacks(connectingTimeoutRunnable)
    }

    init {
        // Register BroadcastReceiver for Bluetooth state, bond state, and ACL connection changes
        try {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    val action = intent.action
                    Log.d(TAG, "Bluetooth event received: $action")
                    val savedAddress = prefs.getString("key_saved_ble_address", null)
                    if (!savedAddress.isNullOrEmpty() && !isForgetPressed) {
                        handler.postDelayed({
                            if (bluetoothGatt == null && bluetoothAdapter?.isEnabled == true) {
                                Log.d(TAG, "Restarting connection attempt after broadcast event: $action")
                                startAutoReconnect()
                            }
                        }, 3000L)
                    }
                }
            }, filter)
        } catch (e: Exception) {
            Log.e(TAG, "Error registering broadcast receiver", e)
        }

        // Startup auto-connect if saved address exists
        val savedAddress = prefs.getString("key_saved_ble_address", null)
        if (!savedAddress.isNullOrEmpty()) {
            handler.postDelayed({
                if (bluetoothAdapter?.isEnabled == true) {
                    startAutoReconnect()
                    startForegroundServiceSafe()
                }
            }, 1500L)
        }
    }

    private fun startForegroundServiceSafe() {
        try {
            val intent = Intent(context, AirGlideForegroundService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error starting foreground service", e)
        }
    }

    private fun stopForegroundServiceSafe() {
        try {
            val intent = Intent(context, AirGlideForegroundService::class.java).apply {
                action = "ACTION_STOP"
            }
            context.startService(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping foreground service", e)
        }
    }

    fun isBluetoothEnabled(): Boolean {
        return bluetoothAdapter?.isEnabled == true
    }

    fun forgetDevice() {
        isForgetPressed = true
        prefs.edit().remove("key_saved_ble_address").apply()
        stopScanInternal()
        cancelConnectingTimeoutCheck()
        disconnect()
        retryHandler.removeCallbacksAndMessages(null)
        stopForegroundServiceSafe()
        notifyStateChanged(ConnectionState.DISCONNECTED, "Disconnected")
    }

    fun connectSavedOrScan() {
        isForgetPressed = false
        val savedAddress = prefs.getString("key_saved_ble_address", null)
        if (!savedAddress.isNullOrEmpty()) {
            startAutoReconnect()
            startForegroundServiceSafe()
        } else {
            startScan()
        }
    }

    private fun startAutoReconnect() {
        if (isForgetPressed) return
        val savedAddress = prefs.getString("key_saved_ble_address", null)
        if (savedAddress.isNullOrEmpty()) {
            startScan()
            return
        }

        notifyStateChanged(ConnectionState.CONNECTING, "AirGlide waiting for device")
        connectToAddress(savedAddress)
    }

    private fun connectToAddress(address: String) {
        val adapter = bluetoothAdapter ?: return
        try {
            bluetoothGatt?.let {
                try {
                    it.disconnect()
                    it.close()
                } catch (_: Exception) {}
            }
            bluetoothGatt = null

            val device = adapter.getRemoteDevice(address)
            Log.d(TAG, "Connecting to remembered address $address with autoConnect=true")
            bluetoothGatt = device.connectGatt(context, true, gattCallback, BluetoothDevice.TRANSPORT_LE)
            startConnectingTimeoutCheck()
        } catch (e: Exception) {
            Log.e(TAG, "Error connecting to saved address $address", e)
            AirGlideStatusStore.lastDisconnectTime = System.currentTimeMillis()
            AirGlideStatusStore.lastDisconnectReason = "CONNECT_EXCEPTION_${e.localizedMessage}"
            scheduleRetry()
        }
    }

    private fun scheduleRetry() {
        if (isForgetPressed) return
        val savedAddress = prefs.getString("key_saved_ble_address", null)
        if (savedAddress.isNullOrEmpty()) {
            startScan()
            return
        }

        retryAttempt++
        val delaySec = when (retryAttempt) {
            1 -> 3L
            2 -> 5L
            3 -> 10L
            else -> 30L
        }
        Log.d(TAG, "Scheduling BLE reconnect retry in ${delaySec}s (attempt $retryAttempt)")
        notifyStateChanged(ConnectionState.CONNECTING, "Retry in $delaySec s")

        retryHandler.postDelayed({
            if (!isForgetPressed && (bluetoothGatt == null)) {
                startAutoReconnect()
            }
        }, delaySec * 1000L)
    }

    fun startScan() {
        isForgetPressed = false
        val adapter = bluetoothAdapter
        if (adapter == null || !adapter.isEnabled) {
            notifyStateChanged(ConnectionState.ERROR, "Bluetooth is disabled.")
            return
        }

        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            notifyStateChanged(ConnectionState.ERROR, "BLE Scanner not available.")
            return
        }

        if (isScanning) return

        isScanning = true
        notifyStateChanged(ConnectionState.SCANNING, "Scanning for AirGlide…")

        val scanFilter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            scanner.startScan(listOf(scanFilter), scanSettings, scanCallback)
            handler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS)
        } catch (e: Exception) {
            isScanning = false
            Log.e(TAG, "Error starting BLE scan", e)
            notifyStateChanged(ConnectionState.ERROR, "Failed to start scan: ${e.localizedMessage}")
        }
    }

    fun stopScan() {
        stopScanInternal()
    }

    private fun stopScanInternal() {
        if (!isScanning) return
        isScanning = false
        handler.removeCallbacks(scanTimeoutRunnable)
        try {
            bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping BLE scan", e)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val deviceName = device.name ?: result.scanRecord?.deviceName ?: "Unknown"
            Log.d(TAG, "Found device via scan: $deviceName (${device.address})")

            stopScanInternal()
            retryHandler.removeCallbacksAndMessages(null)
            cancelConnectingTimeoutCheck()
            notifyStateChanged(ConnectionState.CONNECTING, "Connecting to AirGlide…")
            connectToDevice(device)
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
            handler.removeCallbacks(scanTimeoutRunnable)
            Log.e(TAG, "Scan failed with error code: $errorCode")
            notifyStateChanged(ConnectionState.ERROR, "Scan failed (Error $errorCode)")
        }
    }

    private fun connectToDevice(device: BluetoothDevice) {
        try {
            bluetoothGatt?.let {
                try {
                    it.disconnect()
                    it.close()
                } catch (_: Exception) {}
            }
            bluetoothGatt = null

            Log.d(TAG, "Connecting to scanned device ${device.address}")
            bluetoothGatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            startConnectingTimeoutCheck()
        } catch (e: Exception) {
            Log.e(TAG, "Error connecting to device", e)
            AirGlideStatusStore.lastDisconnectTime = System.currentTimeMillis()
            AirGlideStatusStore.lastDisconnectReason = "CONNECT_DEVICE_EXCEPTION_${e.localizedMessage}"
            scheduleRetry()
        }
    }

    fun disconnect() {
        isForgetPressed = true
        stopScanInternal()
        retryHandler.removeCallbacksAndMessages(null)
        cancelConnectingTimeoutCheck()
        bluetoothGatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {}
        }
        bluetoothGatt = null
        AirGlideStatusStore.lastDisconnectTime = System.currentTimeMillis()
        AirGlideStatusStore.lastDisconnectReason = "MANUAL_DISCONNECT"
        stopForegroundServiceSafe()
        notifyStateChanged(ConnectionState.DISCONNECTED, "Disconnected")
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    Log.d(TAG, "Connected to GATT server successfully.")
                    cancelConnectingTimeoutCheck()
                    retryHandler.removeCallbacksAndMessages(null)
                    retryAttempt = 0
                    notifyStateChanged(ConnectionState.CONNECTING, "Discovering services…")
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    Log.d(TAG, "Disconnected from GATT server.")
                    cancelConnectingTimeoutCheck()
                    AirGlideStatusStore.lastDisconnectTime = System.currentTimeMillis()
                    AirGlideStatusStore.lastDisconnectReason = "GATT_STATE_DISCONNECTED_STATUS_$status"
                    try { gatt.close() } catch (_: Exception) {}
                    bluetoothGatt = null
                    handler.post {
                        notifyStateChanged(ConnectionState.DISCONNECTED, "Disconnected")
                        if (!isForgetPressed) {
                            scheduleRetry()
                        }
                    }
                }
            } else {
                Log.e(TAG, "GATT connection state change error: status=$status, newState=$newState")
                cancelConnectingTimeoutCheck()
                AirGlideStatusStore.lastDisconnectTime = System.currentTimeMillis()
                AirGlideStatusStore.lastDisconnectReason = "GATT_ERROR_STATUS_$status"
                try { gatt.close() } catch (_: Exception) {}
                bluetoothGatt = null
                handler.post {
                    notifyStateChanged(ConnectionState.DISCONNECTED, "Disconnected")
                    if (!isForgetPressed) {
                        scheduleRetry()
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                Log.d(TAG, "Services discovered successfully.")
                cancelConnectingTimeoutCheck()
                retryAttempt = 0
                val deviceAddress = gatt.device.address
                prefs.edit().putString("key_saved_ble_address", deviceAddress).apply()
                startForegroundServiceSafe()

                val service = gatt.getService(SERVICE_UUID)
                if (service != null) {
                    val characteristic = service.getCharacteristic(CHARACTERISTIC_UUID)
                    if (characteristic != null) {
                        enableNotification(gatt, characteristic)
                    } else {
                        Log.e(TAG, "Command characteristic not found.")
                        notifyStateChanged(ConnectionState.ERROR, "Characteristic not found")
                    }
                } else {
                    Log.e(TAG, "AirGlide service not found.")
                    notifyStateChanged(ConnectionState.ERROR, "AirGlide service not found")
                }
            } else {
                Log.e(TAG, "Service discovery failed: status=$status")
                notifyStateChanged(ConnectionState.ERROR, "Service discovery failed")
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid == CHARACTERISTIC_UUID) {
                val data = characteristic.value
                if (data != null && data.isNotEmpty()) {
                    val rawByte = data[0]
                    handler.post {
                        handleCommand(rawByte)
                    }
                }
            }
        }
    }

    private fun enableNotification(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        val success = gatt.setCharacteristicNotification(characteristic, true)
        if (success) {
            val descriptor = characteristic.getDescriptor(CCCD_UUID)
            if (descriptor != null) {
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                val writeSuccess = gatt.writeDescriptor(descriptor)
                if (writeSuccess) {
                    Log.d(TAG, "Successfully requested notification enable.")
                    handler.post {
                        notifyStateChanged(ConnectionState.CONNECTED, "AirGlide connected")
                    }
                } else {
                    Log.e(TAG, "Failed to write descriptor for notification.")
                    notifyStateChanged(ConnectionState.ERROR, "Failed to enable notifications")
                }
            } else {
                Log.e(TAG, "CCCD descriptor not found.")
                notifyStateChanged(ConnectionState.ERROR, "Notification descriptor missing")
            }
        } else {
            Log.e(TAG, "Failed to set characteristic notification.")
            notifyStateChanged(ConnectionState.ERROR, "Failed to set notification")
        }
    }

    private fun handleCommand(rawByte: Byte) {
        try {
            val charVal = rawByte.toInt().toChar().uppercaseChar()
            when (charVal) {
                '1' -> handleCallAction(isAnswer = true, rawByte)
                '2' -> handleCallAction(isAnswer = false, rawByte)
                '3' -> handleScrollAction(isUp = true, rawByte)
                '4' -> handleScrollAction(isUp = false, rawByte)
                '5' -> handleVolumeAction(isRaise = true, rawByte)
                '6' -> handleVolumeAction(isRaise = false, rawByte)
                'B' -> handleBackAction(rawByte)
                'R', 'L', 'U', 'D' -> handleGesture(charVal, rawByte)
                else -> {
                    val commandName = parseCommand(rawByte)
                    notifyCommand(commandName, rawByte)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling command", e)
            val err = "Command error: ${e.localizedMessage}"
            CallDiagnosticStore.addDiagnostic(err)
            notifyCommand(err, rawByte)
        }
    }

    private fun handleBackAction(rawByte: Byte) {
        val isScrollEnabled = prefs.getBoolean("key_tiktok_scroll", false)
        if (!isScrollEnabled) {
            notifyCommand("Hands-Free Scrolling is off", rawByte)
            return
        }

        val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val callState = try {
            telephonyManager?.callState ?: TelephonyManager.CALL_STATE_IDLE
        } catch (e: Exception) {
            TelephonyManager.CALL_STATE_IDLE
        }
        val activeCall = AirGlideNotificationListenerService.activeCall

        if (callState != TelephonyManager.CALL_STATE_IDLE || activeCall != null) {
            notifyCommand("Back is off during a call", rawByte)
            return
        }

        val service = AirGlideAccessibilityService.instance
        if (service != null) {
            try {
                val performed = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                if (performed) {
                    notifyCommand("Back sent", rawByte)
                } else {
                    notifyCommand("Back action failed", rawByte)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error performing global action back", e)
                notifyCommand("Error performing back", rawByte)
            }
        } else {
            notifyCommand("Accessibility service is off", rawByte)
        }
    }

    private fun findMatchingAction(
        actions: List<AirGlideNotificationListenerService.Companion.CallAction>,
        keywords: List<String>
    ): AirGlideNotificationListenerService.Companion.CallAction? {
        try {
            for (action in actions) {
                val lowerTitle = action.title.lowercase()
                if (keywords.any { kw -> lowerTitle.contains(kw) }) {
                    return action
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun handleGesture(gesture: Char, rawByte: Byte) {
        try {
            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val callState = try {
                telephonyManager?.callState ?: TelephonyManager.CALL_STATE_IDLE
            } catch (e: Exception) {
                TelephonyManager.CALL_STATE_IDLE
            }

            if (callState != TelephonyManager.CALL_STATE_IDLE) {
                when (callState) {
                    TelephonyManager.CALL_STATE_RINGING -> {
                        when (gesture) {
                            'R' -> handleCallAction(isAnswer = true, rawByte)
                            'L' -> handleCallAction(isAnswer = false, rawByte)
                            else -> notifyCommand("no action for this gesture right now", rawByte)
                        }
                    }
                    TelephonyManager.CALL_STATE_OFFHOOK -> {
                        when (gesture) {
                            'L' -> handleCallAction(isAnswer = false, rawByte)
                            'U' -> handleVolumeAction(isRaise = true, rawByte)
                            'D' -> handleVolumeAction(isRaise = false, rawByte)
                            else -> notifyCommand("no action for this gesture right now", rawByte)
                        }
                    }
                    else -> notifyCommand("no action for this gesture right now", rawByte)
                }
                return
            }

            val activeCall = AirGlideNotificationListenerService.activeCall
            if (activeCall != null) {
                val actions = activeCall.actions
                val answerAction = findMatchingAction(actions, listOf("answer", "accept"))
                val declineAction = findMatchingAction(actions, listOf("decline", "reject"))
                val hangupAction = findMatchingAction(actions, listOf("hang up", "end"))

                val isRingingInApp = answerAction != null && declineAction != null
                val isOngoingInApp = hangupAction != null

                if (isRingingInApp) {
                    when (gesture) {
                        'R' -> handleCallAction(isAnswer = true, rawByte)
                        'L' -> handleCallAction(isAnswer = false, rawByte)
                        else -> notifyCommand("no action for this gesture right now", rawByte)
                    }
                    return
                } else if (isOngoingInApp) {
                    when (gesture) {
                        'L' -> handleCallAction(isAnswer = false, rawByte)
                        'U' -> handleVolumeAction(isRaise = true, rawByte)
                        'D' -> handleVolumeAction(isRaise = false, rawByte)
                        'R' -> notifyCommand("no action for this gesture right now", rawByte)
                        else -> notifyCommand("no action for this gesture right now", rawByte)
                    }
                    return
                }
            }

            when (gesture) {
                'U' -> handleScrollAction(isUp = true, rawByte)
                'D' -> handleScrollAction(isUp = false, rawByte)
                'R' -> handleHorizontalScrollAction(isRight = true, rawByte)
                'L' -> handleHorizontalScrollAction(isRight = false, rawByte)
                else -> notifyCommand("no action for this gesture right now", rawByte)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling gesture", e)
            val err = "Gesture error: ${e.localizedMessage}"
            CallDiagnosticStore.addDiagnostic(err)
            notifyCommand(err, rawByte)
        }
    }

    private fun handleCallAction(isAnswer: Boolean, rawByte: Byte) {
        try {
            val isCallHandlingOn = prefs.getBoolean("key_call_handling", false)
            if (!isCallHandlingOn) {
                val msg = "Call handling is off"
                CallDiagnosticStore.addDiagnostic(msg)
                notifyCommand(msg, rawByte)
                return
            }

            val hasAnswerPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED
            val hasReadStatePermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasAnswerPermission || !hasReadStatePermission) {
                val msg = "Call handling permission missing"
                CallDiagnosticStore.addDiagnostic(msg)
                notifyCommand(msg, rawByte)
                return
            }

            val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            val callState = try {
                telephonyManager?.callState ?: TelephonyManager.CALL_STATE_IDLE
            } catch (e: Exception) {
                TelephonyManager.CALL_STATE_IDLE
            }

            if (callState != TelephonyManager.CALL_STATE_IDLE) {
                val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                if (telecomManager == null) {
                    val msg = "TelecomManager not available"
                    CallDiagnosticStore.addDiagnostic(msg)
                    notifyCommand(msg, rawByte)
                    return
                }

                try {
                    if (isAnswer) {
                        if (callState != TelephonyManager.CALL_STATE_RINGING) {
                            val msg = "No ringing call"
                            CallDiagnosticStore.addDiagnostic(msg)
                            notifyCommand(msg, rawByte)
                            return
                        }
                        telecomManager.acceptRingingCall()
                        val msg = "Call answered"
                        CallDiagnosticStore.addDiagnostic(msg)
                        notifyCommand(msg, rawByte)
                    } else {
                        val ended = telecomManager.endCall()
                        if (ended) {
                            val statusMsg = if (callState == TelephonyManager.CALL_STATE_RINGING) "Call rejected" else "Call ended"
                            CallDiagnosticStore.addDiagnostic(statusMsg)
                            notifyCommand(statusMsg, rawByte)
                        } else {
                            val errorMsg = if (callState == TelephonyManager.CALL_STATE_RINGING) "Error rejecting call" else "Error ending call"
                            CallDiagnosticStore.addDiagnostic(errorMsg)
                            notifyCommand(errorMsg, rawByte)
                        }
                    }
                } catch (e: Exception) {
                    val errorMsg = "Error: ${e.localizedMessage ?: "action failed"}"
                    CallDiagnosticStore.addDiagnostic(errorMsg)
                    notifyCommand(errorMsg, rawByte)
                }
                return
            }

            val activeCall = AirGlideNotificationListenerService.activeCall
            if (activeCall != null) {
                val actions = activeCall.actions
                val answerAction = findMatchingAction(actions, listOf("answer", "accept"))
                val declineAction = findMatchingAction(actions, listOf("decline", "reject"))
                val hangupAction = findMatchingAction(actions, listOf("hang up", "end"))

                val isRingingInApp = answerAction != null && declineAction != null
                val isOngoingInApp = hangupAction != null

                val targetAction = if (isAnswer) {
                    if (isRingingInApp) answerAction else null
                } else {
                    if (isRingingInApp) declineAction else if (isOngoingInApp) hangupAction else null
                }

                if (targetAction != null) {
                    if (isAnswer && isRingingInApp) {
                        val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                        val isLocked = keyguardManager?.isKeyguardLocked == true

                        if (isLocked) {
                            try {
                                targetAction.intent.send()
                                pollInAppCallAction(isAnswer = true, isRinging = true) { resultMsg ->
                                    CallDiagnosticStore.addDiagnostic(resultMsg)
                                    notifyCommand(resultMsg, rawByte)
                                }
                            } catch (e: Exception) {
                                val errorMsg = "Locked: PendingIntent error: ${e.localizedMessage ?: "intent send failed"}"
                                CallDiagnosticStore.addDiagnostic(errorMsg)
                                notifyCommand(errorMsg, rawByte)
                            }
                        } else {
                            handleInAppAnswerUnlocked(targetAction, rawByte)
                        }
                    } else {
                        try {
                            targetAction.intent.send()
                            pollInAppCallAction(isAnswer, isRingingInApp) { resultMsg ->
                                CallDiagnosticStore.addDiagnostic(resultMsg)
                                notifyCommand(resultMsg, rawByte)
                            }
                        } catch (e: Exception) {
                            val errorMsg = "PendingIntent error: ${e.localizedMessage ?: "intent send failed"}"
                            CallDiagnosticStore.addDiagnostic(errorMsg)
                            notifyCommand(errorMsg, rawByte)
                        }
                    }
                } else {
                    val msg = "No matching in-app call action"
                    CallDiagnosticStore.addDiagnostic(msg)
                    notifyCommand(msg, rawByte)
                }
                return
            }

            val noCallMsg = "No active call notification found"
            CallDiagnosticStore.addDiagnostic(noCallMsg)
            notifyCommand("No active call", rawByte)
        } catch (e: Exception) {
            Log.e(TAG, "Error in handleCallAction", e)
            val err = "Call action error: ${e.localizedMessage}"
            CallDiagnosticStore.addDiagnostic(err)
            notifyCommand(err, rawByte)
        }
    }

    private fun handleInAppAnswerUnlocked(
        targetAction: AirGlideNotificationListenerService.Companion.CallAction,
        rawByte: Byte
    ) {
        try {
            val accessibilityService = AirGlideAccessibilityService.instance
            if (accessibilityService == null) {
                val failMsg = "Unlocked: Accessibility service is null/off, cannot open shade."
                CallDiagnosticStore.addDiagnostic(failMsg)
                notifyCommand(failMsg, rawByte)
                return
            }

            val shadeOpen = try {
                accessibilityService.windows?.any { it.root?.packageName?.toString() == "com.android.systemui" } == true
            } catch (_: Exception) {
                false
            }

            if (!shadeOpen) {
                val opened = accessibilityService.openNotificationShade()
                Log.d(TAG, "Opened notification shade: $opened")
                val msg = "Notification shade opened"
                CallDiagnosticStore.addDiagnostic(msg)
                notifyCommand(msg, rawByte)
                return
            }

            try {
                val expandResult = accessibilityService.expandTopCallNotification()
                Log.d(TAG, "Notification expand result: $expandResult")

                handler.postDelayed({
                    try {
                        targetAction.intent.send()
                        pollUnlockedAnswerVerification(accessibilityService, expandResult, rawByte)
                    } catch (e: Exception) {
                        try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                        val errorMsg = "Unlocked ($expandResult): PendingIntent error: ${e.localizedMessage ?: "intent send failed"}"
                        CallDiagnosticStore.addDiagnostic(errorMsg)
                        notifyCommand(errorMsg, rawByte)
                    }
                }, 400L)
            } catch (e: Exception) {
                try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                val errorMsg = "Unlocked: expand error: ${e.localizedMessage ?: "expand failed"}"
                CallDiagnosticStore.addDiagnostic(errorMsg)
                notifyCommand(errorMsg, rawByte)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in handleInAppAnswerUnlocked", e)
            val err = "Unlocked error: ${e.localizedMessage}"
            CallDiagnosticStore.addDiagnostic(err)
            notifyCommand(err, rawByte)
        }
    }

    private fun pollUnlockedAnswerVerification(
        accessibilityService: AirGlideAccessibilityService,
        expandResult: String,
        rawByte: Byte
    ) {
        val startTime = System.currentTimeMillis()
        val timeoutMs = 2000L
        val intervalMs = 200L

        fun checkCondition(): Boolean {
            return try {
                val activeCall = AirGlideNotificationListenerService.activeCall
                val actions = activeCall?.actions ?: emptyList()
                val hangupAction = findMatchingAction(actions, listOf("hang up", "end"))
                hangupAction != null || activeCall == null
            } catch (e: Exception) {
                false
            }
        }

        val runnable = object : Runnable {
            override fun run() {
                try {
                    if (checkCondition()) {
                        try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                        val msg = "Unlocked ($expandResult): shade opened, call answered"
                        CallDiagnosticStore.addDiagnostic(msg)
                        notifyCommand(msg, rawByte)
                    } else if (System.currentTimeMillis() - startTime >= timeoutMs) {
                        val diagMsg = try {
                            accessibilityService.clickNodeByTextWithDiagnostics(listOf("answer", "accept"))
                        } catch (e: Exception) {
                            "Fallback click error: ${e.localizedMessage}"
                        }
                        val fallbackStartTime = System.currentTimeMillis()

                        val fallbackRunnable = object : Runnable {
                            override fun run() {
                                try {
                                    if (checkCondition()) {
                                        try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                                        val msg = "Unlocked ($expandResult): shade opened, fallback clicked, call answered"
                                        CallDiagnosticStore.addDiagnostic(msg)
                                        notifyCommand(msg, rawByte)
                                    } else if (System.currentTimeMillis() - fallbackStartTime >= timeoutMs) {
                                        try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                                        val failMsg = "Unlocked ($expandResult): shade opened, fallback failed. $diagMsg"
                                        CallDiagnosticStore.addDiagnostic(failMsg)
                                        notifyCommand(failMsg, rawByte)
                                    } else {
                                        handler.postDelayed(this, intervalMs)
                                    }
                                } catch (e: Exception) {
                                    try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                                    val err = "Fallback verify error: ${e.localizedMessage}"
                                    CallDiagnosticStore.addDiagnostic(err)
                                    notifyCommand(err, rawByte)
                                }
                            }
                        }
                        handler.post(fallbackRunnable)
                    } else {
                        handler.postDelayed(this, intervalMs)
                    }
                } catch (e: Exception) {
                    try { accessibilityService.closeNotificationShade() } catch (_: Exception) {}
                    val err = "Verification error: ${e.localizedMessage}"
                    CallDiagnosticStore.addDiagnostic(err)
                    notifyCommand(err, rawByte)
                }
            }
        }
        handler.post(runnable)
    }

    private fun pollInAppCallAction(
        isAnswer: Boolean,
        isRinging: Boolean,
        onComplete: (String) -> Unit
    ) {
        val startTime = System.currentTimeMillis()
        val timeoutMs = 2000L
        val intervalMs = 200L

        fun checkCondition(): Boolean {
            return try {
                val activeCall = AirGlideNotificationListenerService.activeCall
                val actions = activeCall?.actions ?: emptyList()
                val hangupAction = findMatchingAction(actions, listOf("hang up", "end"))
                val isOngoingInApp = hangupAction != null

                if (isAnswer) {
                    isOngoingInApp || activeCall == null
                } else {
                    activeCall == null
                }
            } catch (e: Exception) {
                false
            }
        }

        val runnable = object : Runnable {
            override fun run() {
                try {
                    if (checkCondition()) {
                        val msg = if (isAnswer) {
                            "In-app call answered"
                        } else {
                            if (isRinging) "In-app call declined" else "In-app call ended"
                        }
                        onComplete(msg)
                    } else if (System.currentTimeMillis() - startTime >= timeoutMs) {
                        val accessibilityService = AirGlideAccessibilityService.instance
                        if (accessibilityService == null) {
                            val failMsg = if (isAnswer) {
                                "Answer timed out. Fallback skipped: Accessibility service is null/off."
                            } else {
                                if (isRinging) "Decline timed out. Fallback skipped: Accessibility service is null/off." else "Hang up timed out. Fallback skipped: Accessibility service is null/off."
                            }
                            onComplete(failMsg)
                            return
                        }

                        val keywords = if (isAnswer) {
                            listOf("answer", "accept")
                        } else {
                            if (isRinging) listOf("decline", "reject") else listOf("hang up", "end")
                        }
                        val diagMsg = try {
                            accessibilityService.clickNodeByTextWithDiagnostics(keywords)
                        } catch (e: Exception) {
                            "Fallback click error: ${e.localizedMessage}"
                        }
                        val fullDiagMsg = "Fallback tried. $diagMsg"

                        val fallbackStartTime = System.currentTimeMillis()
                        val fallbackRunnable = object : Runnable {
                            override fun run() {
                                try {
                                    if (checkCondition()) {
                                        val msg = if (isAnswer) {
                                            "In-app call answered"
                                        } else {
                                            if (isRinging) "In-app call declined" else "In-app call ended"
                                        }
                                        onComplete(msg)
                                    } else if (System.currentTimeMillis() - fallbackStartTime >= timeoutMs) {
                                        onComplete(fullDiagMsg)
                                    } else {
                                        handler.postDelayed(this, intervalMs)
                                    }
                                } catch (e: Exception) {
                                    onComplete("Fallback error: ${e.localizedMessage}")
                                }
                            }
                        }
                        handler.post(fallbackRunnable)
                    } else {
                        handler.postDelayed(this, intervalMs)
                    }
                } catch (e: Exception) {
                    onComplete("Poll error: ${e.localizedMessage}")
                }
            }
        }
        handler.post(runnable)
    }

    private fun handleScrollAction(isUp: Boolean, rawByte: Byte) {
        val isScrollEnabled = prefs.getBoolean("key_tiktok_scroll", false)
        if (!isScrollEnabled) {
            notifyCommand("Hands-Free Scrolling is off", rawByte)
            return
        }

        val commandName = if (isUp) "Scroll Next" else "Scroll Previous"
        notifyCommand(commandName, rawByte)

        val service = AirGlideAccessibilityService.instance
        if (service != null) {
            if (isUp) {
                service.performSwipeUp(null)
                Log.d(TAG, "Executed Hands-Free Scroll Next (Swipe Up)")
            } else {
                service.performSwipeDown(null)
                Log.d(TAG, "Executed Hands-Free Scroll Previous (Swipe Down)")
            }
        } else {
            Log.w(TAG, "Hands-Free Scrolling enabled, but AirGlideAccessibilityService is OFF.")
            notifyCommand("Accessibility service is off", rawByte)
        }
    }

    private fun handleHorizontalScrollAction(isRight: Boolean, rawByte: Byte) {
        val isScrollEnabled = prefs.getBoolean("key_tiktok_scroll", false)
        if (!isScrollEnabled) {
            notifyCommand("Hands-Free Scrolling is off", rawByte)
            return
        }

        val msg = if (isRight) "Swipe right sent" else "Swipe left sent"
        notifyCommand(msg, rawByte)

        val service = AirGlideAccessibilityService.instance
        if (service != null) {
            if (isRight) {
                service.performSwipeRight(null)
                Log.d(TAG, "Executed Hands-Free Swipe Right")
            } else {
                service.performSwipeLeft(null)
                Log.d(TAG, "Executed Hands-Free Swipe Left")
            }
        } else {
            Log.w(TAG, "Hands-Free Scrolling enabled, but AirGlideAccessibilityService is OFF.")
            notifyCommand("Accessibility service is off", rawByte)
        }
    }

    private fun handleVolumeAction(isRaise: Boolean, rawByte: Byte) {
        val isVolumeControlOn = prefs.getBoolean("key_volume_control", false)
        if (!isVolumeControlOn) {
            notifyCommand("Volume control is off", rawByte)
            return
        }

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager == null) {
            notifyCommand("AudioManager not available", rawByte)
            return
        }

        try {
            val direction = if (isRaise) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            audioManager.adjustVolume(direction, AudioManager.FLAG_SHOW_UI)
            val msg = if (isRaise) "Volume up" else "Volume down"
            notifyCommand(msg, rawByte)
        } catch (e: Exception) {
            Log.e(TAG, "Exception during volume adjustment", e)
            notifyCommand("Error: ${e.localizedMessage ?: "volume adjustment failed"}", rawByte)
        }
    }

    private fun parseCommand(rawByte: Byte): String {
        val charVal = rawByte.toInt().toChar().uppercaseChar()
        return when (charVal) {
            '1' -> "Answer Call"
            '2' -> "Reject/End Call"
            '3' -> "Scroll Next"
            '4' -> "Scroll Previous"
            '5' -> "Volume Up"
            '6' -> "Volume Down"
            'B' -> "Back"
            'R' -> "Gesture: Right"
            'L' -> "Gesture: Left"
            'U' -> "Gesture: Up"
            'D' -> "Gesture: Down"
            else -> "Unknown command"
        }
    }
}
