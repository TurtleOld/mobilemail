package com.mobilemail.data.repository

import com.mobilemail.data.local.entity.FolderEntity
import com.mobilemail.data.local.entity.MessageEntity
import com.mobilemail.data.model.Attachment
import com.mobilemail.data.model.EmailAddress
import com.mobilemail.data.model.Folder
import com.mobilemail.data.model.FolderRole
import com.mobilemail.data.model.JmapAccount
import com.mobilemail.data.model.JmapEmail
import com.mobilemail.data.model.JmapMailbox
import com.mobilemail.data.model.MessageBody
import com.mobilemail.data.model.MessageDetail
import com.mobilemail.data.model.MessageFlags
import com.mobilemail.data.model.MessageListItem
import com.mobilemail.domain.model.Account as DomainAccount
import java.time.Instant
import java.util.Date

object Mappers {

    fun JmapMailbox.toFolder(): Folder = Folder(
        id = id,
        name = name,
        role = when (role) {
            "inbox" -> FolderRole.INBOX
            "sent" -> FolderRole.SENT
            "drafts" -> FolderRole.DRAFTS
            "trash" -> FolderRole.TRASH
            "spam", "junk" -> FolderRole.SPAM
            "archive" -> FolderRole.ARCHIVE
            else -> FolderRole.CUSTOM
        },
        unreadCount = unreadEmails ?: 0,
        parentId = parentId
    )

    fun JmapEmail.toMessageListItem(parseAttachments: (Any?) -> List<Attachment>): MessageListItem {
        val hasRealAttachments = if (bodyStructure != null) {
            runCatching { parseAttachments(bodyStructure).isNotEmpty() }.getOrDefault(hasAttachment == true)
        } else {
            hasAttachment == true
        }
        return toMessageListItemWithAttachments(hasRealAttachments)
    }

    fun JmapEmail.toMessageListItem(): MessageListItem {
        val hasRealAttachments = when {
            attachments != null -> AttachmentParser.parseAttachments(this).isNotEmpty()
            bodyStructure != null -> runCatching {
                AttachmentParser.parseAttachments(bodyStructure).isNotEmpty()
            }.getOrDefault(hasAttachment == true)
            else -> hasAttachment == true
        }
        return toMessageListItemWithAttachments(hasRealAttachments)
    }

    private fun JmapEmail.toMessageListItemWithAttachments(hasRealAttachments: Boolean): MessageListItem {
        val from = from?.firstOrNull() ?: EmailAddress(email = "unknown")
        val cleanFrom = EmailAddress(
            name = from.name?.takeIf { it.isNotBlank() && it != "null" },
            email = from.email.takeIf { it.isNotBlank() && it != "null" } ?: "unknown"
        )
        val isUnread = keywords?.get("\$seen") != true
        val isStarred = keywords?.get("\$flagged") == true
        val isImportant = keywords?.get("\$important") == true
        return MessageListItem(
            id = id,
            threadId = threadId,
            from = cleanFrom,
            subject = subject ?: "(без темы)",
            snippet = preview ?: "",
            date = parseDateSafe(receivedAt),
            flags = MessageFlags(
                unread = isUnread,
                starred = isStarred,
                important = isImportant,
                hasAttachments = hasRealAttachments
            ),
            size = size
        )
    }

    fun toMessageDetailWithAttachments(email: JmapEmail): MessageDetail = email.toMessageDetail()

    fun JmapEmail.toMessageDetail(): MessageDetail = buildMessageDetail(
        attachments = AttachmentParser.parseAttachments(this),
        inlineResources = AttachmentParser.parseInlineResources(this),
        pendingUnread = null
    )

