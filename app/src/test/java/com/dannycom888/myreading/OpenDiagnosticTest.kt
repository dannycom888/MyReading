package com.dannycom888.myreading

import com.dannycom888.myreading.model.OpenDiagnostic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Open-failure diagnostics (v1.0.17): the pure record — stage
 * notes in order, failure attribution to the stage in flight,
 * the short (dialog) and full (log file) formatters, and the
 * first-page-bytes-only rule. The Android half (who fills the
 * record, the MediaStore write, the dialog) is plumbing around
 * this and cannot run on the JVM.
 */
class OpenDiagnosticTest {

    private fun diag() = OpenDiagnostic(
        kind = "folder",
        bookUri = "content://com.android.externalstorage.documents/tree/primary%3ABook/document/primary%3ABook%2F漫画%2F菊花笑典",
        title = "菊花笑典",
        appVersion = "1.0.17",
        startedAtMillis = 1_700_000_000_000L,
    )

    @Test
    fun fullRecordCarriesHeaderAndStagesInOrder() {
        val d = diag()
        d.note("entry", "found size=123 lastModified=456")
        d.note("cache", "miss")
        d.begin("enumerate")
        d.note("enumerate", "children=0 first=-")
        d.begin("provider")
        d.fail(IllegalStateException("no pages"))

        val full = d.formatFull()
        assertTrue(full.contains("类型：folder"))
        assertTrue(full.contains("书名：菊花笑典"))
        assertTrue(full.contains("版本：1.0.17"))
        val entryAt = full.indexOf("阶段 entry：found size=123 lastModified=456")
        val cacheAt = full.indexOf("阶段 cache：miss")
        val enumAt = full.indexOf("阶段 enumerate：children=0 first=-")
        assertTrue(entryAt >= 0 && cacheAt > entryAt && enumAt > cacheAt)
        assertTrue(full.contains("失败阶段：provider"))
        assertTrue(full.contains("异常：java.lang.IllegalStateException: no pages"))
        assertTrue(full.contains("    at "))
    }

    @Test
    fun shortRecordIsStageClassAndMessage() {
        val d = diag()
        d.begin("decode")
        d.fail(SecurityException("grant revoked"))
        val short = d.formatShort()
        assertTrue(short.startsWith("阶段：decode"))
        assertTrue(short.contains("java.lang.SecurityException"))
        assertTrue(short.contains("grant revoked"))
        // No stack frames or header noise in the dialog version.
        assertFalse(short.contains("    at "))
        assertFalse(short.contains("地址"))
    }

    @Test
    fun failureWithoutMessageOmitsTheColonTail() {
        val d = diag()
        d.begin("enumerate")
        d.fail(UnsupportedOperationException())
        val short = d.formatShort()
        assertTrue(short.contains("java.lang.UnsupportedOperationException"))
        assertFalse(short.contains("UnsupportedOperationException:"))
    }

    @Test
    fun onlyTheFirstPageBytesAreRecorded() {
        val d = diag()
        d.notePageBytes(82_185)
        d.notePageBytes(999_999)
        val notes = d.stageNotes()
        assertEquals(listOf("bytes" to "82185"), notes)
        assertTrue(d.formatFull().contains("阶段 bytes：82185"))
    }

    @Test
    fun causeChainIsAppendedWhenPresent() {
        val d = diag()
        d.begin("parse")
        d.fail(IllegalStateException("parse failed", java.io.IOException("bad zip")))
        val full = d.formatFull()
        assertTrue(full.contains("起因：java.io.IOException: bad zip"))
    }

    @Test
    fun noFailureYetShortRecordShowsCurrentStageOnly() {
        val d = diag()
        d.begin("cache")
        assertEquals("阶段：cache", d.formatShort())
    }
}
