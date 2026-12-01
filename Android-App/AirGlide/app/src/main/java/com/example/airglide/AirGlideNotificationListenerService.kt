package com.example.airglide

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

class AirGlideNotificationListenerService : NotificationListenerService(), TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "AirGlideDiagnostic"
        var instance: AirGlideNotificationListenerService? = null
            private set

        data class CallAction(val title: String, val intent: PendingIntent)
        data class ActiveCall(val packageName: String, val actions: List<CallAction>)

        var activeCall: ActiveCall? = null
            private set

        private val targetKeywords = listOf("answer", "accept", "decline", "reject", "hang up", "end")
        
        object DiagnosticStore {
            private val entries = mutableListOf<String>()
            var onEntriesUpdated: ((List<String>) -> Unit)? = null

            fun addEntry(entry: String) {
                entries.add(0, entry)
                if (entries.size > 5) {
                    entries.removeAt(entries.size - 1)
                }
                onEntriesUpdated?.invoke(entries.toList())
            }

            fun getEntries(): List<String> = entries.toList()
        }

        fun requestRebindService(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    requestRebind(ComponentName(context, AirGlideNotificationListenerService::class.java))
                } catch (e: Exception) {
                    Log.e(TAG, "Error requesting rebind", e)
                }
            }
        }
    }

    private var textToSpeech: TextToSpeech? = null
    private var isTtsInitialized = false
    private var lastSpokenCallKey = ""
    private var lastSpokenTime = 0L

    override fun onCreate() {
        super.onCreate()
        try {
            textToSpeech = TextToSpeech(applicationContext, this)
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing TextToSpeech", e)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = textToSpeech?.setLanguage(Locale.getDefault())
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                Log.e(TAG, "TTS language missing or not supported")
            } else {
                isTtsInitialized = true
            }
        } else {
            Log.e(TAG, "TTS initialization failed")
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        AirGlideStatusStore.notificationConnectedTime = System.currentTimeMillis()
        Log.d(TAG, "NotificationListenerService connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        activeCall = null
        stopTtsSafe()
        Log.d(TAG, "NotificationListenerService disconnected")
    }

    private fun stopTtsSafe() {
        try {
            textToSpeech?.stop()
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        } catch (_: Exception) {}
        textToSpeech = null
    }

    private fun isBluetoothAudioConnected(context: Context): Boolean {
        try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            if (audioManager.isBluetoothA2dpOn || audioManager.isBluetoothScoOn) {
                return true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                for (device in devices) {
                    when (device.type) {
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                        AudioDeviceInfo.TYPE_BLE_HEADSET,
                        AudioDeviceInfo.TYPE_BLE_SPEAKER -> return true
                    }
                }
            }
        } catch (_: Exception) {}
        return false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        val notification = sbn.notification
        val category = notification.category ?: "none"
        val packageName = sbn.packageName ?: "unknown.package"

        // Part 1: Keep most recent active notification with category CALL in memory only (no disk store, no PII)
        if (category == Notification.CATEGORY_CALL) {
            val actions = notification.actions?.mapNotNull { action ->
                val title = action.title?.toString()
                val intent = action.actionIntent
                if (title != null && intent != null) CallAction(title, intent) else null
            } ?: emptyList()

            activeCall = ActiveCall(packageName, actions)
            Log.d(TAG, "Active call notification posted from $packageName with ${actions.size} actions")

            // Handle Announce caller name
            handleCallerAnnouncement(sbn)
        }

        // Diagnostic inspector handling
        val prefs = getSharedPreferences("prefs_airglide", MODE_PRIVATE)
        val isDiagnosticOn = prefs.getBoolean("key_diagnostic_mode", false)
        if (!isDiagnosticOn) return

        val isShowAllOn = prefs.getBoolean("key_show_all_notifications", false)
        if (isShowAllOn) {
            val diagnosticInfo = "Package: $packageName | Category: $category"
            Log.d(TAG, diagnosticInfo)
            DiagnosticStore.addEntry(diagnosticInfo)
        } else {
            val isCallCategory = category == Notification.CATEGORY_CALL
            val actionTexts = notification.actions?.mapNotNull { it.title?.toString() } ?: emptyList()
            val hasCallAction = actionTexts.any { title ->
                val lower = title.lowercase()
                targetKeywords.any { kw -> lower.contains(kw) }
            }

            if (isCallCategory || hasCallAction) {
                val actionsStr = if (actionTexts.isNotEmpty()) actionTexts.joinToString(", ") else "no actions"
                val diagnosticInfo = "Package: $packageName | Category: $category | Actions: [$actionsStr]"
                Log.d(TAG, diagnosticInfo)
                DiagnosticStore.addEntry(diagnosticInfo)
            }
        }
    }

    private fun handleCallerAnnouncement(sbn: StatusBarNotification) {
        try {
            val prefs = getSharedPreferences("prefs_airglide", MODE_PRIVATE)
            val isAnnounceOn = prefs.getBoolean("key_announce_caller_name", false)
            if (!isAnnounceOn) return

            val isEarbudsOnlyOn = prefs.getBoolean("key_announce_earbuds_only", true)
            if (isEarbudsOnlyOn && !isBluetoothAudioConnected(this)) {
                AirGlideBleManager.Companion.CallDiagnosticStore.addDiagnostic("Announce: skipped (earbuds not connected)")
                return
            }

            val notification = sbn.notification
            val extras = notification.extras
            val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()

            if (rawTitle.isNullOrEmpty()) {
                AirGlideBleManager.Companion.CallDiagnosticStore.addDiagnostic("Announce: no title")
                return
            }

            // Deduplication: ignore repeated updates of same call key within 10 seconds
            val callKey = "${sbn.packageName}_$rawTitle"
            val now = System.currentTimeMillis()
            if (lastSpokenCallKey == callKey && now - lastSpokenTime < 10000L) {
                return
            }
            lastSpokenCallKey = callKey
            lastSpokenTime = now

            if (!isTtsInitialized || textToSpeech == null) {
                AirGlideBleManager.Companion.CallDiagnosticStore.addDiagnostic("Text-to-speech not available")
                return
            }

            val speechText = "Call from $rawTitle"
            try {
                textToSpeech?.speak(speechText, TextToSpeech.QUEUE_FLUSH, null, null)
                AirGlideBleManager.Companion.CallDiagnosticStore.addDiagnostic("Announce: spoken")
            } catch (e: Exception) {
                Log.e(TAG, "Error speaking caller name", e)
                AirGlideBleManager.Companion.CallDiagnosticStore.addDiagnostic("Text-to-speech not available")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error in handleCallerAnnouncement", e)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        if (sbn == null) return
        val notification = sbn.notification
        val category = notification.category
        if (category == Notification.CATEGORY_CALL) {
            if (activeCall?.packageName == sbn.packageName) {
                activeCall = null
                stopTtsSafe()
                Log.d(TAG, "Active call notification removed from ${sbn.packageName}")
            }
        }
    }
}
