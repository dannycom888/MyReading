package com.dannycom888.myreading

import com.dannycom888.myreading.model.TextCodec
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.Charset

class TextCodecTest {

    @Test
    fun utf8WithoutBom() {
        val s = "第九个寡妇，第一章的故事开始了。"
        assertEquals(s, TextCodec.decode(s.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun utf8WithBom() {
        val s = "中文正文内容"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            s.toByteArray(Charsets.UTF_8)
        assertEquals(s, TextCodec.decode(bytes))
    }

    @Test
    fun utf16LeWithBom() {
        val s = "红楼梦分册，第一回。"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            s.toByteArray(Charsets.UTF_16LE)
        assertEquals(s, TextCodec.decode(bytes))
    }

    @Test
    fun utf16BeWithBom() {
        val s = "金刚经，如是我闻。"
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) +
            s.toByteArray(Charsets.UTF_16BE)
        assertEquals(s, TextCodec.decode(bytes))
    }

    @Test
    fun gbkFallback() {
        val s = "第九个寡妇住在村头，第一章从这里讲起，寡妇的故事很长很长。"
        val gbk = Charset.forName("GBK")
        val bytes = s.toByteArray(gbk)
        assertEquals(s, TextCodec.decode(bytes))
    }

    @Test
    fun normalizeLineEndings() {
        assertEquals("甲\n乙\n丙", TextCodec.normalize("甲\r\n乙\r丙"))
    }
}
