package dev.phoneagent.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import dev.phoneagent.app.tools.ScreenBitmapUtils
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class UiNodeInfo(
    val text: String,
    val contentDescription: String,
    val className: String,
    val viewId: String,
    val bounds: String,
    val clickable: Boolean,
    val editable: Boolean,
)

class PhoneAgentAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen state is queried on demand via rootInActiveWindow.
    }

    override fun onInterrupt() {
        // No ongoing speech/feedback to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun captureScreenNodes(maxNodes: Int = 120): Pair<String?, List<UiNodeInfo>> {
        val root = try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        } ?: return null to emptyList()

        val activePackage = root.packageName?.toString()
        if (maxNodes <= 0) {
            return activePackage to emptyList()
        }

        val collected = ArrayList<UiNodeInfo>(minOf(maxNodes, 32))
        val rect = Rect()

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || collected.size >= maxNodes) return

            val isVisible = try {
                node.isVisibleToUser
            } catch (_: Throwable) {
                false
            }

            if (isVisible) {
                try {
                    node.getBoundsInScreen(rect)
                    collected.add(
                        UiNodeInfo(
                            text = node.text?.toString().orEmpty(),
                            contentDescription = node.contentDescription?.toString().orEmpty(),
                            className = node.className?.toString().orEmpty(),
                            viewId = node.viewIdResourceName.orEmpty(),
                            bounds = "[${rect.left},${rect.top},${rect.right},${rect.bottom}]",
                            clickable = node.isClickable,
                            editable = node.isEditable,
                        )
                    )
                } catch (_: Throwable) {
                    // Ignore transient node state errors mid-transition.
                }
            }

            if (collected.size >= maxNodes) return

            val childCount = try {
                node.childCount
            } catch (_: Throwable) {
                0
            }

            for (i in 0 until childCount) {
                if (collected.size >= maxNodes) break
                val child = try {
                    node.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                traverse(child)
            }
        }

        traverse(root)
        return activePackage to collected
    }

    suspend fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, DEFAULT_TAP_DURATION_MS)
        return dispatchStroke(stroke)
    }

    suspend fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 300L,
    ): Boolean {
        val safeDurationMs = durationMs.coerceIn(1L, MAX_GESTURE_DURATION_MS)
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDurationMs)
        return dispatchStroke(stroke)
    }

    fun performGlobal(action: Int): Boolean {
        return try {
            performGlobalAction(action)
        } catch (_: Throwable) {
            false
        }
    }

    fun inputTextOnFocusedNode(text: String): Boolean {
        val targetNode = findFocusedInputNode() ?: return false
        return try {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun captureScreenshotJpeg(maxDim: Int = 1024, quality: Int = 72): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val bytes = try {
                                    val hw = screenshot.hardwareBuffer
                                    val wrapped = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                                    val sw = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    wrapped?.recycle()
                                    hw.close()
                                    sw?.let { ScreenBitmapUtils.bitmapToScaledJpeg(it, maxDim, quality) }
                                } catch (_: Throwable) {
                                    null
                                }
                                if (cont.isActive) cont.resume(bytes)
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun findFocusedInputNode(): AccessibilityNodeInfo? {
        try {
            val inputFocused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (inputFocused != null) return inputFocused

            val root = rootInActiveWindow ?: return null
            val rootInputFocused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (rootInputFocused != null) return rootInputFocused

            return findFirstEditableNode(root)
        } catch (_: Throwable) {
            return null
        }
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isFocused) return node
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private suspend fun dispatchStroke(stroke: GestureDescription.StrokeDescription): Boolean =
        suspendCancellableCoroutine { continuation ->
            val gesture = GestureDescription.Builder()
                .addStroke(stroke)
                .build()

            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) {
                        continuation.resume(true)
                    }
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (continuation.isActive) {
                        continuation.resume(false)
                    }
                }
            }

            val dispatched = try {
                dispatchGesture(gesture, callback, null)
            } catch (_: Throwable) {
                false
            }

            if (!dispatched && continuation.isActive) {
                continuation.resume(false)
            }
        }

    companion object {
        private const val DEFAULT_TAP_DURATION_MS = 50L
        private const val MAX_GESTURE_DURATION_MS = 60_000L

        @Volatile
        var instance: PhoneAgentAccessibilityService? = null
            private set

        fun isServiceConnected(): Boolean = instance != null
    }
}
