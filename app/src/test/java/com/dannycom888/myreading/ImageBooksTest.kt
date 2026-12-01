package com.dannycom888.myreading

import com.dannycom888.myreading.model.ImageBooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure decisions behind the v1.0.13 image books. */
class ImageBooksTest {

    @Test
    fun imageExtensions() {
        assertTrue(ImageBooks.isImageFile("page1.jpg"))
        assertTrue(ImageBooks.isImageFile("page2.JPEG"))
        assertTrue(ImageBooks.isImageFile("x.png"))
        assertTrue(ImageBooks.isImageFile("x.webp"))
        assertTrue(ImageBooks.isImageFile("x.gif"))
        assertFalse(ImageBooks.isImageFile("book.epub"))
        assertFalse(ImageBooks.isImageFile("noext"))
        assertFalse(ImageBooks.isImageFile("logo"))
    }

    @Test
    fun qualifiesNeedsThreeImagesAndNoBooks() {
        assertTrue(ImageBooks.qualifiesAsImageBook(3, 0))
        assertTrue(ImageBooks.qualifiesAsImageBook(208, 0))
        assertFalse(ImageBooks.qualifiesAsImageBook(2, 0))
        assertFalse(ImageBooks.qualifiesAsImageBook(3, 1))
        assertFalse(ImageBooks.qualifiesAsImageBook(0, 0))
    }

    @Test
    fun naturalSortPutsTwoBeforeTen() {
        val names = listOf("p10.jpg", "p2.jpg", "p1.jpg", "p20.jpg", "p3.jpg")
        assertEquals(
            listOf("p1.jpg", "p2.jpg", "p3.jpg", "p10.jpg", "p20.jpg"),
            ImageBooks.sortedNames(names)
        )
    }

    @Test
    fun naturalSortHandlesPaddingAndCase() {
        val names = listOf("Page10.jpg", "page2.jpg", "PAGE1.jpg")
        assertEquals(
            listOf("PAGE1.jpg", "page2.jpg", "Page10.jpg"),
            ImageBooks.sortedNames(names)
        )
        // Equal numeric values: the rest of the name decides, then
        // a plain compare keeps the order total.
        assertTrue(ImageBooks.naturalCompare("a01b", "a01c") < 0)
        assertTrue(ImageBooks.naturalCompare("img9", "img10") < 0)
        assertEquals(0, ImageBooks.naturalCompare("same1", "same1"))
    }

    @Test
    fun starvationFloor() {
        assertTrue(ImageBooks.isTextStarved(""))
        assertTrue(ImageBooks.isTextStarved("  \n  "))
        assertTrue(ImageBooks.isTextStarved("x".repeat(49)))
        assertFalse(ImageBooks.isTextStarved("x".repeat(50)))
        assertFalse(ImageBooks.isTextStarved(" 字 ".repeat(30)))
    }

    @Test
    fun sampleForWidthCoversTargetThenCapsPixels() {
        // Width-driven: halve until one more halving undershoots.
        assertEquals(2, ImageBooks.sampleForWidth(2000, 3000, 1000))
        assertEquals(1, ImageBooks.sampleForWidth(800, 600, 1000))
        assertEquals(8, ImageBooks.sampleForWidth(20000, 20000, 1800))
        // Pixel cap: a giant scan at a wide target still samples down.
        assertEquals(16, ImageBooks.sampleForWidth(30000, 30000, 29000))
        // Invalid input is safe.
        assertEquals(1, ImageBooks.sampleForWidth(0, 0, 0))
        assertEquals(1, ImageBooks.sampleForWidth(-5, 100, 100))
    }
}
