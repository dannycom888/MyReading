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
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import com.dannycom888.myreading.model.CurlCorner
import com.dannycom888.myreading.model.CurlGeometry
import com.dannycom888.myreading.model.CurlPoint
import kotlin.math.hypot

/**
 * Simulated page-curl overlay for the text reader （仿真翻页）. Sits on
 * top of the page TextView and draws ONLY while a turn gesture or its
 * completion/spring-back animation is running; the host renders page
 * bitmaps from the same pagination the TextView uses, so the page seen
 * mid-gesture is always the page the gesture started from / lands on.
 *
 * Model (see [CurlGeometry]): the current page folds along the
 * perpendicular bisector of corner→touch. The flat part keeps showing
 * the current page; the flipped part shows its shaded back (faded,
 * mirrored print showing through); the target page is revealed where
 * the flipped part used to lie, with a soft shadow along the fold.
 *
 * Gestures mirror the classic reader zones: drag left = next page,
 * drag right = previous page, tap left/right thirds = animated turn,
 * tap centre = host menu. Releasing a drag with the finger past the
 * middle completes the turn; before that it springs back.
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
    }

    var host: Host? = null

    /** Colour of the turning page's back (the theme's paper colour). */
    var backTint: Int = 0xFFF6F0DB.toInt()

    private enum class State { IDLE, PENDING, DRAGGING, DEAD, ANIMATING }

    private var state = State.IDLE
    private var frontBmp: Bitmap? = null
    private var underBmp: Bitmap? = null
    private var dir = 0
    private var target: Pair<Int, Int>? = null
    private var corner: CurlCorner = CurlCorner.BOTTOM_RIGHT
    private var touchPt = CurlPoint(0f, 0f)
    private var downX = 0f
    private var downY = 0f
    private var animator: ValueAnimator? = null

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun touchSlop(): Float = dp(10f)

    // ------------------------------------------------------------ gesture

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (state == State.ANIMATING) finishAnimationNow()
                downX = event.x
                downY = event.y
                state = State.PENDING
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (state) {
                    State.PENDING -> {
                        if (hypot(event.x - downX, event.y - downY) > touchSlop()) {
                            val d = if (event.x < downX) 1 else -1
                            state = if (beginTurn(d, downX, downY)) State.DRAGGING else State.DEAD
                            if (state == State.DRAGGING) updateDrag(event.x, event.y)
                        }
                    }
                    State.DRAGGING -> updateDrag(event.x, event.y)
                    else -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                when (state) {
                    State.PENDING -> {
                        val third = width / 3f
                        when {
                            downX < third -> tapTurn(-1)
                            downX > width - third -> tapTurn(1)
                            else -> host?.onCenterTap()
                        }
                        state = State.IDLE
                    }
                    State.DRAGGING -> {
                        val complete = if (dir > 0) event.x < width / 2f else event.x > width / 2f
                        if (complete) {
                            animateTouch(farTarget(), commit = true, durationMs = 260)
                        } else {
                            animateTouch(
                                CurlGeometry.cornerPoint(width.toFloat(), height.toFloat(), corner),
                                commit = false, durationMs = 220,
                            )
                        }
                    }
                    else -> state = State.IDLE
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (state == State.DRAGGING) {
                    animateTouch(
                        CurlGeometry.cornerPoint(width.toFloat(), height.toFloat(), corner),
                        commit = false, durationMs = 200,
                    )
                } else {
                    state = State.IDLE
                }
                return true
            }
        }
        return true
    }

    /** Corner follows the finger's delta from the grab point. */
    private fun updateDrag(x: Float, y: Float) {
        val c = CurlGeometry.cornerPoint(width.toFloat(), height.toFloat(), corner)
        val nx = c.x + (x - downX)
        val ny = c.y + (y - downY)
        touchPt = CurlPoint(
            nx.coerceIn(-width * 0.45f, width * 1.45f),
            ny.coerceIn(-height * 0.2f, height * 1.2f),
        )
        invalidate()
    }

    /** Where the corner flies to when a turn completes. */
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
        val startX = if (d > 0) width.toFloat() else 0f
        if (!beginTurn(d, startX, height.toFloat())) return
        // Start a hair inside the corner so the first frame has a fold.
        val c = CurlGeometry.cornerPoint(width.toFloat(), height.toFloat(), corner)
        touchPt = CurlPoint(
            c.x + if (d > 0) -dp(6f) else dp(6f),
            c.y - dp(6f),
        )
        state = State.ANIMATING
        animateTouch(farTarget(), commit = true, durationMs = 330)
    }

    /**
     * Snapshot the pages and set up the fold. False when the turn is
     * impossible (first/last page) or bitmaps can't be made.
     */
    private fun beginTurn(d: Int, grabX: Float, grabY: Float): Boolean {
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
        val top = grabY < height / 2f
        corner = when {
            d > 0 && top -> CurlCorner.TOP_RIGHT
            d > 0 -> CurlCorner.BOTTOM_RIGHT
            top -> CurlCorner.TOP_LEFT
            else -> CurlCorner.BOTTOM_LEFT
        }
        touchPt = CurlGeometry.cornerPoint(width.toFloat(), height.toFloat(), corner)
        invalidate()
        return true
    }

    // ------------------------------------------------------------ animate

    private fun animateTouch(to: CurlPoint, commit: Boolean, durationMs: Long) {
        // Detach before cancelling: cancel() fires the old animator's
        // end callback synchronously, and it must see itself superseded.
        val old = animator
        animator = null
        old?.cancel()
        val from = touchPt
        state = State.ANIMATING
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = durationMs
        anim.interpolator = if (commit) AccelerateDecelerateInterpolator()
        else DecelerateInterpolator()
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
        // not tracked separately; the safe settle is: if the fold had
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val front = frontBmp ?: return
        val under = underBmp ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val line = CurlGeometry.foldLine(w, h, corner, touchPt)
        if (line == null) {
            canvas.drawBitmap(front, 0f, 0f, null)
            return
        }
        val cornerPt = CurlGeometry.cornerPoint(w, h, corner)

        // 1) The page being revealed, full-frame.
        canvas.drawBitmap(under, 0f, 0f, null)

        // 2) Soft shadow the curl casts on the revealed page, along the
        // fold inside the region the flap used to cover.
        val flapPoly = CurlGeometry.flapPolygon(w, h, line)
        if (flapPoly.size >= 3) {
            val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    line.mx, line.my, cornerPt.x, cornerPt.y,
                    intArrayOf(0x66000000, 0x00000000),
                    floatArrayOf(0f, 0.5f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawPath(pathOf(flapPoly), shadow)
        }

        // 3) The flat remainder of the turning page.
        val frontPoly = CurlGeometry.frontPolygon(w, h, line)
        if (frontPoly.size >= 3) {
            canvas.save()
            canvas.clipPath(pathOf(frontPoly))
            canvas.drawBitmap(front, 0f, 0f, null)
            // Highlight just ahead of the fold (the paper bending up).
            val hx = line.mx - line.nx * dp(30f)
            val hy = line.my - line.ny * dp(30f)
            val hi = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    line.mx, line.my, hx, hy,
                    intArrayOf(0x4DFFFFFF, 0x00FFFFFF),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w, h, hi)
            canvas.restore()
        }

        // 4) The flipped part: the page's back — paper colour first,
        // then the front's print mirrored through it, faded; gradient
        // shading sells the roll (bright at the fold, darker at the edge).
        if (flapPoly.size >= 3) {
            val reflected = flapPoly.map { CurlGeometry.reflect(line, it) }
            val flapPath = pathOf(reflected)
            canvas.save()
            canvas.clipPath(flapPath)
            fillPaint.color = backTint
            fillPaint.alpha = 255
            canvas.drawPath(flapPath, fillPaint)
            val coef = CurlGeometry.reflectionCoefficients(line)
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
            val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    line.mx, line.my, touchPt.x, touchPt.y,
                    intArrayOf(0x59FFFFFF, 0x00FFFFFF, 0x1A000000, 0x4D000000),
                    floatArrayOf(0f, 0.3f, 0.8f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawPath(flapPath, shade)
            canvas.restore()
        }

        // 5) A faint crease line along the fold.
        val seg = CurlGeometry.foldSegment(w, h, line)
        if (seg != null) {
            val crease = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x40000000
                strokeWidth = dp(1.2f)
            }
            canvas.drawLine(seg.first.x, seg.first.y, seg.second.x, seg.second.y, crease)
        }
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
