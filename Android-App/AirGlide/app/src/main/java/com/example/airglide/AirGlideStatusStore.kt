package com.example.airglide

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AirGlideStatusStore {
    val processStartTime = System.currentTimeMillis()
    var lastDisconnectTime = 0L
    var lastDisconnectReason = "None"
    var accessibilityConnectedTime = 0L
    var notificationConnectedTime = 0L

    fun formatTime(time: Long): String {
        if (time == 0L) return "Not yet"
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return sdf.format(Date(time))
    }
}