    fun JmapEmail.toMessageDetail(
        parseAttachments: (Any?) -> List<Attachment>,
        pendingUnread: Boolean? = null
    ): MessageDetail {
        val attachments = if (bodyStructure != null) {
            runCatching { parseAttachments(bodyStructure) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        return buildMessageDetail(
            attachments = attachments,
            inlineResources = AttachmentParser.parseInlineResources(this),
            pendingUnread = pendingUnread
        )
    }

    private fun JmapEmail.buildMessageDetail(
        attachments: List<Attachment>,
        inlineResources: List<com.mobilemail.data.model.InlineResource>,
        pendingUnread: Boolean?
    ): MessageDetail {
        val cleanFrom = cleanAddress(from?.firstOrNull())
        val (textBody, htmlBody) = parseBodyText()
        val isUnreadFromServer = keywords?.get("\$seen") != true
        val isStarred = keywords?.get("\$flagged") == true
        val isImportant = keywords?.get("\$important") == true

        return MessageDetail(
            id = id,
            threadId = threadId,
            mailboxIds = mailboxIds.keys,
            from = cleanFrom,
            to = to?.map { cleanAddress(it) } ?: emptyList(),
            cc = cc?.map { cleanAddress(it) },
            bcc = bcc?.map { cleanAddress(it) },
            subject = subject ?: "(без темы)",
            date = parseDateSafe(receivedAt),
            body = MessageBody(text = textBody, html = htmlBody),
            attachments = attachments,
            flags = MessageFlags(
                unread = pendingUnread ?: isUnreadFromServer,
                starred = isStarred,
                important = isImportant,
                hasAttachments = hasAttachment == true || attachments.isNotEmpty()
            ),
            messageId = messageId,
            inReplyTo = inReplyTo,
            references = references,
            inlineResources = inlineResources,
            headers = headers
        )
    }

    private fun cleanAddress(addr: com.mobilemail.data.model.EmailAddress?): EmailAddress = EmailAddress(
        name = addr?.name?.takeIf { it.isNotBlank() && it != "null" },
        email = addr?.email?.takeIf { it.isNotBlank() && it != "null" } ?: "unknown"
    )

    private fun JmapEmail.parseBodyText(): Pair<String?, String?> {
        var textBody: String? = this.textBody
            ?.mapNotNull { part -> bodyValues?.get(part.partId)?.value }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
        var htmlBody: String? = this.htmlBody
            ?.mapNotNull { part -> bodyValues?.get(part.partId)?.value }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString("\n")

        if (textBody == null && htmlBody == null) {
            bodyValues?.values?.firstOrNull()?.let {
                val content = it.value.trim()
                val looksLikeHtml = content.startsWith("<") &&
                    (content.contains("<html") || content.contains("<body") ||
                     content.contains("<div") || content.contains("<p"))
                if (looksLikeHtml) htmlBody = it.value else textBody = it.value
            }
        }
        return Pair(textBody, htmlBody)
    }

    fun JmapAccount.toDomainAccount(accountId: String, sessionUsername: String? = null): DomainAccount {
        val resolvedEmail = when {
            !username.isNullOrBlank() -> username
            !sessionUsername.isNullOrBlank() && sessionUsername.contains("@") -> sessionUsername
            name.isNotBlank() && name.contains("@") -> name
            accountId.isNotBlank() && accountId.contains("@") -> accountId
            accountId.isNotBlank() -> accountId
            else -> name
        }
        return DomainAccount(
            id = accountId,
            email = resolvedEmail,
            displayName = name.ifBlank { resolvedEmail }
        )
    }

    private fun parseDateSafe(receivedAt: String?): Date = try {
        Date.from(Instant.parse(receivedAt))
    } catch (e: Exception) {
        Date()
    }
    fun FolderEntity.toFolder(): Folder {
        return Folder(
            id = this.id,
            name = this.name,
            role = this.role,
            unreadCount = this.unreadCount,
            parentId = this.parentId
        )
    }

    fun Folder.toFolderEntity(accountId: String, localAccountId: String): FolderEntity {
        return FolderEntity(
            localAccountId = localAccountId,
            id = this.id,
            accountId = accountId,
            name = this.name,
            role = this.role,
            unreadCount = this.unreadCount,
            queryState = null,
            parentId = this.parentId
        )
    }

    fun MessageEntity.toMessageListItem(): MessageListItem {
        return MessageListItem(
            id = this.id,
            threadId = this.threadId,
            from = EmailAddress(name = this.fromName, email = this.fromEmail),
            subject = this.subject,
            snippet = this.snippet,
            date = this.date,
            flags = MessageFlags(
                unread = this.isUnread,
                starred = this.isStarred,
                important = this.isImportant,
                hasAttachments = this.hasAttachments
            ),
            size = this.size,
            threadCount = this.threadCount
        )
    }

    fun MessageEntity.toMessageDetail(): MessageDetail {
        return MessageDetail(
            id = this.id,
            threadId = this.threadId,
            mailboxIds = if (this.mailboxIds == null) {
                setOf(this.folderId)
            } else {
                MessageDetailCodec.decodeMailboxIds(this.mailboxIds)
            },
            from = EmailAddress(name = this.fromName, email = this.fromEmail),
            to = MessageDetailCodec.decodeAddresses(this.toAddresses).orEmpty(),
            cc = MessageDetailCodec.decodeAddresses(this.ccAddresses),
            bcc = MessageDetailCodec.decodeAddresses(this.bccAddresses),
            subject = this.subject,
            date = this.date,
            body = MessageBody(text = this.textBody, html = this.htmlBody),
            attachments = MessageDetailCodec.decodeAttachments(this.attachments),
            flags = MessageFlags(
                unread = this.isUnread,
                starred = this.isStarred,
                important = this.isImportant,
                hasAttachments = this.hasAttachments
            ),
            messageId = MessageDetailCodec.decodeStringList(this.messageIdHeaders),
            inReplyTo = MessageDetailCodec.decodeStringList(this.inReplyToHeaders),
            references = MessageDetailCodec.decodeStringList(this.referenceHeaders),
            inlineResources = MessageDetailCodec.decodeInlineResources(this.inlineResources)
        )
    }

    fun MessageListItem.toMessageEntity(
        folderId: String,
        accountId: String,
        localAccountId: String
    ): MessageEntity {
        return MessageEntity(
            localAccountId = localAccountId,
            id = this.id,
            threadId = this.threadId,
            folderId = folderId,
            accountId = accountId,
            fromName = this.from.name,
            fromEmail = this.from.email,
            subject = this.subject,
            snippet = this.snippet,
            date = this.date,
            isUnread = this.flags.unread,
            isStarred = this.flags.starred,
            isImportant = this.flags.important,
            hasAttachments = this.flags.hasAttachments,
            size = this.size,
            textBody = null,
            htmlBody = null,
            threadCount = this.threadCount
        )
    }

    fun MessageDetail.toMessageEntity(
        folderId: String,
        accountId: String,
        localAccountId: String
    ): MessageEntity {
        return MessageEntity(
            localAccountId = localAccountId,
            id = this.id,
            threadId = this.threadId,
            folderId = folderId,
            accountId = accountId,
            fromName = this.from.name,
            fromEmail = this.from.email,
            subject = this.subject,
            snippet = "", // TODO: извлекать из body
            date = this.date,
            isUnread = this.flags.unread,
            isStarred = this.flags.starred,
            isImportant = this.flags.important,
            hasAttachments = this.flags.hasAttachments,
            size = 0, // TODO: вычислять размер
            textBody = this.body.text,
            htmlBody = this.body.html,
            toAddresses = MessageDetailCodec.encodeAddresses(this.to),
            ccAddresses = MessageDetailCodec.encodeAddresses(this.cc),
            bccAddresses = MessageDetailCodec.encodeAddresses(this.bcc),
            attachments = MessageDetailCodec.encodeAttachments(this.attachments),
            mailboxIds = MessageDetailCodec.encodeMailboxIds(this.mailboxIds),
            messageIdHeaders = MessageDetailCodec.encodeStringList(this.messageId),
            inReplyToHeaders = MessageDetailCodec.encodeStringList(this.inReplyTo),
            referenceHeaders = MessageDetailCodec.encodeStringList(this.references),
            contentLoaded = true,
            inlineResources = MessageDetailCodec.encodeInlineResources(this.inlineResources)
        )
    }

    fun MessageEntity.withMessageDetail(detail: MessageDetail): MessageEntity = copy(
        threadId = detail.threadId,
        fromName = detail.from.name,
        fromEmail = detail.from.email,
        subject = detail.subject,
        date = detail.date,
        isUnread = detail.flags.unread,
        isStarred = detail.flags.starred,
        isImportant = detail.flags.important,
        hasAttachments = detail.flags.hasAttachments,
        textBody = detail.body.text,
        htmlBody = detail.body.html,
        toAddresses = MessageDetailCodec.encodeAddresses(detail.to),
        ccAddresses = MessageDetailCodec.encodeAddresses(detail.cc),
        bccAddresses = MessageDetailCodec.encodeAddresses(detail.bcc),
        attachments = MessageDetailCodec.encodeAttachments(detail.attachments),
        mailboxIds = MessageDetailCodec.encodeMailboxIds(detail.mailboxIds),
        messageIdHeaders = MessageDetailCodec.encodeStringList(detail.messageId),
        inReplyToHeaders = MessageDetailCodec.encodeStringList(detail.inReplyTo),
        referenceHeaders = MessageDetailCodec.encodeStringList(detail.references),
        contentLoaded = true,
        inlineResources = MessageDetailCodec.encodeInlineResources(detail.inlineResources)
    )
}
