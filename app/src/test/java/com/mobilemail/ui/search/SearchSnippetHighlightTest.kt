package com.mobilemail.ui.search

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSnippetHighlightTest {

    @Test
    fun `buildHighlightedSnippet styles text inside mark tags only`() {
        val result = buildHighlightedSnippet(
            rawText = "Weekly <mark>invoice</mark> is due",
            highlightBackground = Color.Yellow,
            highlightColor = Color.Black
        )

        assertEquals("Weekly invoice is due", result.text)
        assertEquals(1, result.spanStyles.size)
        val span = result.spanStyles.single()
        assertEquals("invoice", result.text.substring(span.start, span.end))
        assertEquals(Color.Yellow, span.item.background)
        assertEquals(Color.Black, span.item.color)
    }

    @Test
    fun `buildHighlightedSnippet leaves unclosed mark tag untouched`() {
        val raw = "Unclosed <mark>invoice text"
        val result = buildHighlightedSnippet(raw, Color.Yellow, Color.Black)

        assertEquals(raw, result.text)
        assertTrue(result.spanStyles.isEmpty())
    }

    @Test
    fun `buildHighlightedSnippet does not interpret script or other html tags`() {
        val raw = "<script>alert(1)</script> and <mark>safe</mark>"
        val result = buildHighlightedSnippet(raw, Color.Yellow, Color.Black)

        assertEquals("<script>alert(1)</script> and safe", result.text)
        assertEquals(1, result.spanStyles.size)
        val span = result.spanStyles.single()
        assertEquals("safe", result.text.substring(span.start, span.end))
    }
}
