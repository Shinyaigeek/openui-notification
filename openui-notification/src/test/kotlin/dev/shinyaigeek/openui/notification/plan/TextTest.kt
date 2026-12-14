package dev.shinyaigeek.openui.notification.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextTest {
    @Test
    fun `markdown keeps the words and marks the styles`() {
        val text = Markdown.render("Use `adb` to **install** the _sample_ from [here](https://example.com).")
        assertEquals("Use adb to install the sample from here.", text.text)
        assertEquals(
            listOf(RichText.Style.Code to "adb", RichText.Style.Bold to "install", RichText.Style.Italic to "sample", RichText.Style.Underline to "here"),
            text.spans.map { it.style to text.text.substring(it.start, it.end) },
        )
    }

    @Test
    fun `a fenced block is code and its fences are not text`() {
        val text = Markdown.render("Run:\n```sh\n./gradlew test\n```")
        assertEquals("Run:\n./gradlew test", text.text)
        assertEquals(RichText.Style.Code, text.spans.single().style)
    }

    @Test
    fun `cutting styled text keeps only the styles that still apply`() {
        val text = Markdown.render("**bold** then plain then `code`").take(9)
        assertEquals("bold then", text.text)
        assertEquals(listOf(RichText.Span(0, 4, RichText.Style.Bold)), text.spans)
    }

    @Test
    fun `the estimate wraps full-width text about twice as soon as latin text`() {
        val latin = TextMeasure.Estimate.lines("a".repeat(200), 14f, 291f)
        val kana = TextMeasure.Estimate.lines("あ".repeat(200), 14f, 291f)
        assertTrue("latin $latin, kana $kana", kana in (latin * 3 / 2)..(latin * 2))
    }

    @Test
    fun `the estimate breaks at spaces and honours newlines`() {
        val ends = TextMeasure.Estimate.lineEnds("one two three\nfour", 10f, 40f)
        assertEquals(listOf("one ", "two ", "three\n", "four"), ends.indices.map { "one two three\nfour".substring(if (it == 0) 0 else ends[it - 1], ends[it]) })
    }
}
