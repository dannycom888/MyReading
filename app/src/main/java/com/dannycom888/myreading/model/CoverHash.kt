package com.dannycom888.myreading.model

import kotlin.math.abs

/**
 * Perceptual cover fingerprinting (pure, JVM-testable): a 16×16
 * average hash over a cover's luminance grid, plus the grid's mean
 * luminance. Two DIFFERENT books whose covers hash (nearly)
 * identically and share a mean are looking at the same picture —
 * in practice a publisher template cover (red boards + gold
 * ornament, no title) that a whole series ships with. Such books
 * are indistinguishable on the shelf, so the shelf treats them as
 * coverless and shows the title+author placeholder instead.
 */
object CoverHash {

    const val GRID = 16
    const val BITS = GRID * GRID // 256

    /**
     * 256-bit average hash of a 16×16 luminance grid (values
     * 0..255, row-major): a bit is set when its cell is brighter
     * than the grid mean. Returned as 4 longs.
     */
    fun averageHash(luminance: IntArray): LongArray {
        require(luminance.size == BITS) { "need $BITS luminance values" }
        var sum = 0L
        for (v in luminance) sum += v
        val mean = sum.toDouble() / BITS
        val out = LongArray(4)
        for (i in 0 until BITS) {
            if (luminance[i] > mean) {
                out[i / 64] = out[i / 64] or (1L shl (i % 64))
            }
        }
        return out
    }

    /** Mean of a 16×16 luminance grid, 0..255. */
    fun meanOf(luminance: IntArray): Int {
        require(luminance.size == BITS) { "need $BITS luminance values" }
        var sum = 0L
        for (v in luminance) sum += v
        return (sum / BITS).toInt()
    }

    fun hamming(a: LongArray, b: LongArray): Int {
        var d = 0
        val n = minOf(a.size, b.size)
        for (i in 0 until n) d += java.lang.Long.bitCount(a[i] xor b[i])
        return d
    }

    fun toHex(hash: LongArray): String =
        hash.joinToString("") { "%016x".format(it) }

    fun fromHex(s: String): LongArray? {
        if (s.length != 64) return null
        val out = LongArray(4)
        for (i in 0 until 4) {
            out[i] = s.substring(i * 16, i * 16 + 16).toLongOrNull(16) ?: return null
        }
        return out
    }
}

/** One book's cover fingerprint: identity key + hash + mean luminance. */
data class CoverPrint(val key: String, val hash: LongArray, val mean: Int) {
    override fun equals(other: Any?): Boolean =
        other is CoverPrint && key == other.key && mean == other.mean &&
            hash.contentEquals(other.hash)

    override fun hashCode(): Int = 31 * key.hashCode() + mean
}

object TemplateGroups {

    /**
     * Max Hamming distance (of 256 bits) for two covers to count as
     * the same picture. Identical source images decode to distance
     * ~0; re-encodes of one template land within a few bits; two
     * genuinely different covers sit near ~128.
     */
    const val MAX_DISTANCE = 10

    /**
     * Max |mean luminance| gap for the same picture. Guards the
     * average hash's blind spot: two flat covers of different
     * colours both hash to all-zero but are not the same template.
     */
    const val MAX_MEAN_GAP = 12

    /**
     * Keys of all prints that have at least one near-twin belonging
     * to a DIFFERENT key. A lone book never flags itself.
     */
    fun templateKeys(
        prints: List<CoverPrint>,
        maxDistance: Int = MAX_DISTANCE,
        maxMeanGap: Int = MAX_MEAN_GAP,
    ): Set<String> {
        val out = HashSet<String>()
        for (i in prints.indices) {
            for (j in i + 1 until prints.size) {
                val a = prints[i]
                val b = prints[j]
                if (a.key == b.key) continue
                if (abs(a.mean - b.mean) > maxMeanGap) continue
                if (CoverHash.hamming(a.hash, b.hash) <= maxDistance) {
                    out.add(a.key)
                    out.add(b.key)
                }
            }
        }
        return out
    }
}
