package app.pocketpilot

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class SkydiveOverlay(
    private val context: Context,
    private val onModeChange: (SkydiveMode) -> Unit,
    private val onLiveToggle: () -> Unit,
    private val onMicTap: () -> Unit,
    private val onSeeScreen: () -> Unit,
    private val onConfirm: () -> Unit,
    private val onCancelPending: () -> Unit,
    private val onStopAll: () -> Unit,
    private val onCloseService: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density

    private var islandRoot: LinearLayout? = null
    private var islandDot: View? = null
    private var islandLabel: TextView? = null
    private var micLiveBtn: Button? = null
    private var stopBtn: Button? = null
    private var confirmContainer: LinearLayout? = null
    private var confirmPromptView: TextView? = null
    private var confirmBtn: Button? = null
    private var highlightView: HighlightOverlayView? = null

    private var currentMode = SkydiveMode.DO
    private var isLive = false
    private var isListening = false
    private var isWorking = false
    private var confirmVisible = false
    private var lastStatusText = "Ready"
    private var shimmerAnimator: ObjectAnimator? = null

    private fun dp(v: Int): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private fun roundedBg(
        fill: Int,
        stroke: Int = 0,
        strokeWidthDp: Float = 0f,
        radiusDp: Float = 999f,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dpf(radiusDp)
        setColor(fill)
        if (strokeWidthDp > 0f) setStroke(maxOf(1, dpf(strokeWidthDp).toInt()), stroke)
    }

    private fun dotBg(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun statusDotColor(): Int = when {
        isWorking || isListening -> Color.parseColor("#FFA855F7")
        isLive -> Color.parseColor("#FF22C55E")
        else -> Color.parseColor("#FF38BDF8")
    }

    fun showBubble() {
        ensureIsland()
    }

    fun showPanel() {
        ensureIsland()
    }

    private fun ensureIsland() {
        if (islandRoot != null) {
            refreshIndicators()
            return
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(
                fill = Color.parseColor("#F7000000"),
                stroke = Color.parseColor("#38FFFFFF"),
                strokeWidthDp = 1f,
                radiusDp = 999f,
            )
            setPadding(dp(11), dp(5), dp(6), dp(5))
            elevation = dpf(10f)
            contentDescription = "PocketPilot Dynamic Island"
            setOnLongClickListener {
                onCloseService()
                true
            }
        }

        // Single sleek 2-button Dynamic Island row: [dot] [status] [Live/Mic] [Stop]
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(context).apply {
            background = dotBg(statusDotColor())
        }
        islandDot = dot

        val label = TextView(context).apply {
            text = compactIslandText(lastStatusText)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            minWidth = dp(82)
            maxWidth = dp(164)
            setPadding(dp(8), 0, dp(8), 0)
        }
        islandLabel = label
        label.setOnClickListener {
            val expanded = label.maxLines == 6
            label.setSingleLine(expanded)
            label.maxLines = if (expanded) 1 else 6
            label.text = if (expanded) compactIslandText(lastStatusText) else lastStatusText
        }

        val liveToggle = pillButton("Mic") { onLiveToggle() }.apply {
            contentDescription = "Toggle continuous voice listening"
        }
        micLiveBtn = liveToggle

        val stop = pillButton("■") { onStopAll() }.apply {
            background = roundedBg(Color.parseColor("#FFDC2626"))
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            textSize = 10f
            contentDescription = "Stop listening and actions"
        }
        stopBtn = stop

        topRow.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)))
        topRow.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(liveToggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(26)).apply {
            rightMargin = dp(5)
        })
        topRow.addView(stop, LinearLayout.LayoutParams(dp(26), dp(26)))

        // Confirm / Cancel drawer — hidden unless a sensitive action needs approval
        val cContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(2), dp(6), dp(2), dp(2))
        }
        val promptView = TextView(context).apply {
            setTextColor(Color.parseColor("#E6EBF5FF"))
            textSize = 11.5f
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(2), 0, dp(2), dp(6))
        }
        confirmPromptView = promptView

        val cButtons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancelBtn = pillButton("Cancel") {
            hideConfirm()
            onCancelPending()
        }.apply {
            background = roundedBg(Color.parseColor("#FF1C1C1E"), Color.parseColor("#33FFFFFF"), 0.8f)
            setTextColor(Color.parseColor("#CCFFFFFF"))
        }
        val cBtn = pillButton("Confirm") {
            hideConfirm()
            onConfirm()
        }.apply {
            background = roundedBg(Color.parseColor("#FF16A34A"))
            setTextColor(Color.WHITE)
        }
        confirmBtn = cBtn
        cButtons.addView(cancelBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(26)).apply {
            rightMargin = dp(6)
        })
        cButtons.addView(cBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(26)))

        cContainer.addView(promptView)
        cContainer.addView(cButtons)
        confirmContainer = cContainer

        root.addView(topRow)
        root.addView(cContainer)

        val maxW = minOf((context.resources.displayMetrics.widthPixels * 0.84f).toInt(), dp(308))
        val params = WindowManager.LayoutParams(
            maxW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(8)
        }

        val added = runCatching { wm.addView(root, params) }.isSuccess
        if (added) {
            islandRoot = root
            applyContainerShape()
            updateShimmer()
            refreshIndicators()
        }
    }

    private fun applyContainerShape() {
        val root = islandRoot ?: return
        root.background = roundedBg(
            fill = Color.parseColor("#F7000000"),
            stroke = Color.parseColor("#38FFFFFF"),
            strokeWidthDp = 1f,
            radiusDp = if (confirmVisible) 22f else 999f,
        )
        if (confirmVisible) {
            root.setPadding(dp(12), dp(8), dp(12), dp(8))
        } else {
            root.setPadding(dp(11), dp(5), dp(6), dp(5))
        }
    }

    fun setMode(mode: SkydiveMode) {
        currentMode = mode
    }

    fun setStatus(text: String, expandIfHidden: Boolean = false) {
        lastStatusText = text.ifBlank { "Ready" }
        if (islandRoot == null && expandIfHidden) ensureIsland()
        islandLabel?.text = compactIslandText(lastStatusText)
    }

    fun setLiveActive(active: Boolean) {
        isLive = active
        refreshIndicators()
    }

    fun setListening(listening: Boolean) {
        isListening = listening
        refreshIndicators()
    }

    fun setWorking(working: Boolean) {
        isWorking = working
        updateShimmer()
        refreshIndicators()
    }

    private fun updateShimmer() {
        val label = islandLabel
        if (isWorking && label != null) {
            if (shimmerAnimator?.isRunning == true) return
            shimmerAnimator?.cancel()
            label.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            shimmerAnimator = ObjectAnimator.ofFloat(label, View.ALPHA, 1f, 0.45f, 1f).apply {
                duration = 1_400L
                repeatCount = ObjectAnimator.INFINITE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        } else {
            stopShimmer()
        }
    }

    private fun stopShimmer() {
        shimmerAnimator?.cancel()
        shimmerAnimator = null
        islandLabel?.apply {
            alpha = 1f
            setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun refreshIndicators() {
        islandDot?.background = dotBg(statusDotColor())
        val activeVoice = isLive || isListening
        micLiveBtn?.text = if (activeVoice) "Live●" else "Mic"
        micLiveBtn?.background = roundedBg(
            when {
                isWorking || isListening -> Color.parseColor("#FF9333EA")
                isLive -> Color.parseColor("#FF16A34A")
                else -> Color.parseColor("#FF2563EB")
            },
        )
        micLiveBtn?.setTextColor(Color.WHITE)
        islandLabel?.text = compactIslandText(lastStatusText)
        stopBtn?.alpha = if (activeVoice || isWorking || confirmVisible) 1f else 0.85f
    }

    private fun compactIslandText(text: String): String {
        val clean = text.replace('\n', ' ').trim()
        return when {
            clean.startsWith("…") -> clean.take(28)
            isListening && (clean.isEmpty() || clean.equals("Ready", true)) -> "Listening…"
            clean.isEmpty() || clean.equals("Ready", true) -> if (isLive) "Listening…" else "PocketPilot"
            else -> clean.take(28)
        }
    }

    fun showConfirm(buttonLabel: String, prompt: String) {
        ensureIsland()
        confirmVisible = true
        lastStatusText = "Confirm?"
        islandLabel?.text = "Confirm?"
        confirmPromptView?.text = prompt
        confirmBtn?.text = buttonLabel
        confirmContainer?.apply {
            animate().cancel()
            alpha = 0f
            translationY = -dpf(6f)
            visibility = View.VISIBLE
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        applyContainerShape()
        refreshIndicators()
    }

    fun hideConfirm() {
        confirmVisible = false
        confirmContainer?.apply {
            animate().cancel()
            alpha = 1f
            translationY = 0f
            visibility = View.GONE
        }
        applyContainerShape()
        refreshIndicators()
    }

    fun showHighlight(bounds: RectBox, instruction: String) {
        clearHighlight()
        if (!bounds.isValid()) return
        val view = HighlightOverlayView(context, bounds, instruction)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching {
            wm.addView(view, params)
            highlightView = view
        }
    }

    fun clearHighlight() {
        highlightView?.let { runCatching { wm.removeView(it) } }
        highlightView = null
    }

    fun destroy() {
        stopShimmer()
        confirmContainer?.animate()?.cancel()
        isWorking = false
        clearHighlight()
        islandRoot?.let { runCatching { wm.removeView(it) } }
        islandRoot = null
        islandDot = null
        islandLabel = null
        micLiveBtn = null
        stopBtn = null
        confirmContainer = null
        confirmPromptView = null
        confirmBtn = null
        confirmVisible = false
    }

    private fun pillButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(10), dp(1), dp(10), dp(1))
        setOnClickListener { onClick() }
    }
}

private class HighlightOverlayView(
    context: Context,
    private val target: RectBox,
    private val instruction: String,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val pad = 6f * density
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#5538BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 7f * density
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF7DD3FC")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2038BDF8")
        style = Paint.Style.FILL
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5000000")
        style = Paint.Style.FILL
    }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#44FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11.5f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = RectF(
            target.left - pad,
            target.top - pad,
            target.right + pad,
            target.bottom + pad,
        )
        val corner = 14f * density
        canvas.drawRoundRect(rect, corner, corner, fillPaint)
        canvas.drawRoundRect(rect, corner, corner, glowPaint)
        canvas.drawRoundRect(rect, corner, corner, borderPaint)

        val label = instruction.take(56)
        if (label.isNotBlank()) {
            val hPad = 12f * density
            val vPad = 6f * density
            val textW = textPaint.measureText(label)
            val maxW = width - 28f * density
            val pillW = minOf(textW + hPad * 2f, maxW)
            val pillH = textPaint.textSize + vPad * 2f

            val pillLeft = (rect.centerX() - pillW / 2f).coerceIn(14f * density, width - pillW - 14f * density)
            val belowTop = rect.bottom + 8f * density
            val pillTop = if (belowTop + pillH <= height - 24f * density) {
                belowTop
            } else {
                (rect.top - pillH - 8f * density).coerceAtLeast(20f * density)
            }
            val pillRect = RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillPaint)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillBorderPaint)

            val clipped = if (textW + hPad * 2f > pillW) {
                label.take(maxOf(8, (label.length * ((pillW - hPad * 2f) / textW)).toInt() - 1)) + "…"
            } else {
                label
            }
            val textX = pillRect.left + hPad
            val textY = pillRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(clipped, textX, textY, textPaint)
        }
    }
}
