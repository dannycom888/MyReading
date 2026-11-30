package com.dannycom888.myreading

import com.dannycom888.myreading.model.TtsVoiceFilter
import com.dannycom888.myreading.model.VoiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsVoiceFilterTest {

    private val zhA = VoiceInfo("zh-cn-a", "zh", "CN")
    private val zhB = VoiceInfo("zh-cn-b", "zh", "CN", isDefault = true)
    private val zhTw = VoiceInfo("zh-tw-a", "zh", "TW")
    private val enDefault = VoiceInfo("en-us-a", "en", "US", isDefault = true)
    private val enOther = VoiceInfo("en-gb-a", "en", "GB")
    private val ja = VoiceInfo("ja-jp-a", "ja", "JP")

    @Test
    fun selectKeepsChinesePlusNonChineseDefault() {
        val list = TtsVoiceFilter.select(listOf(zhA, enDefault, ja, zhTw, enOther))
        assertEquals(listOf(zhA, zhTw, enDefault), list)
    }

    @Test
    fun chineseDefaultSortsFirstAndIsNotDuplicated() {
        val list = TtsVoiceFilter.select(listOf(zhA, zhB, zhTw))
        assertEquals(listOf(zhB, zhA, zhTw), list)
    }

    @Test
    fun duplicatesByNameDropped() {
        val list = TtsVoiceFilter.select(listOf(zhA, zhA.copy(country = "XX"), zhTw))
        assertEquals(2, list.size)
    }

    @Test
    fun noChineseVoicesLeavesDefaultOnly() {
        val list = TtsVoiceFilter.select(listOf(enDefault, enOther, ja))
        assertEquals(listOf(enDefault), list)
        assertFalse(TtsVoiceFilter.hasChinese(listOf(enDefault, ja)))
        assertTrue(TtsVoiceFilter.hasChinese(listOf(enDefault, zhA)))
    }

    @Test
    fun checkedIndexPrefersSavedThenDefaultThenFirst() {
        val list = listOf(zhA, zhB, zhTw)
        assertEquals(2, TtsVoiceFilter.checkedIndex(list, "zh-tw-a"))
        assertEquals(1, TtsVoiceFilter.checkedIndex(list, "gone-voice"))
        assertEquals(0, TtsVoiceFilter.checkedIndex(listOf(zhA, zhTw), "gone-voice"))
        assertEquals(-1, TtsVoiceFilter.checkedIndex(emptyList(), "zh-cn-a"))
    }

    @Test
    fun sampleTextMatchesVoiceLanguage() {
        assertEquals(TtsVoiceFilter.SAMPLE_ZH, TtsVoiceFilter.sampleText(zhA))
        assertEquals(TtsVoiceFilter.SAMPLE_OTHER, TtsVoiceFilter.sampleText(enDefault))
    }
}
