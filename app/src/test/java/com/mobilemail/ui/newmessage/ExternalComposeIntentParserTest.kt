package com.mobilemail.ui.newmessage

import android.net.TestContentUri
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalComposeIntentParserTest {

    @After
    fun tearDown() {
        ExternalComposeIntentStore.clear()
    }

    @Test
    fun `parseMailtoUri extracts recipients subject body and preserves plus sign`() {
        val draft = ExternalComposeIntentParser.parseMailtoUri(
            "mailto:alice+tag@example.com,bob@example.com" +
                "?cc=cc@example.com&bcc=bcc@example.com&subject=Hello%20World&body=Line1%0ALine2"
        )
        assertNotNull(draft)
        assertEquals(listOf("alice+tag@example.com", "bob@example.com"), draft?.to)
        assertEquals(listOf("cc@example.com"), draft?.cc)
        assertEquals(listOf("bcc@example.com"), draft?.bcc)
        assertEquals("Hello World", draft?.subject)
        assertEquals("Line1\nLine2", draft?.body)
    }

    @Test
    fun `parseMailtoUri rejects non mailto scheme`() {
        assertNull(ExternalComposeIntentParser.parseMailtoUri("https://example.com/?to=a@b.com"))
    }

    @Test
    fun `isSafeAttachmentUri allows external content uri and rejects file other schemes and own fileprovider`() {
        val ownPkg = "com.mobilemail"
        assertTrue(
            ExternalComposeIntentParser.isSafeAttachmentUri(
                TestContentUri("content", "com.android.providers.media.documents", "/doc/1"),
                ownPkg
            )
        )
        assertFalse(
            ExternalComposeIntentParser.isSafeAttachmentUri(
                TestContentUri("file", "", "/data/data/com.mobilemail/databases/mail.db"),
                ownPkg
            )
        )
        assertFalse(
            ExternalComposeIntentParser.isSafeAttachmentUri(
                TestContentUri("https", "example.com", "/secret.pdf"),
                ownPkg
            )
        )
        assertFalse(
            ExternalComposeIntentParser.isSafeAttachmentUri(
                TestContentUri("content", "com.mobilemail.fileprovider", "/cache/internal.txt"),
                ownPkg
            )
        )
        assertFalse(
            ExternalComposeIntentParser.isSafeAttachmentUri(
                TestContentUri("content", "COM.MOBILEMAIL.FILEPROVIDER", "/cache/internal.txt"),
                ownPkg
            )
        )
        assertFalse(
            ExternalComposeIntentParser.isSafeAttachmentUri(
                TestContentUri("content", null, "/no-authority"),
                ownPkg
            )
        )
    }

    @Test
    fun `ExternalComposeIntentStore defers draft while PIN is locked`() {
        val draft = ExternalComposeDraft(to = listOf("alice@example.com"), subject = "Secret")
        ExternalComposeIntentStore.publish(draft)

        assertNull(ExternalComposeIntentStore.consumeIfUnlocked(isPinLocked = true))
        assertEquals(draft, ExternalComposeIntentStore.pendingDraft.value)

        val unlocked = ExternalComposeIntentStore.consumeIfUnlocked(isPinLocked = false)
        assertEquals(draft, unlocked)
        assertNull(ExternalComposeIntentStore.pendingDraft.value)
    }
}
