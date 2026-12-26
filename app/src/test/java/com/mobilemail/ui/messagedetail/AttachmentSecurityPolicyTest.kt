package com.mobilemail.ui.messagedetail

import com.mobilemail.domain.model.EmailAddress
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentSecurityPolicyTest {

    @Test
    fun `blocks android installer extensions regardless of case or trailing characters`() {
        assertTrue(AttachmentSecurityPolicy.isInstallablePackage("update.apk", "application/octet-stream"))
        assertTrue(AttachmentSecurityPolicy.isInstallablePackage("BUNDLE.APKS", "application/octet-stream"))
        assertTrue(AttachmentSecurityPolicy.isInstallablePackage("game.xapk. ", "application/octet-stream"))
    }

    @Test
    fun `blocks android installer mime types regardless of filename`() {
        assertTrue(
            AttachmentSecurityPolicy.isInstallablePackage(
                "invoice.pdf",
                "application/vnd.android.package-archive"
            )
        )
        assertTrue(
            AttachmentSecurityPolicy.isInstallablePackage(
                "data.bin",
                "APPLICATION/VND.ANDROID.PACKAGE-ARCHIVE; charset=binary"
            )
        )
    }

    @Test
    fun `blocks cached file with installer extension even when metadata looks safe`() {
        assertTrue(
            AttachmentSecurityPolicy.isBlockedStoredFile(
                storedFile = File("/cache/incoming_attachments/a/b/payload.apk"),
                metadataFilename = "invoice.pdf",
                mimeType = "application/pdf"
            )
        )
        assertTrue(
            AttachmentSecurityPolicy.isBlockedStoredFile(
                storedFile = File("/cache/incoming_attachments/a/b/bundle.apks"),
                metadataFilename = "report.pdf",
                mimeType = "application/octet-stream"
            )
        )
        assertTrue(
            AttachmentSecurityPolicy.isBlockedStoredFile(
                storedFile = File("/cache/incoming_attachments/a/b/game.xapk"),
                metadataFilename = "document.txt",
                mimeType = "text/plain"
            )
        )
        assertFalse(
            AttachmentSecurityPolicy.isBlockedStoredFile(
                storedFile = File("/cache/incoming_attachments/a/b/report.pdf"),
                metadataFilename = "report.pdf",
                mimeType = "application/pdf"
            )
        )
    }

    @Test
    fun `allows regular document and archive attachments`() {
        assertFalse(AttachmentSecurityPolicy.isInstallablePackage("report.pdf", "application/pdf"))
        assertFalse(AttachmentSecurityPolicy.isInstallablePackage("photo.png", "image/png"))
        assertFalse(AttachmentSecurityPolicy.isInstallablePackage("archive.zip", "application/zip"))
        assertFalse(AttachmentSecurityPolicy.isInstallablePackage("apk_notes.txt", "text/plain"))
    }

    @Test
    fun `header formatter always reveals real sender email next to display name`() {
        val spoofed = EmailAddress(name = "support@bank.example", email = "attacker@evil.example")
        assertEquals("support@bank.example <attacker@evil.example>", formatEmailAddressForHeader(spoofed))

        val sameAsEmail = EmailAddress(name = "alice@example.com", email = "ALICE@example.com")
        assertEquals("ALICE@example.com", formatEmailAddressForHeader(sameAsEmail))

        val emailOnly = EmailAddress(name = null, email = "bob@example.com")
        assertEquals("bob@example.com", formatEmailAddressForHeader(emailOnly))
    }
}
