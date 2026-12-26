package com.mobilemail.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.Entity
import androidx.room.TypeConverters
import com.mobilemail.data.local.converter.DateConverter
import java.util.Date

@Entity(
    tableName = "messages",
    primaryKeys = ["localAccountId", "folderId", "id"],
    indices = [
        Index(value = ["localAccountId", "folderId", "date"]),
        Index(value = ["localAccountId"]),
        Index(value = ["folderId"]),
        Index(value = ["date"]),
        Index(value = ["localAccountId", "threadId"]),
        Index(value = ["localAccountId", "fromEmail"]),
        Index(value = ["syncedAt"])
    ]
)
@TypeConverters(DateConverter::class)
data class MessageEntity(
    val localAccountId: String,
    val id: String,
    val threadId: String,
    val folderId: String,
    val accountId: String,
    val fromName: String?,
    val fromEmail: String,
    val subject: String,
    val snippet: String,
    val date: Date,
    val isUnread: Boolean,
    val isStarred: Boolean,
    val isImportant: Boolean,
    val hasAttachments: Boolean,
    val size: Long,
    val textBody: String?,
    val htmlBody: String?,
    val syncedAt: Long = System.currentTimeMillis(),
    val toAddresses: String? = null,
    val ccAddresses: String? = null,
    val bccAddresses: String? = null,
    val attachments: String? = null,
    val mailboxIds: String? = null,
    val messageIdHeaders: String? = null,
    val inReplyToHeaders: String? = null,
    val referenceHeaders: String? = null,
    @ColumnInfo(defaultValue = "0")
    val contentLoaded: Boolean = false,
    @ColumnInfo(defaultValue = "1")
    val threadCount: Int = 1,
    val inlineResources: String? = null
)
