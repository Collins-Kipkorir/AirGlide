package com.example.airglide

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AirGlideAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "AirGlideAccessibility"
        var instance: AirGlideAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AirGlideStatusStore.accessibilityConnectedTime = System.currentTimeMillis()
        Log.d(TAG, "AirGlideAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        // Not required to process events, purely used for dispatching gestures & node clicks
    }

    override fun onInterrupt() {
        Log.d(TAG, "AirGlideAccessibilityService interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        Log.d(TAG, "AirGlideAccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
        Log.d(TAG, "AirGlideAccessibilityService destroyed")
    }

    fun performSwipeUp(callback: GestureResultCallback?) {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        val startX = (width / 2).toFloat()
        val startY = height * 0.75f
        val endX = (width / 2).toFloat()
        val endY = height * 0.25f

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        val gestureDesc = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGesture(gestureDesc, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                super.onCompleted(gestureDescription)
                Log.d(TAG, "Swipe up gesture completed successfully")
                callback?.onCompleted(gestureDescription)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                super.onCancelled(gestureDescription)
                Log.w(TAG, "Swipe up gesture cancelled")
                callback?.onCancelled(gestureDescription)
            }
        }, null)
    }

    fun performSwipeDown(callback: GestureResultCallback?) {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        val startX = (width / 2).toFloat()
        val startY = height * 0.25f
        val endX = (width / 2).toFloat()
        val endY = height * 0.75f

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        val gestureDesc = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGesture(gestureDesc, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                super.onCompleted(gestureDescription)
                Log.d(TAG, "Swipe down gesture completed successfully")
                callback?.onCompleted(gestureDescription)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                super.onCancelled(gestureDescription)
                Log.w(TAG, "Swipe down gesture cancelled")
                callback?.onCancelled(gestureDescription)
            }
        }, null)
    }

    fun performSwipeRight(callback: GestureResultCallback?) {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        val startX = width * 0.25f
        val startY = height * 0.5f
        val endX = width * 0.75f
        val endY = height * 0.5f

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        val gestureDesc = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGesture(gestureDesc, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                super.onCompleted(gestureDescription)
                Log.d(TAG, "Swipe right gesture completed successfully")
                callback?.onCompleted(gestureDescription)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                super.onCancelled(gestureDescription)
                Log.w(TAG, "Swipe right gesture cancelled")
                callback?.onCancelled(gestureDescription)
            }
        }, null)
    }

    fun performSwipeLeft(callback: GestureResultCallback?) {
        val metrics = resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels

        val startX = width * 0.75f
        val startY = height * 0.5f
        val endX = width * 0.25f
        val endY = height * 0.5f

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 250)
        val gestureDesc = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGesture(gestureDesc, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                super.onCompleted(gestureDescription)
                Log.d(TAG, "Swipe left gesture completed successfully")
                callback?.onCompleted(gestureDescription)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                super.onCancelled(gestureDescription)
                Log.w(TAG, "Swipe left gesture cancelled")
                callback?.onCancelled(gestureDescription)
            }
        }, null)
    }

    fun openNotificationShade(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    fun closeNotificationShade(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_HOME)
    }

    private fun findNodeByText(node: AccessibilityNodeInfo?, keywords: List<String>): AccessibilityNodeInfo? {
        if (node == null) return null
        try {
            val text = node.text?.toString()?.lowercase() ?: ""
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            if (keywords.any { kw -> text.contains(kw) || desc.contains(kw) }) {
                return node
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i)
                val found = findNodeByText(child, keywords)
                if (found != null) {
                    if (child != found) child?.recycle()
                    return found
                }
                child?.recycle()
            }
        } catch (_: Exception) {}
        return null
    }

    fun clickNodeByText(keywords: List<String>): Boolean {
        var rootNode: AccessibilityNodeInfo? = null
        try {
            rootNode = rootInActiveWindow
            val target = findNodeByText(rootNode, keywords)
            if (target != null) {
                var clickableNode = target
                while (clickableNode != null && !clickableNode.isClickable) {
                    val parent = clickableNode.parent
                    if (parent != null && parent != clickableNode) {
                        clickableNode = parent
                    } else {
                        break
                    }
                }
                val clicked = clickableNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                if (clicked) {
                    Log.d(TAG, "Successfully clicked node matching keywords: $keywords")
                }
                return clicked
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error clicking node by text", e)
        } finally {
            rootNode?.recycle()
        }
        return false
    }

    fun clickNodeByTextWithDiagnostics(keywords: List<String>): String {
        var rootNode: AccessibilityNodeInfo? = null
        try {
            val windowsList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) windows else null
            val windowCount = windowsList?.size ?: 0
            val packageNames = windowsList?.mapNotNull { it.root?.packageName?.toString() }?.distinct() ?: emptyList()
            val windowsInfo = "windows: $windowCount [${packageNames.joinToString(", ")}]"

            rootNode = rootInActiveWindow
            val target = findNodeByText(rootNode, keywords)
            if (target != null) {
                var clickableNode = target
                while (clickableNode != null && !clickableNode.isClickable) {
                    val parent = clickableNode.parent
                    if (parent != null && parent != clickableNode) {
                        clickableNode = parent
                    } else {
                        break
                    }
                }
                val clicked = clickableNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                return "Clicked: $clicked ($windowsInfo)"
            }
            return "Node not found ($windowsInfo)"
        } catch (e: Exception) {
            return "Click diag error: ${e.localizedMessage}"
        } finally {
            rootNode?.recycle()
        }
    }

    fun expandTopCallNotification(): String {
        var rootNode: AccessibilityNodeInfo? = null
        try {
            val windowsList = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) windows else null
            val systemUiWindow = windowsList?.find { it.root?.packageName?.toString() == "com.android.systemui" }
            rootNode = systemUiWindow?.root ?: rootInActiveWindow

            if (rootNode != null) {
                val callNode = findNodeByText(rootNode, listOf("whatsapp", "call", "incoming", "audio"))
                if (callNode != null) {
                    var nodeToExpand: AccessibilityNodeInfo? = callNode
                    while (nodeToExpand != null) {
                        if (nodeToExpand.isAccessibilityFocused || nodeToExpand.actions and AccessibilityNodeInfo.ACTION_EXPAND != 0) {
                            val expanded = nodeToExpand.performAction(AccessibilityNodeInfo.ACTION_EXPAND)
                            if (expanded) return "Expanded via ACTION_EXPAND"
                        }
                        nodeToExpand = nodeToExpand.parent
                    }
                }
            }

            val metrics = resources.displayMetrics
            val startX = (metrics.widthPixels / 2).toFloat()
            val startY = metrics.heightPixels * 0.15f
            val endX = startX
            val endY = metrics.heightPixels * 0.4f

            val path = Path().apply {
                moveTo(startX, startY)
                lineTo(endX, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, 200)
            val gestureDesc = GestureDescription.Builder().addStroke(stroke).build()

            val latch = CountDownLatch(1)
            var success = false
            dispatchGesture(gestureDesc, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    success = true
                    latch.countDown()
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    success = false
                    latch.countDown()
                }
            }, null)
            latch.await(500, TimeUnit.MILLISECONDS)
            return if (success) "Expanded via swipe down" else "Expand swipe attempted"
        } catch (e: Exception) {
            return "Expand error: ${e.localizedMessage}"
        } finally {
            rootNode?.recycle()
        }
    }
}
