package com.dannycom888.myreading.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.animation.TimeInterpolator
import android.view.animation.PathInterpolator
import com.dannycom888.myreading.model.CurlEasing
import com.dannycom888.myreading.model.CurlGeometry
import com.dannycom888.myreading.model.CurlGesture
import com.dannycom888.myreading.model.CurlPoint
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Simulated page-curl overlay for the text reader （仿真翻页）. Sits on
 * top of the page TextView and draws ONLY while a turn gesture or its
 * completion/spring-back animation is running; the host renders page
 * bitmaps from the same pagination the TextView uses, so the page seen
 * mid-gesture is always the page the gesture started from / lands on.
 *
 * Touch-anchored soft curl (see [CurlGeometry]), Moon+ style: the
 * anchor is chosen by where the finger went down — near the top or
 * bottom of an edge the sheet peels from that corner (diagonal
 * roll), mid-edge it rolls from the edge point at the grab height.
 * The roll axis is perpendicular to the live drag vector, so the
 * fold tilts as the finger pushes. The sheet wraps a cylinder
 * instead of folding flat: it is drawn as a bitmap mesh warped
 * through the arc mapping, shaded per-vertex, with the page's back
 * (paper + faded mirrored print) overlaid where the sheet has
 * rolled past vertical.
 *
 * Gestures mirror the classic reader zones: drag left = next page,
 * drag right = previous page, tap left/right thirds = animated turn
 * (anchored at the bottom corner), tap centre = host menu.
 * Releasing a drag with the finger past the middle completes the
 * turn; before that the sheet settles back to its anchor. A quick
 * FLICK (v1.0.7) overrides the distance rule in both directions:
 * a short flick in the turn direction completes the turn even
 * from a few centimetres of travel ("只要手指拨一下，它就翻过去了"),
 * and a flick back cancels it — see [CurlGesture] for the pure
 * decisions and [CurlEasing] for the lift-then-fall completion
 * profile (the page accelerates as it falls, no crawling tail).
 */
class PageCurlView(context: Context) : View(context) {

    interface Host {
        fun canTurn(dir: Int): Boolean
        /** (chapter, page) a turn in [dir] would land on, or null. */
        fun peekTargetPage(dir: Int): Pair<Int, Int>?
        /** The page currently on screen, as a bitmap. */
        fun snapshotCurrentPage(): Bitmap?
        /** Render an arbitrary (chapter, page) to a bitmap. */
        fun renderPage(chapter: Int, page: Int): Bitmap?
        fun commitTurn(target: Pair<Int, Int>)
        fun onCenterTap()

        /**
         * A tap at (x, y) in this view's coordinates (v1.0.14).
         * Return true to take the tap over completely — no curl
         * turn, no [onCenterTap]. The image reader uses this to
         * disambiguate single vs double taps itself (its double-tap
         * zooms, which a plain tap-turn would pre-empt). Default
         * false: the classic zones apply (the text reader).
         */
        fun onTap(x: Float, y: Float): Boolean = false

        /**
         * A still long-press on the page (v1.0.8): the visible page
         * here is a bitmap, so the host drops into text-selection
         * mode (plain text page) and the curl view hides. Carries
         * the press point (the DOWN coordinates, in this view's
         * space) so the host can select the word under the finger
         * immediately — one long-press is the whole gesture
         * (v1.0.10).
         */
        fun onLongPressSelect(x: Float, y: Float)
    }

    var host: Host? = null

    /** Colour of the turning page's back (the theme's paper colour). */
    var backTint: Int = 0xFFF6F0DB.toInt()

    /**
     * Multi-touch escape (v1.0.14, image reader pinch zoom): when
     * set, a second finger landing hands the REST of the gesture
     * stream to this handler (any pending/dragging curl turn is
     * settled first). Null — the text reader — keeps the classic
     * single-finger-only behaviour.
     */
    var multiTouchEscape: ((MotionEvent) -> Boolean)? = null

    /** True while the stream is forwarded to [multiTouchEscape]. */
    private var escaped = false

    /**
     * Programmatic tap turn (v1.0.14): a host that took taps over
     * via [Host.onTap] calls this once a tap is confirmed single.
     */
    fun tapTurnAnimated(d: Int) = tapTurn(d)

    private enum class State { IDLE, PENDING, DRAGGING, DEAD, ANIMATING }

    private var state = State.IDLE
    private var frontBmp: Bitmap? = null
    private var underBmp: Bitmap? = null
    private var dir = 0
    private var target: Pair<Int, Int>? = null
    private var anchor = CurlPoint(0f, 0f)
    private var touchPt = CurlPoint(0f, 0f)
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var animator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null

