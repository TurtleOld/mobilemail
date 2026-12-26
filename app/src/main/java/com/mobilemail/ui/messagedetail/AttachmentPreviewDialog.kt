package com.mobilemail.ui.messagedetail

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.mobilemail.R
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_PDF_PREVIEW_PAGES = 10
private const val PDF_PREVIEW_WIDTH_PX = 1080
private const val MAX_IMAGE_PREVIEW_DIMENSION_PX = 2048

private sealed interface PreviewLoadState {
    data object Loading : PreviewLoadState
    data class Image(val bitmap: Bitmap) : PreviewLoadState
    data class Pages(val bitmaps: List<Bitmap>) : PreviewLoadState
    data object Failed : PreviewLoadState
}

@Composable
internal fun AttachmentPreviewDialog(
    preview: AttachmentPreview,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = preview.filename,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = preview.mimeType,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.detail_attachment_preview_close))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 520.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when (preview.kind) {
                        AttachmentPreviewKind.IMAGE -> ImageAttachmentPreview(preview.filePath)
                        AttachmentPreviewKind.PDF -> PdfAttachmentPreview(preview.filePath)
                        AttachmentPreviewKind.EXTERNAL -> PreviewErrorText()
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewErrorText() {
    Text(
        text = stringResource(R.string.detail_attachment_preview_error),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun PreviewLoading() {
    CircularProgressIndicator()
}

@Composable
private fun ImageAttachmentPreview(filePath: String) {
    val state by produceState<PreviewLoadState>(initialValue = PreviewLoadState.Loading, filePath) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bitmap = decodePreviewBitmap(filePath)
                if (bitmap != null) PreviewLoadState.Image(bitmap) else PreviewLoadState.Failed
            }.getOrDefault(PreviewLoadState.Failed)
        }
    }
    when (val current = state) {
        is PreviewLoadState.Image -> Image(
            bitmap = current.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth(),
        )
        PreviewLoadState.Loading -> PreviewLoading()
        else -> PreviewErrorText()
    }
}

@Composable
private fun PdfAttachmentPreview(filePath: String) {
    val state by produceState<PreviewLoadState>(initialValue = PreviewLoadState.Loading, filePath) {
        value = withContext(Dispatchers.IO) { renderPdfPages(filePath) }
    }
    when (val current = state) {
        is PreviewLoadState.Pages -> LazyColumn(modifier = Modifier.fillMaxWidth()) {
            itemsIndexed(current.bitmaps) { index, bitmap ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.detail_attachment_preview_page, index + 1),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                    )
                }
            }
        }
        PreviewLoadState.Loading -> PreviewLoading()
        else -> PreviewErrorText()
    }
}

private fun decodePreviewBitmap(filePath: String): Bitmap? {
    val file = File(filePath)
    if (!file.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(filePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_IMAGE_PREVIEW_DIMENSION_PX) {
        sampleSize *= 2
    }
    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return BitmapFactory.decodeFile(filePath, options)
}

private fun renderPdfPages(filePath: String): PreviewLoadState {
    val file = File(filePath)
    if (!file.isFile) return PreviewLoadState.Failed
    return runCatching {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(descriptor)
        try {
            val pageCount = minOf(renderer.pageCount, MAX_PDF_PREVIEW_PAGES)
            val bitmaps = (0 until pageCount).map { index ->
                val page = renderer.openPage(index)
                try {
                    val width = PDF_PREVIEW_WIDTH_PX
                    val height = maxOf(1, (width.toFloat() * page.height / page.width).toInt())
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } finally {
                    page.close()
                }
            }
            PreviewLoadState.Pages(bitmaps)
        } finally {
            renderer.close()
            descriptor.close()
        }
    }.getOrDefault(PreviewLoadState.Failed)
}
