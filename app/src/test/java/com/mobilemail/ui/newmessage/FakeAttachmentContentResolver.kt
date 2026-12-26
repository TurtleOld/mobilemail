package com.mobilemail.ui.newmessage

import android.content.ContentResolver
import android.database.Cursor
import android.provider.OpenableColumns
import java.io.ByteArrayInputStream
import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock

internal fun fakeAttachmentContentResolver(
    name: String,
    mimeType: String,
    bytes: ByteArray
): ContentResolver {
    val cursor = Mockito.mock(Cursor::class.java, object : org.mockito.stubbing.Answer<Any?> {
        override fun answer(invocation: InvocationOnMock): Any? =
            when (invocation.method.name) {
                "moveToFirst", "moveToNext" -> invocation.method.name == "moveToFirst"
                "getColumnIndexOrThrow" -> when (invocation.getArgument<Any?>(0)) {
                    OpenableColumns.DISPLAY_NAME -> 0
                    OpenableColumns.SIZE -> 1
                    else -> -1
                }
                "getString" -> name
                "getLong" -> bytes.size.toLong()
                "getCount" -> 1
                "isNull" -> false
                "close" -> null
                else -> null
            }
    })
    return Mockito.mock(ContentResolver::class.java, object : org.mockito.stubbing.Answer<Any?> {
        override fun answer(invocation: InvocationOnMock): Any? =
            when (invocation.method.name) {
                "getType" -> mimeType
                "openInputStream" -> ByteArrayInputStream(bytes)
                "query" -> cursor
                else -> null
            }
    })
}
