package com.mobilemail.ui.messagedetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentPreviewPolicyTest {

    @Test
    fun `images and pdf are previewed inline`() {
        assertEquals(AttachmentPreviewKind.IMAGE, AttachmentPreviewPolicy.previewKind("photo.png", "image/png"))
        assertEquals(AttachmentPreviewKind.IMAGE, AttachmentPreviewPolicy.previewKind("photo.webp", "image/webp"))
        assertEquals(AttachmentPreviewKind.PDF, AttachmentPreviewPolicy.previewKind("doc.pdf", "application/pdf"))
        assertTrue(AttachmentPreviewPolicy.isPreviewable("doc.pdf", "application/pdf; charset=binary"))
    }

    @Test
    fun `installable packages stay blocked even with previewable mime`() {
        assertEquals(
            AttachmentPreviewKind.EXTERNAL,
            AttachmentPreviewPolicy.previewKind("update.apk", "application/vnd.android.package-archive")
        )
        assertFalse(AttachmentPreviewPolicy.isPreviewable("update.apk", "image/png"))
        assertFalse(AttachmentPreviewPolicy.isPreviewable("bundle.apks", "application/octet-stream"))
    }

    @Test
    fun `other mime types fall back to external open`() {
        assertEquals(
            AttachmentPreviewKind.EXTERNAL,
            AttachmentPreviewPolicy.previewKind("archive.zip", "application/zip")
        )
    }
}
