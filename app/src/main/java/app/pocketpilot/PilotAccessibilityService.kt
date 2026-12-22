package app.pocketpilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs

class PilotAccessibilityService : AccessibilityService() {
    companion object {
        private const val MAX_NODES = 220
        private const val MAX_SCREENSHOT_WIDTH = 720
        private const val JPEG_QUALITY = 70
        private const val GESTURE_TIMEOUT_MS = 2_000L

        @Volatile
        var instance: PilotAccessibilityService? = null
            private set

        @Volatile
        var onScreenChanged: (() -> Unit)? = null

        fun isRunning(): Boolean = instance != null
    }

    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val settler = ScreenSettler()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        bgExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        val pkg = ev.packageName?.toString().orEmpty()
        if (pkg == packageName) return
        settler.onEvent(ev.eventType, pkg, packageName)
        if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            ev.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        ) {
            onScreenChanged?.invoke()
        }
    }

    suspend fun waitForScreenSettle(timeoutMs: Long = 900L, settleMs: Long = 140L) {
        waitForTransition(timeoutMs, settleMs)
    }

    suspend fun waitForTransition(timeoutMs: Long = 900L, debounceMs: Long = 140L): Boolean =
        settler.waitForTransition(timeoutMs, debounceMs)

    private fun AccessibilityNodeInfo.resourceSuffix(): String =
        viewIdResourceName?.substringAfter('/')?.trim().orEmpty().take(48)

    private fun descendantLabel(node: AccessibilityNodeInfo, levels: Int = 2): String {
        if (levels <= 0) return ""
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (!child.isVisibleToUser || child.isPassword) continue
            val label = child.text?.toString().orEmpty().ifBlank { child.contentDescription?.toString().orEmpty() }
            if (label.isNotBlank()) return redactSensitiveText(label.trim(), false)
            val nested = descendantLabel(child, levels - 1)
            if (nested.isNotBlank()) return nested
        }
        return ""
    }

    fun captureSnapshot(goalHint: String = ""): ScreenSnapshot? {
        val root = activeNonSelfRoot() ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val appLabel = resolveAppLabel(pkg)
        val h = resources.displayMetrics.heightPixels
        val collected = mutableListOf<UiNodeSnapshot>()
        val tempRect = Rect()
        var nextId = 1
        var sawPassword = false

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28) {
                sawPassword = true
                return
            }
            if (!node.isVisibleToUser) return
            val isPassword = node.isPassword
            if (isPassword) sawPassword = true
            if (collected.size < MAX_NODES) {
                node.getBoundsInScreen(tempRect)
                val bounds = RectBox(tempRect.left, tempRect.top, tempRect.right, tempRect.bottom)
                val rawText = node.text?.toString().orEmpty().trim()
                val rawDesc = node.contentDescription?.toString().orEmpty().trim()
                val text = when {
                    rawText.isNotEmpty() -> redactSensitiveText(rawText, isPassword)
                    node.isClickable && rawDesc.isEmpty() && !isPassword -> descendantLabel(node, minOf(2, 28 - depth))
                    else -> ""
                }
                val resourceId = node.resourceSuffix()
                val desc = if (rawDesc.isNotEmpty()) redactSensitiveText(rawDesc, isPassword) else ""
                val interactive = node.isClickable || node.isEditable || node.isScrollable
                val meaningful = interactive || resourceId.isNotEmpty() || text.isNotEmpty() || desc.isNotEmpty()
                val isRootNoise = depth == 0 && text.isEmpty() && desc.isEmpty()

                if (meaningful && !isRootNoise && bounds.isValid() && bounds.width >= 8 && bounds.height >= 8) {
                    collected += UiNodeSnapshot(
                        id = nextId++,
                        text = text.take(120),
                        contentDesc = desc.take(120),
                        className = node.className?.toString().orEmpty(),
                        clickable = node.isClickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        bounds = bounds,
                        resourceId = resourceId,
                        selected = node.isSelected || node.isChecked,
                        region = when {
                            bounds.centerY < h * 0.16 -> "T"
                            bounds.centerY > h * 0.82 -> "B"
                            else -> "M"
                        },
                    )
                }
            }
            for (i in 0 until node.childCount) {
                visit(node.getChild(i), depth + 1)
            }
        }

        visit(root, 0)
        return ScreenSnapshot(
            packageName = pkg,
            appLabel = appLabel,
            nodes = UiTreeRanker.rankAndPrune(collected, maxNodes = 30, goalHint = goalHint),
            capturedAtMs = SystemClock.elapsedRealtime(),
            hasSensitiveField = sawPassword || collected.any { "[REDACTED" in it.matchText() },
            width = resources.displayMetrics.widthPixels, height = resources.displayMetrics.heightPixels,
        )
    }

    private fun hasVisiblePasswordField(root: AccessibilityNodeInfo?, depth: Int = 0): Boolean {
        if (root == null || depth > 28) return true // fail closed on unreadable node or excessive depth
        if (!root.isVisibleToUser) return false
        if (root.isPassword) return true
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: return true // fail closed on unreadable child
            if (hasVisiblePasswordField(child, depth + 1)) return true
        }
        return false
    }

    private fun hasVisiblePasswordFieldAcrossAllWindows(): Boolean {
        val allWindows = windows ?: return true // fail closed if window list unavailable
        if (allWindows.isEmpty()) return true
        for (window in allWindows) {
            val root = window.root ?: return true // fail closed if a window root is unreadable
            if (hasVisiblePasswordField(root)) return true
        }
        return false
    }

    fun canShareWindow(pkg: String): Boolean {
        if (getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) return false
        val visible = windows ?: return false
        val apps = visible.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
        val app = apps.singleOrNull() ?: return false
        if (!app.isActive || app.root?.packageName?.toString() != pkg) return false
        return visible.none {
            if (it.layer <= app.layer || it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) false
            else when (it.root?.packageName?.toString()) {
                packageName -> false
                "com.android.systemui" -> {
                    val b = Rect()
                    it.getBoundsInScreen(b)
                    b.bottom > resources.displayMetrics.heightPixels * 0.09f &&
                        b.top < resources.displayMetrics.heightPixels * 0.96f
                }
                else -> true
            }
        }
    }

    suspend fun captureScreenshotBase64(maskBars: Boolean = false): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (hasVisiblePasswordFieldAcrossAllWindows()) return null
        return suspendCancellableCoroutine { continuation ->
            runCatching {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    bgExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val b64 = runCatching {
                                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                                try {
                                    if (hw == null) return@runCatching null
                                    val soft = hw.copy(Bitmap.Config.ARGB_8888, maskBars) ?: return@runCatching null
                                    try {
                                        if (maskBars) {
                                            val canvas = android.graphics.Canvas(soft)
                                            val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK }
                                            val w = soft.width.toFloat()
                                            val h = soft.height.toFloat()
                                            canvas.drawRect(0f,0f,w,h*0.09f,paint)
                                            canvas.drawRect(0f,h*0.96f,w,h,paint)
                                            windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                                                .forEach { window ->
                                                    val keyboard = Rect()
                                                    window.getBoundsInScreen(keyboard)
                                                    canvas.drawRect(keyboard,paint)
                                                }
                                        }
                                        val scaled = if (soft.width > MAX_SCREENSHOT_WIDTH) {
                                            val ratio = MAX_SCREENSHOT_WIDTH.toFloat() / soft.width
                                            val newH = maxOf(1, (soft.height * ratio).toInt())
                                            Bitmap.createScaledBitmap(soft, MAX_SCREENSHOT_WIDTH, newH, true)
                                        } else {
                                            soft
                                        }
                                        try {
                                            val out = ByteArrayOutputStream()
                                            if (!scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                                                return@runCatching null
                                            }
                                            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                        } finally {
                                            if (scaled !== soft) scaled.recycle()
                                        }
                                    } finally {
                                        soft.recycle()
                                    }
                                } finally {
                                    hw?.recycle()
                                    result.hardwareBuffer.close()
                                }
                            }.getOrNull()
                            if (continuation.isActive) continuation.resume(b64)
                        }

                        override fun onFailure(errorCode: Int) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    },
                )
            }.onFailure {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    suspend fun performClick(
        expectedPackage: String,
        expectedLabel: String,
        expectedBounds: RectBox,
        expectedResourceId: String = "",
    ): Boolean {
        val root = activeNonSelfRoot() ?: return false
        if (expectedPackage.isBlank() || root.packageName?.toString() != expectedPackage) return false
        val target = findCurrentNode(root, expectedLabel, expectedBounds, requireEditable = false, expectedResourceId = expectedResourceId) ?: return false
        val currentRect = Rect()
        target.getBoundsInScreen(currentRect)

        var cursor: AccessibilityNodeInfo? = target
        repeat(5) {
            val node = cursor ?: return@repeat
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cursor = node.parent
        }
        val cx = currentRect.centerX().toFloat()
        val cy = currentRect.centerY().toFloat()
        if (cx <= 0f || cy <= 0f) return false
        val path = Path().apply { moveTo(cx, cy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun performSetText(
        expectedPackage: String,
        expectedLabel: String,
        expectedBounds: RectBox,
        text: String,
        expectedResourceId: String = "",
    ): Boolean {
        val root = activeNonSelfRoot() ?: return false
        if (expectedPackage.isBlank() || root.packageName?.toString() != expectedPackage) return false
        val target = findCurrentNode(root, expectedLabel, expectedBounds, requireEditable = true, expectedResourceId = expectedResourceId) ?: return false
        if (!target.isFocused) {
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (target.isClickable) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        if (!target.refresh() || target.isPassword || !target.isEditable ||
            activeNonSelfRoot()?.packageName?.toString() != expectedPackage) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    suspend fun performScroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val (startY, endY) = if (direction.equals("up", true)) {
            dm.heightPixels * 0.25f to dm.heightPixels * 0.72f
        } else {
            dm.heightPixels * 0.72f to dm.heightPixels * 0.25f
        }
        val path = Path().apply {
            if (direction == "left" || direction == "right") {
                val start = if (direction == "left") 0.78f else 0.22f
                moveTo(dm.widthPixels * start,dm.heightPixels * 0.5f)
                lineTo(dm.widthPixels * (1f-start),dm.heightPixels * 0.5f)
            } else {
                moveTo(x, startY)
                lineTo(x, endY)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 280L)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun performSystemAction(action: String): Boolean = when (action.lowercase()) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        else -> false
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean {
        return withTimeoutOrNull(GESTURE_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val accepted = runCatching {
                    dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (continuation.isActive) continuation.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (continuation.isActive) continuation.resume(false)
                            }
                        },
                        null,
                    )
                }.getOrDefault(false)
                if (!accepted && continuation.isActive) {
                    continuation.resume(false)
                }
            }
        } ?: false
    }

    private fun activeNonSelfRoot(): AccessibilityNodeInfo? {
        val primary = rootInActiveWindow
        if (primary != null && primary.packageName?.toString() != packageName) return primary
        return windows
            ?.asSequence()
            ?.mapNotNull { it.root }
            ?.firstOrNull { root ->
                val pkg = root.packageName?.toString().orEmpty()
                pkg.isNotEmpty() && pkg != packageName && pkg != "com.android.systemui"
            }
    }

    private fun findCurrentNode(
        root: AccessibilityNodeInfo,
        expectedLabel: String,
        expectedBounds: RectBox,
        requireEditable: Boolean,
        expectedResourceId: String = "",
    ): AccessibilityNodeInfo? {
        val cleanExpected = expectedLabel.trim().lowercase()
        val shortExpected = cleanExpected.substringBefore(',').trim()
        val cleanResId = expectedResourceId.substringAfterLast('/').trim().lowercase()
        if (cleanExpected.isEmpty() && cleanResId.isEmpty()) return null
        val rect = Rect()
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = Int.MIN_VALUE
        var ambiguous = false

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28 || !node.isVisibleToUser) return
            if (!node.isPassword && node.isEnabled && (!requireEditable || node.isEditable)) {
                node.getBoundsInScreen(rect)
                if (rect.right > rect.left && rect.bottom > rect.top) {
                    val dist = abs(rect.centerX() - expectedBounds.centerX) + abs(rect.centerY() - expectedBounds.centerY)
                    if (dist <= 350) {
                        val idMatch = cleanResId.isNotEmpty() && node.resourceSuffix().lowercase() == cleanResId
                        val text = node.text?.toString().orEmpty().trim()
                        val desc = node.contentDescription?.toString().orEmpty().trim()
                        val labels = if (cleanExpected.isEmpty() || node.isPassword) emptyList() else buildList {
                            add(redactSensitiveText(text, false).lowercase())
                            add(redactSensitiveText(desc, false).lowercase())
                            if (node.isClickable && node.childCount > 0) {
                                add(descendantLabel(node, minOf(2, 28 - depth)).lowercase())
                            }
                        }
                        val exact = cleanExpected in labels
                        val labelMatch = exact || (shortExpected.isNotEmpty() &&
                            labels.any { it.substringBefore(',').trim() == shortExpected })
                        if (labelMatch || (idMatch && (cleanExpected == cleanResId || cleanExpected.isBlank()))) {
                            val score = (if (idMatch && labelMatch) 1000 else 0) + (if (exact) 40 else 0) +
                                (if (node.isClickable) 20 else 0) - dist
                            if (score > bestScore) {
                                bestScore = score
                                bestNode = node
                                ambiguous = false
                            } else if (score == bestScore && node != bestNode) {
                                ambiguous = true
                            }
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)
        return if (ambiguous) null else bestNode
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return ""
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }
}
