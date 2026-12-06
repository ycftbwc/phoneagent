package dev.phoneagent.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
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
    val index: Int = 0,
    val scrollable: Boolean = false,
    val enabled: Boolean = true,
    val centerX: Int = 0,
    val centerY: Int = 0,
)

data class DisplaySize(
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
)

data class UiActionResult(
    val success: Boolean,
    val message: String,
    val matchedNode: UiNodeInfo? = null,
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

    fun getDisplayMetrics(): DisplaySize {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val density = resources.configuration.densityDpi.takeIf { it > 0 }
            ?: resources.displayMetrics.densityDpi
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            return try {
                val bounds = wm.currentWindowMetrics.bounds
                DisplaySize(
                    widthPx = bounds.width().coerceAtLeast(1),
                    heightPx = bounds.height().coerceAtLeast(1),
                    densityDpi = density,
                )
            } catch (_: Throwable) {
                val resDm = resources.displayMetrics
                DisplaySize(
                    widthPx = resDm.widthPixels.coerceAtLeast(1),
                    heightPx = resDm.heightPixels.coerceAtLeast(1),
                    densityDpi = resDm.densityDpi,
                )
            }
        }
        if (wm != null) {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            val gotMetrics = try {
                wm.defaultDisplay?.getRealMetrics(dm)
                dm.widthPixels > 0 && dm.heightPixels > 0
            } catch (_: Throwable) {
                false
            }
            if (gotMetrics) {
                return DisplaySize(
                    widthPx = dm.widthPixels,
                    heightPx = dm.heightPixels,
                    densityDpi = dm.densityDpi,
                )
            }
        }
        val resDm = resources.displayMetrics
        return DisplaySize(
            widthPx = resDm.widthPixels.coerceAtLeast(1),
            heightPx = resDm.heightPixels.coerceAtLeast(1),
            densityDpi = resDm.densityDpi,
        )
    }

    fun captureScreenNodes(maxNodes: Int = 200): Pair<String?, List<UiNodeInfo>> {
        val roots = getVisibleWindowRoots()
        if (roots.isEmpty()) return null to emptyList()

        val activePackage = try {
            rootInActiveWindow?.packageName?.toString()
        } catch (_: Throwable) {
            null
        } ?: roots.firstNotNullOfOrNull {
            try {
                it.packageName?.toString()
            } catch (_: Throwable) {
                null
            }
        }

        if (maxNodes <= 0) {
            return activePackage to emptyList()
        }

        val maxVisited = maxOf(maxNodes * 4, 800)
        val priorityNodes = ArrayList<UiNodeInfo>(minOf(maxNodes, 64))
        val otherNodes = ArrayList<UiNodeInfo>(minOf(maxNodes, 64))
        val rect = Rect()
        var visited = 0

        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || visited >= maxVisited) return
            visited++

            val isVisible = try {
                node.isVisibleToUser
            } catch (_: Throwable) {
                false
            }

            if (isVisible) {
                try {
                    node.getBoundsInScreen(rect)
                    val nodeText = node.text?.toString().orEmpty()
                    val nodeDesc = node.contentDescription?.toString().orEmpty()
                    val isClickable = node.isClickable
                    val isEditable = node.isEditable
                    val isScrollable = node.isScrollable
                    val info = UiNodeInfo(
                        text = nodeText,
                        contentDescription = nodeDesc,
                        className = node.className?.toString().orEmpty(),
                        viewId = node.viewIdResourceName.orEmpty(),
                        bounds = "[${rect.left},${rect.top},${rect.right},${rect.bottom}]",
                        clickable = isClickable,
                        editable = isEditable,
                        index = 0,
                        scrollable = isScrollable,
                        enabled = node.isEnabled,
                        centerX = rect.centerX(),
                        centerY = rect.centerY(),
                    )
                    val isPriority = isClickable || isEditable || isScrollable ||
                        nodeText.isNotBlank() || nodeDesc.isNotBlank()
                    if (isPriority) {
                        priorityNodes.add(info)
                    } else if (priorityNodes.size + otherNodes.size < maxNodes) {
                        otherNodes.add(info)
                    }
                } catch (_: Throwable) {
                    // Ignore transient node state errors mid-transition.
                }
            }

            val childCount = try {
                node.childCount
            } catch (_: Throwable) {
                0
            }

            for (i in 0 until childCount) {
                if (visited >= maxVisited) break
                val child = try {
                    node.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                traverse(child)
            }
        }

        for (root in roots) {
            if (visited >= maxVisited) break
            traverse(root)
        }

        val merged = ArrayList<UiNodeInfo>(minOf(maxNodes, priorityNodes.size + otherNodes.size))
        for (item in priorityNodes) {
            if (merged.size >= maxNodes) break
            merged.add(item.copy(index = merged.size))
        }
        for (item in otherNodes) {
            if (merged.size >= maxNodes) break
            merged.add(item.copy(index = merged.size))
        }
        return activePackage to merged
    }

    suspend fun findAndPerformClick(
        textOrDesc: String? = null,
        viewId: String? = null,
        matchIndex: Int = 0,
    ): UiActionResult {
        val query = textOrDesc?.trim()?.takeIf { it.isNotEmpty() }
        val targetViewId = viewId?.trim()?.takeIf { it.isNotEmpty() }
        if (query == null && targetViewId == null) {
            return UiActionResult(success = false, message = "textOrDesc or viewId is required")
        }

        val roots = getVisibleWindowRoots()
        if (roots.isEmpty()) {
            return UiActionResult(success = false, message = "No visible accessibility windows")
        }

        val matches = ArrayList<AccessibilityNodeInfo>()
        fun collectMatches(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val isVisible = try {
                node.isVisibleToUser
            } catch (_: Throwable) {
                false
            }
            if (isVisible) {
                val nodeText = try {
                    node.text?.toString().orEmpty()
                } catch (_: Throwable) {
                    ""
                }
                val nodeDesc = try {
                    node.contentDescription?.toString().orEmpty()
                } catch (_: Throwable) {
                    ""
                }
                val nodeViewId = try {
                    node.viewIdResourceName.orEmpty()
                } catch (_: Throwable) {
                    ""
                }

                val textOk = query == null ||
                    nodeText.contains(query, ignoreCase = true) ||
                    nodeDesc.contains(query, ignoreCase = true)
                val idOk = targetViewId == null ||
                    nodeViewId.equals(targetViewId, ignoreCase = true) ||
                    nodeViewId.endsWith(":id/$targetViewId", ignoreCase = true) ||
                    nodeViewId.endsWith("/$targetViewId", ignoreCase = true) ||
                    nodeViewId.endsWith(targetViewId, ignoreCase = true)

                if (textOk && idOk) {
                    matches.add(node)
                }
            }
            val childCount = try {
                node.childCount
            } catch (_: Throwable) {
                0
            }
            for (i in 0 until childCount) {
                val child = try {
                    node.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                collectMatches(child)
            }
        }

        for (root in roots) {
            collectMatches(root)
        }

        if (matches.isEmpty()) {
            return UiActionResult(
                success = false,
                message = "No visible UI element matched text='${query.orEmpty()}' viewId='${targetViewId.orEmpty()}'",
            )
        }
        if (matchIndex < 0 || matchIndex >= matches.size) {
            return UiActionResult(
                success = false,
                message = "matchIndex $matchIndex out of bounds (${matches.size} matches)",
            )
        }

        val target = matches[matchIndex]
        val matchedInfo = buildUiNodeInfo(target, matchIndex)

        var clickableNode: AccessibilityNodeInfo? = target
        var hops = 0
        while (clickableNode != null && hops < 4) {
            val isClickable = try {
                clickableNode.isClickable
            } catch (_: Throwable) {
                false
            }
            if (isClickable) break
            clickableNode = try {
                clickableNode.parent
            } catch (_: Throwable) {
                null
            }
            hops++
        }

        val actionTarget = if (clickableNode != null && runCatching { clickableNode.isClickable }.getOrDefault(false)) {
            clickableNode
        } else {
            target
        }

        val clicked = runCatching {
            actionTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.getOrDefault(false)

        if (clicked) {
            return UiActionResult(
                success = true,
                message = "Clicked matched node via ACTION_CLICK",
                matchedNode = matchedInfo,
            )
        }

        val tapFallbackOk = tapAt(matchedInfo.centerX.toFloat(), matchedInfo.centerY.toFloat())
        return if (tapFallbackOk) {
            UiActionResult(
                success = true,
                message = "Clicked matched node via tapAt(${matchedInfo.centerX}, ${matchedInfo.centerY}) fallback",
                matchedNode = matchedInfo,
            )
        } else {
            UiActionResult(
                success = false,
                message = "Both ACTION_CLICK and gesture tapAt(${matchedInfo.centerX}, ${matchedInfo.centerY}) failed",
                matchedNode = matchedInfo,
            )
        }
    }

    fun inputTextOnField(targetHintOrNull: String?, text: String): UiActionResult {
        val hint = targetHintOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val target = if (hint != null) {
            findEditableNodeByHint(hint)
                ?: return UiActionResult(
                    success = false,
                    message = "No editable field matching '$hint' found",
                )
        } else {
            findFocusedInputNode()
                ?: return UiActionResult(
                    success = false,
                    message = "No focused or editable input field found",
                )
        }

        val matchedInfo = buildUiNodeInfo(target, 0)
        runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val setOk = runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        if (setOk) {
            return UiActionResult(
                success = true,
                message = "Entered text via ACTION_SET_TEXT",
                matchedNode = matchedInfo,
            )
        }

        val pasteOk = try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("PhoneAgentInput", text))
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }

        return if (pasteOk) {
            UiActionResult(
                success = true,
                message = "Entered text via Clipboard + ACTION_PASTE fallback",
                matchedNode = matchedInfo,
            )
        } else {
            UiActionResult(
                success = false,
                message = "Failed to enter text via ACTION_SET_TEXT and ACTION_PASTE",
                matchedNode = matchedInfo,
            )
        }
    }

    suspend fun scrollContainer(forward: Boolean): Boolean {
        val scrollableNode = findFirstVisibleScrollableNode()
        if (scrollableNode != null) {
            val action = if (forward) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            } else {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            val scrolled = runCatching { scrollableNode.performAction(action) }.getOrDefault(false)
            if (scrolled) return true
        }

        val dm = getDisplayMetrics()
        val midX = dm.widthPx / 2f
        val y70 = dm.heightPx * 0.70f
        val y30 = dm.heightPx * 0.30f
        return if (forward) {
            swipe(midX, y70, midX, y30, 350L)
        } else {
            swipe(midX, y30, midX, y70, 350L)
        }
    }

    suspend fun performLongClick(
        x: Float? = null,
        y: Float? = null,
        textOrDesc: String? = null,
    ): Boolean {
        var targetX = x
        var targetY = y
        val query = textOrDesc?.trim()?.takeIf { it.isNotEmpty() }
        if (query != null) {
            val matched = findFirstVisibleNodeByTextOrDesc(query)
            if (matched != null) {
                var longClickable: AccessibilityNodeInfo? = matched
                var hops = 0
                while (longClickable != null && hops < 4) {
                    val isLc = runCatching { longClickable.isLongClickable }.getOrDefault(false)
                    if (isLc) break
                    longClickable = runCatching { longClickable.parent }.getOrNull()
                    hops++
                }
                val actionNode = if (longClickable != null && runCatching { longClickable.isLongClickable }.getOrDefault(false)) {
                    longClickable
                } else {
                    matched
                }
                val lcOk = runCatching {
                    actionNode.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                }.getOrDefault(false)
                if (lcOk) return true

                if (targetX == null || targetY == null) {
                    val rect = Rect()
                    runCatching { matched.getBoundsInScreen(rect) }
                    targetX = rect.centerX().toFloat()
                    targetY = rect.centerY().toFloat()
                }
            }
        }

        if (targetX != null && targetY != null) {
            val path = Path().apply {
                moveTo(targetX, targetY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
            return dispatchStroke(stroke)
        }
        return false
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

    private fun getVisibleWindowRoots(): List<AccessibilityNodeInfo> {
        val roots = try {
            windows?.mapNotNull { window ->
                try {
                    window.root
                } catch (_: Throwable) {
                    null
                }
            }.orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        if (roots.isNotEmpty()) return roots
        return listOfNotNull(
            try {
                rootInActiveWindow
            } catch (_: Throwable) {
                null
            }
        )
    }

    private fun buildUiNodeInfo(node: AccessibilityNodeInfo, index: Int): UiNodeInfo {
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        return UiNodeInfo(
            text = runCatching { node.text?.toString().orEmpty() }.getOrDefault(""),
            contentDescription = runCatching { node.contentDescription?.toString().orEmpty() }.getOrDefault(""),
            className = runCatching { node.className?.toString().orEmpty() }.getOrDefault(""),
            viewId = runCatching { node.viewIdResourceName.orEmpty() }.getOrDefault(""),
            bounds = "[${rect.left},${rect.top},${rect.right},${rect.bottom}]",
            clickable = runCatching { node.isClickable }.getOrDefault(false),
            editable = runCatching { node.isEditable }.getOrDefault(false),
            index = index,
            scrollable = runCatching { node.isScrollable }.getOrDefault(false),
            enabled = runCatching { node.isEnabled }.getOrDefault(true),
            centerX = rect.centerX(),
            centerY = rect.centerY(),
        )
    }

    private fun findEditableNodeByHint(hint: String): AccessibilityNodeInfo? =
        findEditableNodeByHint(getVisibleWindowRoots(), hint)

    private fun findEditableNodeByHint(
        roots: List<AccessibilityNodeInfo>,
        hint: String,
    ): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val isVisible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (isVisible && runCatching { node.isEditable }.getOrDefault(false)) {
                val nodeText = runCatching { node.text?.toString().orEmpty() }.getOrDefault("")
                val nodeDesc = runCatching { node.contentDescription?.toString().orEmpty() }.getOrDefault("")
                val nodeHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { node.hintText?.toString().orEmpty() }.getOrDefault("")
                } else {
                    ""
                }
                val nodeViewId = runCatching { node.viewIdResourceName.orEmpty() }.getOrDefault("")
                if (nodeText.contains(hint, ignoreCase = true) ||
                    nodeDesc.contains(hint, ignoreCase = true) ||
                    nodeHint.contains(hint, ignoreCase = true) ||
                    nodeViewId.contains(hint, ignoreCase = true)
                ) {
                    return node
                }
            }
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                val found = search(runCatching { node.getChild(i) }.getOrNull())
                if (found != null) return found
            }
            return null
        }
        for (root in roots) {
            val found = search(root)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstVisibleScrollableNode(): AccessibilityNodeInfo? =
        findFirstVisibleScrollableNode(getVisibleWindowRoots())

    private fun findFirstVisibleScrollableNode(
        roots: List<AccessibilityNodeInfo>,
    ): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val isVisible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (isVisible && runCatching { node.isScrollable }.getOrDefault(false)) {
                return node
            }
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                val found = search(runCatching { node.getChild(i) }.getOrNull())
                if (found != null) return found
            }
            return null
        }
        for (root in roots) {
            val found = search(root)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstVisibleNodeByTextOrDesc(query: String): AccessibilityNodeInfo? =
        findFirstVisibleNodeByTextOrDesc(getVisibleWindowRoots(), query)

    private fun findFirstVisibleNodeByTextOrDesc(
        roots: List<AccessibilityNodeInfo>,
        query: String,
    ): AccessibilityNodeInfo? {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            val isVisible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            if (isVisible) {
                val nodeText = runCatching { node.text?.toString().orEmpty() }.getOrDefault("")
                val nodeDesc = runCatching { node.contentDescription?.toString().orEmpty() }.getOrDefault("")
                if (nodeText.contains(query, ignoreCase = true) ||
                    nodeDesc.contains(query, ignoreCase = true)
                ) {
                    return node
                }
            }
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                val found = search(runCatching { node.getChild(i) }.getOrNull())
                if (found != null) return found
            }
            return null
        }
        for (root in roots) {
            val found = search(root)
            if (found != null) return found
        }
        return null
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