    /**
     * Still-press detector for text selection: posted on DOWN,
     * cancelled by any drag or release. When it fires the gesture is
     * swallowed (state DEAD) so the lift that follows cannot also
     * count as a tap/flick, and the host switches to selection mode.
     */
    private val longPressRunnable = Runnable {
        if (state == State.PENDING) {
            state = State.DEAD
            host?.onLongPressSelect(downX, downY)
        }
    }

    private companion object {
        const val LONG_PRESS_MS = 500L
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun touchSlop(): Float = dp(10f)

    /** Flick velocity threshold: ~275 dp/s — a light flick commits. */
    private fun flingVelocityPx(): Float = dp(275f)

    /** Minimum travel for an up-without-drag gesture to count as a flick. */
    private fun minFlickTravelPx(): Float = dp(24f)

    // ------------------------------------------------------------ gesture

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (escaped) {
            // The stream belongs to the multi-touch escape handler
            // (pinch zoom) until the last finger lifts.
            val handled = multiTouchEscape?.invoke(event) ?: true
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                escaped = false
                state = State.IDLE
            }
            return handled
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                val escape = multiTouchEscape
                if (escape != null && state != State.ANIMATING) {
                    // A second finger: settle the curl side (a live
                    // drag springs back via cleanup) and hand the
                    // stream over. Mid-ANIMATION pinches are simply
                    // ignored — the turn lands within ~0.5 s.
                    removeCallbacks(longPressRunnable)
                    velocityTracker?.recycle()
                    velocityTracker = null
                    if (state == State.DRAGGING) cleanup()
                    escaped = true
                    return escape.invoke(event)
                }
                return true
            }
            MotionEvent.ACTION_DOWN -> {
                if (state == State.ANIMATING) finishAnimationNow()
                downX = event.x
                downY = event.y
                downTime = event.downTime
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                state = State.PENDING
                // Selection long-press: fires only if the finger is
                // still down and has not become a drag by then.
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, LONG_PRESS_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                when (state) {
                    State.PENDING -> {
                        if (hypot(event.x - downX, event.y - downY) > touchSlop()) {
                            removeCallbacks(longPressRunnable)
                            val d = if (event.x < downX) 1 else -1
                            state = if (beginTurn(d, downY)) State.DRAGGING else State.DEAD
                            if (state == State.DRAGGING) updateDrag(event.x, event.y)
                        }
                    }
                    State.DRAGGING -> updateDrag(event.x, event.y)
                    else -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val (vx, vy) = effectiveVelocity(event)
                when (state) {
                    State.PENDING -> {
                        // A flick that lifted before it ever became a
                        // drag still turns the page; anything else is
                        // a tap in one of the classic zones.
                        val flick = CurlGesture.flickDirection(
                            event.x - downX, event.y - downY, vx, vy,
                            minFlickTravelPx(), flingVelocityPx(),
                        )
                        if (flick != 0) {
                            flickTurn(flick, event.x, event.y)
                        } else if (host?.onTap(downX, downY) == true) {
                            // Host took the tap (image reader's
                            // single/double-tap disambiguation).
                        } else {
                            val third = width / 3f
                            when {
                                downX < third -> tapTurn(-1)
                                downX > width - third -> tapTurn(1)
                                else -> host?.onCenterTap()
                            }
                        }
                        if (state == State.PENDING) state = State.IDLE
                    }
                    State.DRAGGING -> {
                        when (
                            CurlGesture.dragRelease(
                                dir, event.x, width.toFloat(), vx, vy, flingVelocityPx()
                            )
                        ) {
                            CurlGesture.Release.COMPLETE -> {
                                val dest = farTarget()
                                animateTouch(
                                    dest, commit = true,
                                    durationMs = completionDuration(),
                                    interpolator = fallInterpolator,
                                )
                            }
                            CurlGesture.Release.SPRING_BACK -> {
                                animateTouch(
                                    anchor, commit = false,
                                    durationMs = settleDuration(anchor, 300, 460),
                                    interpolator = easeOutSoft,
                                )
                            }
                        }
                    }
                    else -> state = State.IDLE
                }
                velocityTracker?.recycle()
                velocityTracker = null
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                velocityTracker?.recycle()
                velocityTracker = null
                if (state == State.DRAGGING) {
                    animateTouch(
                        anchor, commit = false,
                        durationMs = settleDuration(anchor, 300, 460),
                        interpolator = easeOutSoft,
                    )
                } else {
                    state = State.IDLE
                }
                return true
            }
        }
        return true
    }

    /**
     * Release velocity in px/s from the tracker. A very short flick
     * can leave the tracker with too few samples (it reports 0);
     * fall back to the gesture's average velocity so a genuine
     * quick "拨一下" still registers.
     */
    private fun effectiveVelocity(event: MotionEvent): Pair<Float, Float> {
        var vx = velocityTracker?.xVelocity ?: 0f
        var vy = velocityTracker?.yVelocity ?: 0f
        if (vx == 0f && vy == 0f) {
            val dt = (event.eventTime - downTime).coerceAtLeast(1L)
            vx = (event.x - downX) / dt * 1000f
            vy = (event.y - downY) / dt * 1000f
        }
        return vx to vy
    }

    /**
     * The geometry's touch point is the anchor displaced by the
     * finger's travel from the grab point, so the peel grows exactly
     * with the drag (and the roll axis follows the drag direction)
     * no matter where on the edge the finger landed.
     */
    private fun updateDrag(x: Float, y: Float) {
        touchPt = CurlPoint(
            (anchor.x + (x - downX)).coerceIn(-width * 0.45f, width * 1.45f),
            (anchor.y + (y - downY)).coerceIn(-height * 0.2f, height * 1.2f),
        )
        invalidate()
    }

    /**
     * Ease for SPRING-BACK only: a cubic ease-out — the sheet
     * settles back onto its page and decelerates into place.
     */
    private val easeOutSoft = PathInterpolator(0.215f, 0.61f, 0.355f, 1f)

    /**
     * Ease for COMPLETING turns (drag release, flick, tap): the
     * lift-then-fall profile of [CurlEasing] — gentle off the stack,
     * then the page accelerates as it falls past the tipping point.
     * No crawling ease-out tail ("快翻过去的时候动画太慢").
     */
    private val fallInterpolator = TimeInterpolator { CurlEasing.fallEase(it) }

    /**
     * Settle duration scaled by the horizontal distance the touch
     * point still has to travel, clamped to [minMs, maxMs]: a
     * nearly-done turn lands at the floor, a full sweep gets the
     * full heavy arc.
     */
    private fun settleDuration(to: CurlPoint, minMs: Long, maxMs: Long): Long {
        val frac = (kotlin.math.abs(to.x - touchPt.x) / maxOf(1f, width.toFloat()))
            .coerceIn(0f, 1f)
        return minMs + ((maxMs - minMs) * frac).toLong()
    }

    /**
     * Completion duration: scaled by the distance the touch point
     * still has to travel, but always snappy — a partial completion
     * finishes in at most ~320 ms now that the easing accelerates
     * into the landing instead of crawling.
     */
    private fun completionDuration(): Long {
        val dest = farTarget()
        val frac = (kotlin.math.abs(dest.x - touchPt.x) / maxOf(1f, width.toFloat()))
            .coerceIn(0f, 1f)
        return 140L + (180f * frac).toLong()
    }

    /** Where the touch point flies to when a turn completes. */
    private fun farTarget(): CurlPoint {
        val w = width.toFloat()
        return if (dir > 0) {
            CurlPoint(-w * 0.3f, touchPt.y)
        } else {
            CurlPoint(w * 1.3f, touchPt.y)
        }
    }

    private fun tapTurn(d: Int) {
        if (host?.canTurn(d) != true) return
        // Fixed comfortable anchor for tap turns: the bottom corner.
        if (!beginTurn(d, height.toFloat())) return
        // Start a hair inside the anchor so the first frame has a roll.
        touchPt = CurlPoint(
            anchor.x + if (d > 0) -dp(6f) else dp(6f),
            anchor.y - dp(6f),
        )
        state = State.ANIMATING
        animateTouch(
            farTarget(), commit = true, durationMs = 520,
            interpolator = fallInterpolator,
        )
    }

    /**
     * A flick that lifted before becoming a drag: begin the turn
     * anchored at the grab height, adopt the finger's travel so far
     * as the peel, and let the completion animation finish it.
     */
    private fun flickTurn(d: Int, upX: Float, upY: Float) {
        if (host?.canTurn(d) != true) return
        if (!beginTurn(d, downY)) return
        updateDrag(upX, upY)
        state = State.ANIMATING
        animateTouch(
            farTarget(), commit = true, durationMs = completionDuration(),
            interpolator = fallInterpolator,
        )
    }

    /**
     * Snapshot the pages and fix the anchor from the grab height.
     * False when the turn is impossible (first/last page) or bitmaps
     * can't be made.
     */
    private fun beginTurn(d: Int, grabY: Float): Boolean {
        val h = host ?: return false
        val t = h.peekTargetPage(d) ?: return false
        val front = h.snapshotCurrentPage() ?: return false
        val under = h.renderPage(t.first, t.second)
        if (under == null) {
            front.recycle()
            return false
        }
        frontBmp = front
        underBmp = under
        dir = d
        target = t
        anchor = CurlGeometry.anchorPoint(width.toFloat(), height.toFloat(), d, grabY)
        touchPt = anchor
        invalidate()
        return true
    }

    // ------------------------------------------------------------ animate

    private fun animateTouch(
        to: CurlPoint,
        commit: Boolean,
        durationMs: Long,
        interpolator: TimeInterpolator,
    ) {
        // Detach before cancelling: cancel() fires the old animator's
        // end callback synchronously, and it must see itself superseded.
        val old = animator
        animator = null
        old?.cancel()
        val from = touchPt
        state = State.ANIMATING
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = durationMs
        anim.interpolator = interpolator
        anim.addUpdateListener {
            val f = it.animatedValue as Float
            touchPt = CurlPoint(
                from.x + (to.x - from.x) * f,
                from.y + (to.y - from.y) * f,
            )
            invalidate()
        }
        anim.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (animator !== anim) return // superseded by finishAnimationNow
                animator = null
                val tgt = target
                cleanup()
                if (commit && tgt != null) host?.commitTurn(tgt)
            }

            override fun onAnimationCancel(animation: android.animation.Animator) {
                if (animator === anim) animator = null
            }
        })
        animator = anim
        anim.start()
    }

    /** A new touch landed mid-animation: settle it instantly. */
    private fun finishAnimationNow() {
        val anim = animator
        animator = null
        anim?.cancel()
        // Whether the interrupted animation was heading to a commit is
        // not tracked separately; the safe settle is: if the roll had
        // swept past the middle, complete the turn, else drop it.
        val tgt = target
        val pastMiddle = if (dir > 0) touchPt.x < width / 2f else touchPt.x > width / 2f
        cleanup()
        if (tgt != null && pastMiddle) host?.commitTurn(tgt)
        state = State.IDLE
    }

    private fun cleanup() {
        frontBmp?.recycle()
        underBmp?.recycle()
        frontBmp = null
        underBmp = null
        target = null
        dir = 0
        state = State.IDLE
        invalidate()
    }

    override fun onDetachedFromWindow() {
        velocityTracker?.recycle()
        velocityTracker = null
        val old = animator
        animator = null
        old?.cancel()
        frontBmp?.recycle()
        underBmp?.recycle()
        frontBmp = null
        underBmp = null
        super.onDetachedFromWindow()
    }

    // -------------------------------------------------------------- draw

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val meshPaint = Paint().apply { isFilterBitmap = true }
    private var meshCols = 0
    private var meshRows = 0
    private var meshVerts = FloatArray(0)
    private var meshColors = IntArray(0)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val front = frontBmp ?: return
        val under = underBmp ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val frame = CurlGeometry.solveCurl(
            w, h, anchor, touchPt, CurlGeometry.rollRadius(w, h),
        )
        if (frame == null) {
            canvas.drawBitmap(front, 0f, 0f, null)
            return
        }
        val line = CurlGeometry.frameLine(frame)

        // 1) The page being revealed, full-frame.
        canvas.drawBitmap(under, 0f, 0f, null)

        // 2) Soft shadow the roll casts on the revealed page, hugging
        // the tangent line inside the region the sheet used to cover.
        val flapPoly = CurlGeometry.flapPolygon(w, h, line)
        if (flapPoly.size >= 3) {
            val ex = frame.fx + frame.nx * frame.radius * 1.2f
            val ey = frame.fy + frame.ny * frame.radius * 1.2f
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    frame.fx, frame.fy, ex, ey,
                    intArrayOf(0x59000000, 0x00000000),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawPath(pathOf(flapPoly), shadow)
        }

        // 3) The turning page itself: a bitmap mesh warped through
        // the cylindrical arc mapping, brightness baked per-vertex.
        drawWarpedPage(canvas, front, frame)

        // 4) The page's back where the sheet has rolled past
        // vertical: paper colour, then the front's print mirrored
        // through it, faded, registered to the wrapped tail.
        drawBackOverlay(canvas, front, frame)

        // 5) A wide, faint highlight on the flat page just ahead of
        // the tangent line — the paper starting to bend up.
        val frontPoly = CurlGeometry.frontPolygon(w, h, line)
        if (frontPoly.size >= 3) {
            canvas.save()
            canvas.clipPath(pathOf(frontPoly))
            val hx = frame.fx - frame.nx * dp(46f)
            val hy = frame.fy - frame.ny * dp(46f)
            val hi = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    frame.fx, frame.fy, hx, hy,
                    intArrayOf(0x38FFFFFF, 0x00FFFFFF),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w, h, hi)
            canvas.restore()
        }
    }

    /** Warp [front] through the curl's arc mapping as a bitmap mesh. */
    private fun drawWarpedPage(canvas: Canvas, front: Bitmap, frame: com.dannycom888.myreading.model.CurlFrame) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cols = (w / dp(9f)).toInt().coerceIn(12, 44)
        val rows = (h / dp(9f)).toInt().coerceIn(12, 76)
        if (cols != meshCols || rows != meshRows) {
            meshCols = cols
            meshRows = rows
            meshVerts = FloatArray((cols + 1) * (rows + 1) * 2)
            meshColors = IntArray((cols + 1) * (rows + 1))
        }
        var vi = 0
        var ci = 0
        for (j in 0..rows) {
            val y = h * j / rows
            for (i in 0..cols) {
                val x = w * i / cols
                val p = CurlPoint(x, y)
                val q = CurlGeometry.project(frame, p)
                meshVerts[vi++] = q.x
                meshVerts[vi++] = q.y
                val g = (CurlGeometry.shade(frame, p) * 255f).toInt().coerceIn(0, 255)
                meshColors[ci++] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
        }
        canvas.drawBitmapMesh(front, cols, rows, meshVerts, 0, meshColors, 0, meshPaint)
    }

    /**
     * Overlay for the part of the sheet whose arc position is past
     * vertical (s > πR/2): the far half of the roll and the flat
     * tail. Built strip by strip in sheet space, each strip warped
     * by the same [CurlGeometry.project], so it registers with the
     * mesh underneath (which it covers opaquely).
     */
    private fun drawBackOverlay(canvas: Canvas, front: Bitmap, frame: com.dannycom888.myreading.model.CurlFrame) {
        val w = width.toFloat()
        val h = height.toFloat()
        val halfArc = (PI * frame.radius).toFloat()
        val sStart = halfArc / 2f
        val sMax = CurlGeometry.maxSheetDistance(w, h, frame)
        if (sMax <= sStart) return
        val path = Path()
        val strips = 12
        for (k in 0 until strips) {
            val s0 = sStart + (sMax - sStart) * k / strips
            var s1 = sStart + (sMax - sStart) * (k + 1) / strips
            // Overlap the next strip slightly so the union has no gaps.
            s1 += (s1 - s0) * 0.3f
            val poly = CurlGeometry.bandPolygon(w, h, frame, s0, s1)
            if (poly.size >= 3) {
                poly.map { CurlGeometry.project(frame, it) }.forEachIndexed { i, p ->
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                path.close()
            }
        }
        canvas.save()
        canvas.clipPath(path)
        fillPaint.color = backTint
        fillPaint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        val coef = CurlGeometry.backCoefficients(frame)
        val m = Matrix()
        m.setValues(
            floatArrayOf(
                coef[0], coef[1], coef[2],
                coef[3], coef[4], coef[5],
                0f, 0f, 1f,
            )
        )
        canvas.save()
        canvas.concat(m)
        val backPaint = Paint().apply { alpha = 96 }
        canvas.drawBitmap(front, 0f, 0f, backPaint)
        canvas.restore()
        // Gentle light-to-dark across the roll's far side and tail.
        val gx0 = frame.fx + frame.nx * frame.radius
        val gy0 = frame.fy + frame.ny * frame.radius
        val gx1 = frame.fx - frame.nx * frame.radius
        val gy1 = frame.fy - frame.ny * frame.radius
        val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                gx0, gy0, gx1, gy1,
                intArrayOf(0x14FFFFFF, 0x00000000, 0x14000000),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, shade)
        canvas.restore()
    }

    private fun pathOf(poly: List<CurlPoint>): Path {
        val path = Path()
        poly.forEachIndexed { i, p ->
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        path.close()
        return path
    }

    /** Exposed for the host's mode switch: is a gesture/animation live? */
    fun isBusy(): Boolean = state != State.IDLE && state != State.PENDING

    /** Host hook when the view is hidden mid-gesture (mode switched). */
    fun reset() {
        val old = animator
        animator = null
        old?.cancel()
        cleanup()
    }
}
