package com.dannycom888.myreading

import com.dannycom888.myreading.model.ByteArrayZipSource
import com.dannycom888.myreading.model.DocxParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * DOCX (v1.0.13): a hand-built minimal OOXML package — paragraphs
 * become lines, Heading styles become chapters, core.xml carries
 * title/author, the first media image is the cover.
 */
class DocxParserTest {

    private fun zipOf(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun para(text: String, style: String? = null): String {
        val pPr = if (style != null) {
            "<w:pPr><w:pStyle w:val=\"$style\"/></w:pPr>"
        } else {
            ""
        }
        return "<w:p>$pPr<w:r><w:t>$text</w:t></w:r></w:p>"
    }

    private val documentXml = """<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>
${para("第一章 风起", "Heading1")}
${para("风从海上来，吹动了窗帘。")}
${para("他推开门，看见了久违的阳光。")}
${para("第二章 云涌", "Heading1")}
${para("云层压得很低，雨随时会落下来。")}
${para("尾声", "Heading2")}
${para("故事到这里就结束了。")}
</w:body></w:document>"""

    private val coreXml = """<?xml version="1.0" encoding="UTF-8"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>海风的故事</dc:title><dc:creator>陈作者</dc:creator></cp:coreProperties>"""

    private fun sampleDocx(withMedia: Boolean = true): ByteArray {
        val entries = LinkedHashMap<String, ByteArray>()
        entries["word/document.xml"] = documentXml.toByteArray(Charsets.UTF_8)
        entries["docProps/core.xml"] = coreXml.toByteArray(Charsets.UTF_8)
        if (withMedia) {
            entries["word/media/image1.png"] = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4
            )
        }
        return zipOf(entries)
    }

    @Test
    fun headingsBecomeChaptersAndCoreGivesMetadata() {
        val book = DocxParser.parse(ByteArrayZipSource(sampleDocx()))
        assertEquals("海风的故事", book.title)
        assertEquals("陈作者", book.author)
        assertTrue(book.fullText.contains("风从海上来，吹动了窗帘。"))
        assertTrue(book.fullText.contains("故事到这里就结束了。"))
        assertEquals(
            listOf("第一章 风起", "第二章 云涌", "尾声"),
            book.chapters.map { it.title }
        )
        // Chapter ranges tile the text in order.
        assertEquals(0, book.chapters.first().start)
        assertEquals(book.fullText.length, book.chapters.last().end)
        for (i in 1 until book.chapters.size) {
            assertEquals(book.chapters[i - 1].end, book.chapters[i].start)
        }
        assertTrue(book.fullText.substring(book.chapters[1].range()).startsWith("第二章 云涌"))
    }

    @Test
    fun firstMediaImageIsTheCover() {
        val book = DocxParser.parse(ByteArrayZipSource(sampleDocx()))
        assertTrue(book.coverBytes != null)
        assertEquals(0x89.toByte(), book.coverBytes!![0])
        val noMedia = DocxParser.parse(ByteArrayZipSource(sampleDocx(withMedia = false)))
        assertEquals(null, noMedia.coverBytes)
    }

    @Test
    fun noHeadingsFallsBackToLengthSplitter() {
        val body = (1..40).joinToString("") { para("第${it}段，内容充实的一段文字，用来撑起全篇的长度。") }
        val xml = """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body</w:body></w:document>"""
        val bytes = zipOf(mapOf("word/document.xml" to xml.toByteArray(Charsets.UTF_8)))
        val book = DocxParser.parse(ByteArrayZipSource(bytes))
        assertTrue(book.fullText.contains("第40段"))
        assertTrue(book.chapters.isNotEmpty())
        assertEquals("", book.title)
    }

    @Test
    fun runsBreaksAndEntities() {
        val p = "<w:p><w:r><w:t>甲&amp;乙</w:t></w:r><w:r><w:br/></w:r>" +
            "<w:r><w:t>丙</w:t></w:r><w:r><w:tab/></w:r><w:r><w:t>丁</w:t></w:r></w:p>"
        val xml = "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body>$p</w:body></w:document>"
        val bytes = zipOf(mapOf("word/document.xml" to xml.toByteArray(Charsets.UTF_8)))
        val book = DocxParser.parse(ByteArrayZipSource(bytes))
        assertTrue(book.fullText.contains("甲&乙\n丙 丁"))
    }

    @Test
    fun missingDocumentXmlFails() {
        val bytes = zipOf(mapOf("docProps/core.xml" to coreXml.toByteArray(Charsets.UTF_8)))
        try {
            DocxParser.parse(ByteArrayZipSource(bytes))
            fail("expected failure")
        } catch (e: Exception) {
            assertTrue(e.message?.contains("缺少正文") == true)
        }
    }

    @Test
    fun extractAuthorFromCore() {
        assertEquals(
            "陈作者",
            DocxParser.extractAuthor(ByteArrayZipSource(sampleDocx()))
        )
    }

    private fun com.dannycom888.myreading.model.Chapter.range(): IntRange = start until end
}
