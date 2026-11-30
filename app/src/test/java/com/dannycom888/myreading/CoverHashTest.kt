package com.dannycom888.myreading

import com.dannycom888.myreading.model.CoverHash
import com.dannycom888.myreading.model.CoverPrint
import com.dannycom888.myreading.model.TemplateGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Template-cover detection (v1.0.7): several different books
 * sharing one publisher template cover (no title on it) must be
 * recognised as a group, so the shelf can replace the identical
 * pictures with title+author placeholders. Unique covers must
 * never be flagged.
 */
class CoverHashTest {

    /** A luminance grid: dark field with a bright ornament band. */
    private fun templateGrid(brightness: Int = 0): IntArray {
        val g = IntArray(CoverHash.BITS) { 40 + brightness }
        // Gold-ornament-like band: bright cells across the middle rows.
        for (row in 7..9) {
            for (col in 2..13) {
                g[row * 16 + col] = 210 + brightness
            }
        }
        return g
    }

    /** A genuinely different cover: bright top, dark bottom. */
    private fun otherGrid(): IntArray {
        val g = IntArray(CoverHash.BITS)
        for (row in 0 until 16) {
            for (col in 0 until 16) {
                g[row * 16 + col] = if (row < 8) 220 else 30
            }
        }
        return g
    }

    private fun print(key: String, grid: IntArray): CoverPrint =
        CoverPrint(key, CoverHash.averageHash(grid), CoverHash.meanOf(grid))

    @Test
    fun hashIsDeterministicAndHexRoundTrips() {
        val g = templateGrid()
        val h1 = CoverHash.averageHash(g)
        val h2 = CoverHash.averageHash(g)
        assertTrue(h1.contentEquals(h2))
        assertEquals(0, CoverHash.hamming(h1, h2))
        val back = CoverHash.fromHex(CoverHash.toHex(h1))
        assertTrue(h1.contentEquals(back!!))
    }

    @Test
    fun identicalTemplateCoversFormAGroup() {
        val prints = listOf(
            print("book-a", templateGrid()),
            print("book-b", templateGrid()),
            print("book-c", otherGrid()),
        )
        val templates = TemplateGroups.templateKeys(prints)
        assertEquals(setOf("book-a", "book-b"), templates)
    }

    @Test
    fun fiveCopiesOfOneTemplateAllFlag() {
        val prints = (1..5).map { print("umd-$it", templateGrid()) }
        assertEquals(5, TemplateGroups.templateKeys(prints).size)
    }

    @Test
    fun nearIdenticalCoverStillGroups() {
        // Same template, slightly different encode brightness: the
        // pattern (and therefore the hash bits) barely moves.
        val a = templateGrid(0)
        val b = templateGrid(6)
        val d = CoverHash.hamming(CoverHash.averageHash(a), CoverHash.averageHash(b))
        assertTrue("distance=$d", d <= TemplateGroups.MAX_DISTANCE)
        val templates = TemplateGroups.templateKeys(listOf(print("a", a), print("b", b)))
        assertEquals(setOf("a", "b"), templates)
    }

    @Test
    fun uniqueCoversNeverFlag() {
        val prints = listOf(
            print("a", templateGrid()),
            print("b", otherGrid()),
            print(
                "c",
                IntArray(CoverHash.BITS) { i -> if (i % 16 < 8) 200 else 25 },
            ),
        )
        assertTrue(TemplateGroups.templateKeys(prints).isEmpty())
    }

    @Test
    fun aLoneBookNeverFlagsItself() {
        val prints = listOf(print("only", templateGrid()))
        assertTrue(TemplateGroups.templateKeys(prints).isEmpty())
    }

    @Test
    fun flatCoversOfDifferentColoursDoNotGroup() {
        // Both hash to all-zero (nothing is above the mean), but the
        // mean-luminance guard keeps a dark-red solid cover and a
        // bright-yellow solid cover from counting as one template.
        val dark = IntArray(CoverHash.BITS) { 60 }
        val bright = IntArray(CoverHash.BITS) { 200 }
        assertTrue(
            CoverHash.averageHash(dark).contentEquals(CoverHash.averageHash(bright))
        )
        val templates = TemplateGroups.templateKeys(
            listOf(print("dark", dark), print("bright", bright))
        )
        assertFalse(templates.contains("dark"))
        assertFalse(templates.contains("bright"))
    }
}
