package com.example.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Low-latency custom View trackpad supporting:
 * - Single-finger cursor movement with smoothed speed-adaptive acceleration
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
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }

    private var activeGlowColor = 0
    private var primaryColor = 0
    private var borderColor = 0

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

    // Visual ripple state
    private data class TouchSpot(val x: Float, val y: Float)
    private val activeSpots = mutableListOf<TouchSpot>()
    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleStartMs = 0L
    private var rippleDurationMs = 280L

    init {
        isClickable = true
        isFocusable = true
        refreshThemeColors()
    }

    override fun onDetachedFromWindow() {
        gestureHandler.removeCallbacks(longPressRunnable)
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
        activeGlowColor = withAlpha(primaryColor, 58)

        bgPaint.color = surfaceColor
        borderPaint.color = borderColor
        dotPaint.color = withAlpha(dotColor, 56)
        ripplePaint.color = primaryColor
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = dragBorderStrokeWidth * 0.5f
        boundsRect.set(inset, inset, w - inset, h - inset)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadius, cornerRadius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        refreshThemeColors()

        canvas.save()
        canvas.clipPath(clipPath)

        // Surface fill
        canvas.drawRoundRect(boundsRect, cornerRadius, cornerRadius, bgPaint)

        // Precision dot matrix
        dotPaint.alpha = if (isInputActive) 68 else 32
        var y = dotSpacing
        while (y < height - dotSpacing * 0.5f) {
            var x = dotSpacing
            while (x < width - dotSpacing * 0.5f) {
                canvas.drawCircle(x, y, dotRadius, dotPaint)
                x += dotSpacing
            }
            y += dotSpacing
        }

        // Active finger radial glow
        if (activeSpots.isNotEmpty()) {
            val radius = (if (isDragLocked) 88f else 72f) * density
            for (spot in activeSpots) {
                glowPaint.shader = RadialGradient(
                    spot.x,
                    spot.y,
                    radius,
                    intArrayOf(activeGlowColor, 0x00000000),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawCircle(spot.x, spot.y, radius, glowPaint)
            }
        }

        // Tap ripple
        val now = SystemClock.uptimeMillis()
        val elapsed = now - rippleStartMs
        if (rippleStartMs > 0L && elapsed in 0..rippleDurationMs) {
            val progress = elapsed.toFloat() / rippleDurationMs
            val r = (18f + 46f * progress) * density
            ripplePaint.alpha = ((1f - progress) * 180f).toInt().coerceIn(0, 255)
            canvas.drawCircle(rippleX, rippleY, r, ripplePaint)
            postInvalidateOnAnimation()
        }

        canvas.restore()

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
        updateActiveSpots(event)

        val now = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                if (!isInputActive) {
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
                invalidate()
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                maxPointersDuringGesture = maxOf(maxPointersDuringGesture, event.pointerCount)
                if (isInputActive && event.pointerCount == 2) {
                    flushPendingMove()
                    isScrolling = true
                    lastScrollAvgY = averageY(event)
                }
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isInputActive) return true

                if (event.pointerCount >= 2) {
                    val avgY = averageY(event)
                    val deltaY = avgY - lastScrollAvgY
                    lastScrollAvgY = avgY
                    if (!movedBeyondSlop && kotlin.math.abs(deltaY) > touchSlop * 0.4f) {
                        movedBeyondSlop = true
                    }
                    if (isScrolling && kotlin.math.abs(deltaY) > 0.25f) {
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
                invalidate()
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
                invalidate()
            }

            MotionEvent.ACTION_UP -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                activeSpots.clear()
                if (!isInputActive) {
                    if (hypot(event.x - downX, event.y - downY) <= touchSlop * 2f) {
                        onDisconnectedTap?.invoke()
                    }
                    performClick()
                    invalidate()
                    return true
                }

                flushPendingMove()
                onGestureEnd?.invoke()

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
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                gestureHandler.removeCallbacks(longPressRunnable)
                activeSpots.clear()
                pendingDx = 0f
                pendingDy = 0f
                onGestureEnd?.invoke()
                if (isDragLocked) {
                    isDragLocked = false
                    onDragStateChanged?.invoke(false)
                }
                primaryPointerId = MotionEvent.INVALID_POINTER_ID
                hasStartedMoving = false
                smoothedSpeedDpPerMs = 0f
                isScrolling = false
                invalidate()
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

    private fun updateActiveSpots(event: MotionEvent) {
        activeSpots.clear()
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            return
        }
        for (i in 0 until event.pointerCount) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && i == event.actionIndex) {
                continue
            }
            activeSpots.add(TouchSpot(event.getX(i), event.getY(i)))
        }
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

    private companion object {
        const val MOVE_COALESCE_INTERVAL_MS = 8L
    }
}
