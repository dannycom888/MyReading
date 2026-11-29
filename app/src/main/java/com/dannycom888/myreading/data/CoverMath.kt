package com.dannycom888.myreading.data

/**
 * Pure sizing math for cover decoding — no Android types, so the memory
 * guards are unit-testable on the JVM.
 */
object CoverMath {

    /**
     * Power-of-two sample size for BitmapFactory decoding. Doubles
     * while both sampled dims stay at or above [reqW]×[reqH]; beyond
     * that, keeps doubling while the long edge is still more than
     * 4× the request's long edge — an extreme-aspect image (a
     * 20000×900 panorama cover) must not decode at full size just
     * because its short edge is small. Returns 1 for invalid dims.
     */
    fun sampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || reqW <= 0 || reqH <= 0) return 1
        var sample = 1
        while (sample <= (1 shl 19) &&
            srcW / (sample * 2) >= reqW && srcH / (sample * 2) >= reqH
        ) {
            sample *= 2
        }
        val longCap = maxOf(reqW, reqH) * 4
        while (sample <= (1 shl 19) &&
            maxOf(srcW, srcH) / (sample * 2) >= longCap
        ) {
            sample *= 2
        }
        return sample
    }

    /**
     * Dimensions of [srcW]×[srcH] scaled to fit inside [maxW]×[maxH],
     * preserving aspect ratio, never upscaling, each dim at least 1.
     * Returns null for invalid source dims.
     */
    fun fitWithin(srcW: Int, srcH: Int, maxW: Int, maxH: Int): Pair<Int, Int>? {
        if (srcW <= 0 || srcH <= 0 || maxW <= 0 || maxH <= 0) return null
        if (srcW <= maxW && srcH <= maxH) return srcW to srcH
        val scale = minOf(maxW.toDouble() / srcW, maxH.toDouble() / srcH)
        val w = (srcW * scale).toInt().coerceIn(1, maxW)
        val h = (srcH * scale).toInt().coerceIn(1, maxH)
        return w to h
    }
}
