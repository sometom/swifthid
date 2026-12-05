package com.example.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Low-latency, battery-efficient custom View trackpad supporting:
 * - Single-finger cursor movement with smoothed speed-adaptive acceleration (20 ms coalesced)
 * - Single tap -> left click
 * - Long-press-and-hold -> left button drag lock
 * - Two-finger vertical swipe -> HID mouse wheel scroll
 * - Two-finger tap -> right click
 */
class TrackpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onMove: ((dx: Float, dy: Float) -> Unit)? = null
    var onScroll: ((dWheel: Float) -> Unit)? = null
    var onPrimaryTap: (() -> Unit)? = null
    var onSecondaryTap: (() -> Unit)? = null
    var onDragStateChanged: ((dragging: Boolean) -> Unit)? = null
    var onGestureStart: (() -> Unit)? = null
    var onGestureEnd: (() -> Unit)? = null
    var onDisconnectedTap: (() -> Unit)? = null

    var isInputActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    gestureHandler.removeCallbacks(longPressRunnable)
                    pendingDx = 0f
                    pendingDy = 0f
                    if (isDragLocked) {
                        isDragLocked = false
                        onDragStateChanged?.invoke(false)
                    }
                }
                invalidateGridCache()
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val moveStartSlop = touchSlop * 0.45f
    private val tapTimeoutMs = ViewConfiguration.getTapTimeout().toLong().coerceAtLeast(180L)
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(300L, 400L)

    private val cornerRadius = 24f * density
    private val dotSpacing = 22f * density
    private val dotRadius = 1.15f * density
    private val scrollPixelsPerDetent = 22f * density
    private val idleBorderStrokeWidth = 1.25f * density
    private val dragBorderStrokeWidth = 2.25f * density

    private val clipPath = Path()
    private val boundsRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = idleBorderStrokeWidth
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }

    private var primaryColor = 0
    private var borderColor = 0

    // Cached static background + dot matrix bitmap (rebuilt only on resize, theme, or active state change)
    private var cachedGridBitmap: Bitmap? = null
    private var cachedGridActive = false

    // Touch gesture state
    private var primaryPointerId = MotionEvent.INVALID_POINTER_ID
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var maxPointersDuringGesture = 0
    private var movedBeyondSlop = false
    private var hasStartedMoving = false
    private var isScrolling = false
    private var lastScrollAvgY = 0f
    private val gestureHandler = Handler(Looper.getMainLooper())
    private var isDragLocked = false
    private var lastEventTimeMs = 0L
    private var lastMoveEmitTimeMs = 0L
    private var smoothedSpeedDpPerMs = 0f
    private var pendingDx = 0f
    private var pendingDy = 0f

    private val longPressRunnable = Runnable {
        if (isInputActive &&
            primaryPointerId != MotionEvent.INVALID_POINTER_ID &&
            !movedBeyondSlop &&
            !isScrolling &&
            maxPointersDuringGesture == 1 &&
            !isDragLocked
        ) {
            isDragLocked = true
            hasStartedMoving = true
            smoothedSpeedDpPerMs = 0f
            pendingDx = 0f
            pendingDy = 0f
            lastEventTimeMs = SystemClock.uptimeMillis()
            lastMoveEmitTimeMs = lastEventTimeMs
            onDragStateChanged?.invoke(true)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    }

    // Brief tap flash state (animates only for ~280 ms on tap)
    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleStartMs = 0L
    private val rippleDurationMs = 280L

    init {
        isClickable = true
        isFocusable = true
        refreshThemeColors()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshThemeColors()
        invalidateGridCache()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        gestureHandler.removeCallbacks(longPressRunnable)
        invalidateGridCache()
        super.onDetachedFromWindow()
    }

    fun refreshThemeColors() {
        val surfaceColor = ThemeColors.resolveColor(
            context,
            com.example.R.attr.colorSurfaceContainerLow,
            0xFF1C1F24.toInt()
        )
        borderColor = ThemeColors.resolveColor(
            context,
            com.example.R.attr.colorOutlineVariant,
            0xFF3E454E.toInt()
        )
        val dotColor = ThemeColors.resolveColor(
            context,
            com.example.R.attr.colorOnSurfaceVariant,
            0xFF9BA3AE.toInt()
        )
        primaryColor = ThemeColors.resolveColor(
            context,
            com.example.R.attr.colorPrimary,
            0xFF67D4F5.toInt()
        )

        bgPaint.color = surfaceColor
        borderPaint.color = borderColor
        dotPaint.color = withAlpha(dotColor, 56)
        ripplePaint.color = primaryColor
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }

    private fun invalidateGridCache() {
        cachedGridBitmap?.recycle()
        cachedGridBitmap = null
    }

    private fun ensureGridBitmap(): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val existing = cachedGridBitmap
        if (existing != null && !existing.isRecycled && cachedGridActive == isInputActive) {
            return existing
        }

        existing?.recycle()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val offscreen = Canvas(bitmap)
        offscreen.save()
        offscreen.clipPath(clipPath)
        offscreen.drawRoundRect(boundsRect, cornerRadius, cornerRadius, bgPaint)

        dotPaint.alpha = if (isInputActive) 68 else 32
        var y = dotSpacing
        while (y < height - dotSpacing * 0.5f) {
            var x = dotSpacing
            while (x < width - dotSpacing * 0.5f) {
                offscreen.drawCircle(x, y, dotRadius, dotPaint)
                x += dotSpacing
            }
            y += dotSpacing
        }
        offscreen.restore()

        cachedGridBitmap = bitmap
        cachedGridActive = isInputActive
        return bitmap
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = dragBorderStrokeWidth * 0.5f
        boundsRect.set(inset, inset, w - inset, h - inset)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadius, cornerRadius, Path.Direction.CW)
        invalidateGridCache()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        ensureGridBitmap()?.let { bitmap ->
            canvas.drawBitmap(bitmap, 0f, 0f, null)
        }

        // Brief tap flash (animates only when a tap occurs)
        if (rippleStartMs > 0L) {
            val elapsed = SystemClock.uptimeMillis() - rippleStartMs
            if (elapsed in 0..rippleDurationMs) {
                val progress = elapsed.toFloat() / rippleDurationMs
                val r = (18f + 46f * progress) * density
                ripplePaint.alpha = ((1f - progress) * 180f).toInt().coerceIn(0, 255)
                canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawCircle(rippleX, rippleY, r, ripplePaint)
                canvas.restore()
                postInvalidateOnAnimation()
            } else {
                rippleStartMs = 0L
            }
        }

        // Crisp hairline border (highlights in primary color while drag lock is active)
        if (isDragLocked) {
            borderPaint.color = primaryColor
            borderPaint.strokeWidth = dragBorderStrokeWidth
            borderPaint.alpha = 240
        } else {
            borderPaint.color = borderColor
            borderPaint.strokeWidth = idleBorderStrokeWidth
            borderPaint.alpha = if (isInputActive) 210 else 110
        }
        canvas.drawRoundRect(boundsRect, cornerRadius, cornerRadius, borderPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)

        val now = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                if (!isInputActive) {
                    downX = event.x
                    downY = event.y
                    triggerRipple(event.x, event.y)
                    return true
                }
                onGestureStart?.invoke()
                primaryPointerId = event.getPointerId(0)
                lastX = event.x
                lastY = event.y
                downX = event.x
                downY = event.y
                downTimeMs = now
                lastEventTimeMs = now
                lastMoveEmitTimeMs = now
                maxPointersDuringGesture = 1
                movedBeyondSlop = false
                hasStartedMoving = false
                isScrolling = false
                smoothedSpeedDpPerMs = 0f
                pendingDx = 0f
                pendingDy = 0f
                gestureHandler.postDelayed(longPressRunnable, longPressTimeoutMs)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                maxPointersDuringGesture = maxOf(maxPointersDuringGesture, event.pointerCount)
                if (isInputActive && event.pointerCount == 2) {
                    flushPendingMove()
                    isScrolling = true
                    lastScrollAvgY = averageY(event)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isInputActive) return true

                if (event.pointerCount >= 2) {
                    val avgY = averageY(event)
                    val deltaY = avgY - lastScrollAvgY
                    lastScrollAvgY = avgY
                    if (!movedBeyondSlop && abs(deltaY) > touchSlop * 0.4f) {
                        movedBeyondSlop = true
                    }
                    if (isScrolling && abs(deltaY) > 0.25f) {
                        // Natural scroll direction: swipe up -> negative wheel, swipe down -> positive wheel
                        val wheelUnits = -deltaY / scrollPixelsPerDetent
                        onScroll?.invoke(wheelUnits)
                    }
                } else if (!isScrolling) {
                    val idx = event.findPointerIndex(primaryPointerId)
                    if (idx >= 0) {
                        val x = event.getX(idx)
                        val y = event.getY(idx)
                        val distFromDown = hypot(x - downX, y - downY)

                        if (!movedBeyondSlop && distFromDown > touchSlop) {
                            movedBeyondSlop = true
                            gestureHandler.removeCallbacks(longPressRunnable)
                        }

                        if (!hasStartedMoving) {
                            if (distFromDown > moveStartSlop) {
                                // Establish a clean baseline without dumping the initial slop offset
                                hasStartedMoving = true
                                movedBeyondSlop = true
                                gestureHandler.removeCallbacks(longPressRunnable)
                                lastX = x
                                lastY = y
                                lastEventTimeMs = now
                                lastMoveEmitTimeMs = now
                                smoothedSpeedDpPerMs = 0f
                            }
                        } else {
                            val rawDx = x - lastX
                            val rawDy = y - lastY
                            lastX = x
                            lastY = y

                            val dtMs = (now - lastEventTimeMs).coerceIn(8L, 45L)
                            lastEventTimeMs = now

                            val stepDistPx = hypot(rawDx, rawDy)
                            if (stepDistPx > 0.05f) {
                                val distDp = stepDistPx / density
                                val instantSpeed = (distDp / dtMs).coerceAtMost(3.0f)
                                smoothedSpeedDpPerMs = smoothedSpeedDpPerMs * 0.65f + instantSpeed * 0.35f
                                val gain = (0.95f + smoothedSpeedDpPerMs * 0.72f).coerceIn(0.95f, 2.25f)
                                val scale = (1f / density) * 1.5f * gain

                                pendingDx += rawDx * scale
                                pendingDy += rawDy * scale

                                if ((now - lastMoveEmitTimeMs) >= MOVE_COALESCE_INTERVAL_MS) {
                                    flushPendingMove()
                                    lastMoveEmitTimeMs = now
                                }
                            }
                        }
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val leavingIndex = event.actionIndex
                val leavingId = event.getPointerId(leavingIndex)
                if (leavingId == primaryPointerId) {
                    val nextIdx = if (leavingIndex == 0) 1 else 0
                    if (nextIdx < event.pointerCount) {
                        primaryPointerId = event.getPointerId(nextIdx)
                        lastX = event.getX(nextIdx)
                        lastY = event.getY(nextIdx)
                        lastEventTimeMs = now
                    }
                }
                if (event.pointerCount - 1 < 2 && maxPointersDuringGesture >= 2 && !movedBeyondSlop) {
                    if (now - downTimeMs <= tapTimeoutMs + 80L) {
                        triggerRipple(averageX(event), averageY(event))
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSecondaryTap?.invoke()
                        movedBeyondSlop = true
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                if (!isInputActive) {
                    if (hypot(event.x - downX, event.y - downY) <= touchSlop * 2f) {
                        onDisconnectedTap?.invoke()
                    }
                    performClick()
                    return true
                }

                flushPendingMove()
                onGestureEnd?.invoke()

                val wasDragLocked = isDragLocked
                if (isDragLocked) {
                    isDragLocked = false
                    onDragStateChanged?.invoke(false)
                } else if (!movedBeyondSlop &&
                    !hasStartedMoving &&
                    maxPointersDuringGesture == 1 &&
                    (now - downTimeMs) <= tapTimeoutMs
                ) {
                    triggerRipple(event.x, event.y)
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onPrimaryTap?.invoke()
                }

                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                hasStartedMoving = false
                smoothedSpeedDpPerMs = 0f
                isScrolling = false
                performClick()
                if (wasDragLocked) {
                    invalidate()
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                pendingDx = 0f
                pendingDy = 0f
                onGestureEnd?.invoke()
                val wasDragLocked = isDragLocked
                if (isDragLocked) {
                    isDragLocked = false
                    onDragStateChanged?.invoke(false)
                }
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                hasStartedMoving = false
                smoothedSpeedDpPerMs = 0f
                isScrolling = false
                if (wasDragLocked) {
                    invalidate()
                }
            }
        }
        return true
    }

    private fun flushPendingMove() {
        if (pendingDx != 0f || pendingDy != 0f) {
            onMove?.invoke(pendingDx, pendingDy)
            pendingDx = 0f
            pendingDy = 0f
        }
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    private fun triggerRipple(x: Float, y: Float) {
        rippleX = x
        rippleY = y
        rippleStartMs = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    private fun averageX(event: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += event.getX(i)
        return sum / event.pointerCount.coerceAtLeast(1)
    }

    private fun averageY(event: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until event.pointerCount) sum += event.getY(i)
        return sum / event.pointerCount.coerceAtLeast(1)
    }

    companion object {
        const val MOVE_COALESCE_INTERVAL_MS = 20L
    }
}
