package com.dannycom888.myreading.model

import java.io.IOException

/** A decoded PSD composite: ARGB pixels, row-major, [width]×[height]. */
data class PsdImage(val width: Int, val height: Int, val pixels: IntArray) {
    override fun equals(other: Any?): Boolean =
        other is PsdImage && width == other.width && height == other.height &&
            pixels.contentEquals(other.pixels)

    override fun hashCode(): Int = 31 * width + height
}

/**
 * PSD composite reader (v1.0.13): header ("8BPS", version 1, 8-bit
 * channels, RGB or grayscale), then the three length-prefixed
 * sections after the header (color mode data, image resources,
 * layer and mask information) are skipped by offset, and the
 * merged image data at the end is
 * decoded — compression 0 (raw planar rows) or 1 (PackBits RLE,
 * per-row byte counts first). The composite is what Photoshop
 * saves with compatibility on; a PSD saved WITHOUT one has no
 * image data to read and fails with a clear 没有合成图 message —
 * never a crash, never a blank page.
 *
 * All reads go through [ZipByteSource.readRange] (a 200 MB PSD is
 * never loaded whole), and decoding subsamples by an integer
 * stride so the output never exceeds [maxDimension] on either
 * axis — the reader's zoom re-decodes nothing; the page bitmap is
 * the cap.
 */
object PsdParser {

    fun parse(source: ZipByteSource, maxDimension: Int = 2048): PsdImage {
        val head = source.readRange(0, 26)
        if (head.size < 26) throw IOException("这份 PSD 没有合成图")
        if (String(head, 0, 4, Charsets.US_ASCII) != "8BPS") {
            throw IOException("不是有效的 PSD 文件")
        }
        if (u16be(head, 4) != 1) throw IOException("不支持的 PSD 版本")
        val channels = u16be(head, 12)
        val height = u32be(head, 14)
        val width = u32be(head, 18)
        val depth = u16be(head, 22)
        val mode = u16be(head, 24)
        if (width <= 0 || height <= 0 || width > 100_000 || height > 100_000) {
            throw IOException("这份 PSD 没有合成图")
        }
        if (depth != 8) throw IOException("只支持 8 位 PSD")
        if (mode != 3 && mode != 1) throw IOException("不支持的 PSD 颜色模式")
        val planeCount = if (mode == 1) 1 else 3
        if (channels < planeCount) throw IOException("这份 PSD 没有合成图")

        var pos = 26L
        // Skip color-mode data, image resources, layer/mask info —
        // exactly three length-prefixed sections (Adobe spec; a
        // fourth skip would eat the compression field — verified
        // against Pillow's reader during development).
        repeat(3) {
            val lenBytes = source.readRange(pos, 4)
            if (lenBytes.size < 4) throw IOException("这份 PSD 没有合成图")
            val len = u32beLong(lenBytes, 0)
            if (len < 0 || len > source.size) throw IOException("PSD 结构损坏")
            pos += 4 + len
        }
        val compBytes = source.readRange(pos, 2)
        if (compBytes.size < 2) throw IOException("这份 PSD 没有合成图")
        val compression = u16be(compBytes, 0)
        pos += 2
        if (compression != 0 && compression != 1) {
            throw IOException("不支持的 PSD 压缩方式")
        }

        val stride = maxOf(1, (maxOf(width, height) + maxDimension - 1) / maxDimension)
        val outW = (width + stride - 1) / stride
        val outH = (height + stride - 1) / stride
        val planes = Array(planeCount) { ByteArray(outW * outH) }

        if (compression == 0) {
            val planeSize = width.toLong() * height
            for (c in 0 until planeCount) {
                val planeOff = pos + c * planeSize
                for (oy in 0 until outH) {
                    val row = source.readRange(planeOff + (oy * stride).toLong() * width, width)
                    if (row.size < width) throw IOException("这份 PSD 没有合成图")
                    for (ox in 0 until outW) {
                        planes[c][oy * outW + ox] = row[ox * stride]
                    }
                }
            }
        } else {
            val rowCountTotal = channels * height
            if (rowCountTotal > 4_000_000) throw IOException("PSD 尺寸异常")
            val countsBytes = source.readRange(pos, rowCountTotal * 2)
            if (countsBytes.size < rowCountTotal * 2) throw IOException("这份 PSD 没有合成图")
            val counts = IntArray(rowCountTotal) { u16be(countsBytes, it * 2) }
            val rowOffsets = LongArray(rowCountTotal + 1)
            var acc = pos + rowCountTotal * 2L
            for (i in 0 until rowCountTotal) {
                rowOffsets[i] = acc
                acc += counts[i]
            }
            rowOffsets[rowCountTotal] = acc
            if (acc > source.size) throw IOException("这份 PSD 没有合成图")
            for (c in 0 until planeCount) {
                for (oy in 0 until outH) {
                    val rowIndex = c * height + oy * stride
                    val row = unpackBits(
                        source.readRange(rowOffsets[rowIndex], counts[rowIndex]), width
                    )
                    if (row.size < width) throw IOException("这份 PSD 没有合成图")
                    for (ox in 0 until outW) {
                        planes[c][oy * outW + ox] = row[ox * stride]
                    }
                }
            }
        }

        val pixels = IntArray(outW * outH)
        for (i in pixels.indices) {
            val r: Int
            val g: Int
            val b: Int
            if (mode == 1) {
                r = planes[0][i].toInt() and 0xFF
                g = r
                b = r
            } else {
                r = planes[0][i].toInt() and 0xFF
                g = planes[1][i].toInt() and 0xFF
                b = planes[2][i].toInt() and 0xFF
            }
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return PsdImage(outW, outH, pixels)
    }

    /** PackBits-decode one row toward [expected] bytes (may stop short). */
    private fun unpackBits(data: ByteArray, expected: Int): ByteArray {
        val out = ByteArray(expected)
        var o = 0
        var i = 0
        while (i < data.size && o < expected) {
            val n = data[i].toInt()
            i++
            when {
                n >= 0 -> {
                    val count = n + 1
                    var k = 0
                    while (k < count && i < data.size && o < expected) {
                        out[o++] = data[i++]
                        k++
                    }
                }
                n == -128 -> Unit // no-op
                else -> {
                    if (i >= data.size) break
                    val v = data[i++]
                    var k = 0
                    val count = -n + 1
                    while (k < count && o < expected) {
                        out[o++] = v
                        k++
                    }
                }
            }
        }
        return out.copyOf(o)
    }

    private fun u16be(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u32be(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private fun u32beLong(b: ByteArray, off: Int): Long = u32be(b, off).toLong() and 0xFFFFFFFFL
}
