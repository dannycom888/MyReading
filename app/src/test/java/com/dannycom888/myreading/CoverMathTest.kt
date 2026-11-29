package com.dannycom888.myreading

import com.dannycom888.myreading.data.CoverMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverMathTest {

    @Test
    fun sampleSizeKeepsDecodedAtOrAboveRequest() {
        // 4000×6000 cover, request 600×840 → sample 4 gives 1000×1500.
        assertEquals(4, CoverMath.sampleSize(4000, 6000, 600, 840))
        // Already small enough → no sampling.
        assertEquals(1, CoverMath.sampleSize(300, 420, 600, 840))
        assertEquals(1, CoverMath.sampleSize(600, 840, 600, 840))
        // Short edge below request: no sampling from the both-dims rule…
        assertEquals(1, CoverMath.sampleSize(2400, 900, 600, 840))
        // …but an extreme long edge is still capped (20000/4 = 5000,
        // next doubling would drop it under the 3360 long-edge cap).
        assertEquals(4, CoverMath.sampleSize(20000, 900, 600, 840))
    }

    @Test
    fun sampleSizeInvalidDimsIsOne() {
        assertEquals(1, CoverMath.sampleSize(0, 100, 600, 840))
        assertEquals(1, CoverMath.sampleSize(100, -5, 600, 840))
        assertEquals(1, CoverMath.sampleSize(100, 100, 0, 840))
    }

    @Test
    fun fitWithinPreservesAspectAndNeverUpscales() {
        assertEquals(300 to 200, CoverMath.fitWithin(600, 400, 300, 420))
        assertEquals(150 to 420, CoverMath.fitWithin(300, 840, 300, 420))
        assertEquals(200 to 100, CoverMath.fitWithin(200, 100, 300, 420))
        // Extreme aspect (the PDF tall-page crash shape) stays capped.
        val dims = CoverMath.fitWithin(100, 100_000, 300, 420)
        assertEquals(420, dims!!.second)
    }

    @Test
    fun fitWithinInvalidDimsIsNull() {
        assertNull(CoverMath.fitWithin(0, 100, 300, 420))
        assertNull(CoverMath.fitWithin(100, 0, 300, 420))
    }
}
