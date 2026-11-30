package com.dannycom888.myreading

import com.dannycom888.myreading.model.DictLookup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DictLookup (v1.0.10): the pure half of the selection 查字典
 * action — the PROCESS_TEXT request spec built from a selection,
 * and the launch / not-installed decision. The activity's side
 * (Intent assembly, PackageManager, startActivity) is a
 * mechanical translation of the spec and stays untested here.
 */
class DictLookupTest {

    @Test
    fun requestTargetsMyDictionaryViaProcessText() {
        val req = DictLookup.requestFor("ephemeral")!!
        assertEquals("android.intent.action.PROCESS_TEXT", req.action)
        assertEquals("com.dannycom888.mydictionary", req.packageName)
        assertEquals("text/plain", req.mimeType)
        assertEquals("ephemeral", req.text)
        // Read-only: the dictionary must never edit the book text.
        assertTrue(req.readOnly)
    }

    @Test
    fun selectionIsTrimmed() {
        assertEquals("word", DictLookup.requestFor("  word \n")!!.text)
        assertEquals("中文词", DictLookup.requestFor("\t中文词 ")!!.text)
    }

    @Test
    fun blankSelectionsHaveNothingToLookUp() {
        assertNull(DictLookup.requestFor(null))
        assertNull(DictLookup.requestFor(""))
        assertNull(DictLookup.requestFor("   \n\t "))
    }

    @Test
    fun longPassagesPassThroughUntouched() {
        val passage = "  " + "a long passage, ".repeat(40) + "the end.  "
        val req = DictLookup.requestFor(passage)!!
        assertEquals(passage.trim(), req.text)
    }

    @Test
    fun resolvedTargetLaunches() {
        assertEquals(DictLookup.Decision.LAUNCH, DictLookup.decide(resolved = true))
    }

    @Test
    fun unresolvedTargetReportsNotInstalled() {
        assertEquals(DictLookup.Decision.NOT_INSTALLED, DictLookup.decide(resolved = false))
    }
}
