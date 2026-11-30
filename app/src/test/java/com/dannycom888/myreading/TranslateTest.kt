package com.dannycom888.myreading

import com.dannycom888.myreading.model.MiniJson
import com.dannycom888.myreading.model.TranslateLogic
import com.dannycom888.myreading.model.TranslateOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Long-press translation logic (v1.0.8): direction choice,
 * word-vs-passage gate, request URL, and parsing of the keyless
 * Google Translate `translate_a/single` response — the fixtures in
 * resources/translate/ are REAL response bodies captured from the
 * production endpoint (clients5.google.com, client=dict-chrome-ex).
 */
class TranslateTest {

    private fun fixture(name: String): String {
        val stream = javaClass.classLoader!!.getResourceAsStream("translate/$name")
        assertTrue("missing fixture $name", stream != null)
        return stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    // ------------------------------------------------------------ direction

    @Test
    fun chineseSelectionTargetsEnglish() {
        assertEquals("zh-CN" to "en", TranslateLogic.directionFor("他慢慢地走进了房间"))
        assertEquals("zh-CN" to "en", TranslateLogic.directionFor("世界"))
    }

    @Test
    fun englishSelectionTargetsChinese() {
        assertEquals("en" to "zh-CN", TranslateLogic.directionFor("hello"))
        assertEquals("en" to "zh-CN", TranslateLogic.directionFor("He walked into the quiet room."))
    }

    // ------------------------------------------------- pronunciation (v1.0.9)

    @Test
    fun speechLangFollowsEachTextsOwnLanguage() {
        assertEquals("zh-CN", TranslateLogic.speechLangFor("世界"))
        assertEquals("zh-CN", TranslateLogic.speechLangFor("他慢慢地走进了房间"))
        assertEquals("en", TranslateLogic.speechLangFor("hello"))
        assertEquals("en", TranslateLogic.speechLangFor("He walked into the quiet room."))
    }

    @Test
    fun speechLangAgreesWithTranslationDirection() {
        // For any selection: the original is pronounced in the
        // direction's source language, and a translation produced
        // in the target language is pronounced in that language.
        val zhSelection = "他慢慢地走进了房间"
        val (srcZh, tgtZh) = TranslateLogic.directionFor(zhSelection)
        assertEquals(srcZh, TranslateLogic.speechLangFor(zhSelection))
        assertEquals(tgtZh, TranslateLogic.speechLangFor("He slowly walked into the room."))

        val enSelection = "He walked into the quiet room."
        val (srcEn, tgtEn) = TranslateLogic.directionFor(enSelection)
        assertEquals(srcEn, TranslateLogic.speechLangFor(enSelection))
        assertEquals(tgtEn, TranslateLogic.speechLangFor("他走进了安静的房间"))
    }

    // ------------------------------------------------------------ word gate

    @Test
    fun wordLikeSingles() {
        assertTrue(TranslateLogic.isWordLike("hello"))
        assertTrue(TranslateLogic.isWordLike("世界"))
        assertTrue(TranslateLogic.isWordLike("远方的家人"))
        assertTrue(TranslateLogic.isWordLike("  run  "))
    }

    @Test
    fun passagesAreNotWordLike() {
        assertFalse(TranslateLogic.isWordLike("hello world"))
        assertFalse(TranslateLogic.isWordLike("他慢慢地走进了那个安静的房间"))
        assertFalse(TranslateLogic.isWordLike("第一行\n第二行"))
        assertFalse(TranslateLogic.isWordLike(""))
        assertFalse(TranslateLogic.isWordLike("   "))
    }

    // ------------------------------------------------------------ url

    @Test
    fun urlCarriesEndpointParamsAndEncodedQuery() {
        val url = TranslateLogic.buildUrl("zh-CN", "en", "你好")
        assertTrue(url.startsWith("https://clients5.google.com/translate_a/single?"))
        assertTrue(url.contains("client=dict-chrome-ex"))
        assertTrue(url.contains("sl=zh-CN"))
        assertTrue(url.contains("tl=en"))
        assertTrue(url.contains("dt=t"))
        assertTrue(url.contains("dt=bd"))
        assertTrue(url.contains("q=%E4%BD%A0%E5%A5%BD"))
    }

    // ------------------------------------------------------------ parsing

    @Test
    fun parsesEnglishWordWithDictionary() {
        val t = TranslateLogic.parseResponse(fixture("hello_dict.json"))!!
        assertEquals("你好", t.text)
        assertEquals("en", t.detectedSource)
        assertEquals(1, t.dict.size)
        val entry = t.dict[0]
        assertEquals("interjection", entry.pos)
        assertEquals(listOf("你好!", "喂!"), entry.terms)
        assertEquals("你好!", entry.back[0].first)
        assertEquals(listOf("Hello!", "Hi!", "Hallo!"), entry.back[0].second)
    }

    @Test
    fun parsesChineseWordWithDictionary() {
        val t = TranslateLogic.parseResponse(fixture("world_dict.json"))!!
        assertEquals("world", t.text)
        assertEquals("zh-CN", t.detectedSource)
        assertEquals(1, t.dict.size)
        assertEquals("noun", t.dict[0].pos)
        assertEquals(listOf("world"), t.dict[0].terms)
        assertTrue(t.dict[0].back[0].second.contains("世界"))
    }

    @Test
    fun parsesParagraphWithoutDictionary() {
        val t = TranslateLogic.parseResponse(fixture("paragraph.json"))!!
        assertEquals(
            "He slowly walked into the quiet room, looked at the moon " +
                "outside the window, and thought about his family far away.",
            t.text,
        )
        assertEquals("zh-CN", t.detectedSource)
        assertTrue(t.dict.isEmpty())
    }

    @Test
    fun concatenatesMultipleSegments() {
        val body = "[[[\"Hello \",\"你好\",null,null,3],[\"world\",\"世界\",null,null,3]]," +
            "null,\"zh-CN\"]"
        val t = TranslateLogic.parseResponse(body)!!
        assertEquals("Hello world", t.text)
        assertEquals("zh-CN", t.detectedSource)
    }

    @Test
    fun rejectsGarbageAndBlockedPage() {
        assertNull(TranslateLogic.parseResponse("<html><title>Sorry...</title></html>"))
        assertNull(TranslateLogic.parseResponse(""))
        assertNull(TranslateLogic.parseResponse("[]"))
        assertNull(TranslateLogic.parseResponse("not json"))
    }

    // ------------------------------------------------------------ outcome mapping

    @Test
    fun outcomeMapping() {
        val ok = TranslateLogic.outcomeFor(200, fixture("hello_dict.json"))
        assertTrue(ok is TranslateOutcome.Success)
        assertEquals(
            "你好",
            (ok as TranslateOutcome.Success).translation.text,
        )
        assertEquals(
            TranslateOutcome.Failure,
            TranslateLogic.outcomeFor(403, fixture("hello_dict.json")),
        )
        assertEquals(
            TranslateOutcome.Failure,
            TranslateLogic.outcomeFor(200, "<html>Sorry...</html>"),
        )
        assertEquals(TranslateOutcome.Failure, TranslateLogic.outcomeFor(200, null))
        assertEquals(TranslateOutcome.Failure, TranslateLogic.outcomeFor(-1, null))
    }

    // ------------------------------------------------------------ dict formatting

    @Test
    fun formatDictShowsPosTermsAndBackTranslations() {
        val t = TranslateLogic.parseResponse(fixture("hello_dict.json"))!!
        val out = TranslateLogic.formatDict(t.dict)
        assertTrue(out.contains("interjection"))
        assertTrue(out.contains("你好!"))
        assertTrue(out.contains("喂!"))
        assertTrue(out.contains("Hello!"))
    }

    // ------------------------------------------------------------ mini json

    @Test
    fun miniJsonHandlesEscapesNumbersAndNesting() {
        val v = MiniJson.parse("""{"a":[1,2.5e2,"x\ny",true,null],"b":"世界"}""")
        val map = v as Map<*, *>
        val arr = map["a"] as List<*>
        assertEquals(1.0, arr[0])
        assertEquals(250.0, arr[1])
        assertEquals("x\ny", arr[2])
        assertEquals(true, arr[3])
        assertNull(arr[4])
        assertEquals("世界", map["b"])
        assertNull(MiniJson.parse("[1,2"))
        assertNull(MiniJson.parse(""))
    }
}
