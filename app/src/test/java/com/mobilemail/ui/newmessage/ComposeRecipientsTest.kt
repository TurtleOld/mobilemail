package com.mobilemail.ui.newmessage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeRecipientsTest {

    @Test
    fun `parseRecipients splits comma semicolon and newline and skips blanks`() {
        val parsed = parseRecipients(" a@example.com, b@example.com; \n c@example.com , ")

        assertEquals(listOf("a@example.com", "b@example.com", "c@example.com"), parsed)
        assertTrue(parseRecipients("  , ; \n ").isEmpty())
    }

    @Test
    fun `appendRecipient rejects duplicates case-insensitively`() {
        val initial = "Alice@Example.com, bob@example.com"

        assertEquals(
            "Alice@Example.com, bob@example.com, CAROL@example.com",
            appendRecipient(initial, "CAROL@example.com")
        )
        assertEquals(initial, appendRecipient(initial, "alice@example.com"))
        assertTrue(parseRecipients(" ").isEmpty())
    }

    @Test
    fun `removeRecipient removes by case-insensitive address only`() {
        val raw = "a@example.com, B@Example.com, c@example.com"

        assertEquals("a@example.com, c@example.com", removeRecipient(raw, "b@example.com"))
        assertEquals("a@example.com, B@Example.com, c@example.com", removeRecipient(raw, "missing@example.com"))
    }

    @Test
    fun `invalidRecipients reports malformed addresses and accepts boundary values`() {
        assertEquals(
            listOf("not-an-email", "user@", "user@example"),
            invalidRecipients("ok@example.com, not-an-email; user@, user@example")
        )
        assertTrue(invalidRecipients("a+b@sub.example.co.uk, c_d@example.io").isEmpty())
        assertTrue(invalidRecipients("   ").isEmpty())
    }

    @Test
    fun `controller commits valid input into chips and rejects invalid input`() {
        val controller = RecipientFieldController()
        var value = ""
        var updates = 0

        controller.input = "first@example.com, second@example.com"
        assertNull(controller.commit(value) { value = it; updates++ })
        assertEquals("first@example.com, second@example.com", value)
        assertEquals("", controller.input)
        assertEquals(1, updates)

        controller.input = "broken"
        val error = controller.commit(value) { value = it; updates++ }
        assertTrue(error.orEmpty().contains("broken"))
        assertEquals("broken", controller.input)
        assertEquals(1, updates)

        controller.input = " FIRST@example.com "
        assertNull(controller.commit(value) { value = it; updates++ })
        assertEquals("first@example.com, second@example.com", value)
        assertEquals("duplicate input must not produce a redundant update", 1, updates)
        assertNull(controller.error)
        assertFalse(controller.input.isNotEmpty())
    }
}
