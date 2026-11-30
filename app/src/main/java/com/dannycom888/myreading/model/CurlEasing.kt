package com.dannycom888.myreading.model

/**
 * Easing for a COMPLETING page turn: lift-then-fall. Real paper
 * leaves the stack gently, tips over, and then ACCELERATES as it
 * falls flat — the v1.0.6 pure ease-out did the opposite (fast
 * start, crawling tail: "快翻过去的时候动画太慢"). This curve is a
 * cubic Bezier (0,0) → (0.30, 0.10) → (0.70, 0.62) → (1,1): start
 * slope ≈ 0.33 (soft lift), end slope ≈ 1.27 (the sheet arrives
 * falling, ~4× faster than it lifted), and the second half of the
 * time covers ~60% of the distance. Spring-back keeps its own
 * gentle ease-out — a sheet settling back SHOULD decelerate.
 *
 * Pure function of t (no Android classes) so the profile is
 * unit-testable; the view wraps it in a TimeInterpolator.
 */
object CurlEasing {

    private const val X1 = 0.30f
    private const val Y1 = 0.10f
    private const val X2 = 0.70f
    private const val Y2 = 0.62f

    fun fallEase(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        // x(u) is monotonic (control abscissae are increasing), so
        // bisection inverts it reliably.
        var lo = 0f
        var hi = 1f
        repeat(24) {
            val mid = (lo + hi) / 2f
            if (bezier(mid, X1, X2) < x) lo = mid else hi = mid
        }
        return bezier((lo + hi) / 2f, Y1, Y2)
    }

    private fun bezier(u: Float, c1: Float, c2: Float): Float {
        val v = 1f - u
        return 3f * v * v * u * c1 + 3f * v * u * u * c2 + u * u * u
    }
}
