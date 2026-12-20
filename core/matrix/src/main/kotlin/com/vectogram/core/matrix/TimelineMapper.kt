package com.vectogram.core.matrix

import com.vectogram.core.model.DeliveryStatus
import com.vectogram.core.model.MessageKind
import com.vectogram.core.model.ReactionItem
import com.vectogram.core.model.ReplyPreview
import com.vectogram.core.model.RoomSummary
import com.vectogram.core.model.StickerItem
import com.vectogram.core.model.StickerPack
import com.vectogram.core.model.StickerPackRef
import com.vectogram.core.model.TimelineMessage
import org.matrix.rustcomponents.sdk.EmbeddedEventDetails
import org.matrix.rustcomponents.sdk.EncryptedMessage
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.EventSendState
import org.matrix.rustcomponents.sdk.EventTimelineItem
import org.matrix.rustcomponents.sdk.ImagePack
import org.matrix.rustcomponents.sdk.InReplyToDetails
import org.matrix.rustcomponents.sdk.LatestEventValue
import org.matrix.rustcomponents.sdk.MessageFormat
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.MsgLikeKind
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.Reaction
import org.matrix.rustcomponents.sdk.RoomInfo
import org.matrix.rustcomponents.sdk.RoomNotificationMode
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.TimelineItemContent
import uniffi.matrix_sdk_base.EncryptionState
import uniffi.matrix_sdk_ui.LatestEventValueLocalState

internal object TimelineMapper {

    fun mapTimelineItems(
        roomId: String,
        items: List<TimelineItem>,
        ownUserId: String,
        homeserverUrl: String?,
        memberProfiles: Map<String, Pair<String?, String?>> = emptyMap(),
        onMediaSourceDiscovered: ((String, org.matrix.rustcomponents.sdk.MediaSource) -> Unit)? = null,
        onReplyDetailsMissing: ((String) -> Unit)? = null,
    ): List<TimelineMessage> {
        val result = ArrayList<TimelineMessage>(items.size)
        for (item in items) {
            val event = runCatching { item.asEvent() }.getOrNull() ?: continue
            val mapped = mapEventTimelineItem(
                roomId = roomId,
                event = event,
                ownUserId = ownUserId,
                homeserverUrl = homeserverUrl,
                memberProfiles = memberProfiles,
                onMediaSourceDiscovered = onMediaSourceDiscovered,
                onReplyDetailsMissing = onReplyDetailsMissing,
            ) ?: continue
            result.add(mapped)
        }

        // Second pass: fill any still-pending reply previews immediately from already-loaded timeline items
        val byEventId = result.associateBy { it.eventId }
        return result.map { msg ->
            val reply = msg.replyTo
            if (reply != null && (reply.bodyPreview == "..." || reply.bodyPreview.isBlank() || reply.senderName.isBlank())) {
                val target = byEventId[reply.eventId]
                if (target != null) {
                    msg.copy(
                        replyTo = reply.copy(
                            senderId = target.senderId,
                            senderName = target.senderName,
                            bodyPreview = summarizeTimelineMessageForReply(target),
                            thumbnailUrl = reply.thumbnailUrl ?: when (val k = target.kind) {
                                is MessageKind.Image -> k.thumbnailUrl ?: k.resolvedUrl
                                is MessageKind.Video -> k.thumbnailUrl
                                is MessageKind.Sticker -> k.resolvedUrl
                                else -> null
                            },
                            isSticker = target.kind is MessageKind.Sticker,
                        ),
                    )
                } else {
                    msg
                }
            } else {
                msg
            }
        }
    }

    fun mapEventTimelineItem(
        roomId: String,
        event: EventTimelineItem,
        ownUserId: String,
        homeserverUrl: String?,
        memberProfiles: Map<String, Pair<String?, String?>> = emptyMap(),
        onMediaSourceDiscovered: ((String, org.matrix.rustcomponents.sdk.MediaSource) -> Unit)? = null,
        onReplyDetailsMissing: ((String) -> Unit)? = null,
    ): TimelineMessage? {
        val rawJson by lazy(LazyThreadSafetyMode.NONE) {
            runCatching { event.lazyProvider.latestJson() }.getOrNull()
        }
        val (eventId, transactionId) = when (val id = event.eventOrTransactionId) {
            is EventOrTransactionId.EventId -> id.eventId to null
            is EventOrTransactionId.TransactionId -> id.transactionId to id.transactionId
        }

        val (kind, isEdited, replyTo) = when (val content = event.content) {
            is TimelineItemContent.MsgLike -> {
                val msgLike = content.content
                val plainForFallback = when (val k = msgLike.kind) {
                    is MsgLikeKind.Message -> k.content.body
                    else -> null
                }
                val mappedReply = msgLike.inReplyTo?.let { details ->
                    mapReplyPreview(
                        details = details,
                        homeserverUrl = homeserverUrl,
                        memberProfiles = memberProfiles,
                        parentPlainBody = plainForFallback,
                        onMissingDetails = {
                            if (transactionId == null && eventId.startsWith("$")) {
                                onReplyDetailsMissing?.invoke(eventId)
                            }
                        },
                    )
                }
                when (val k = msgLike.kind) {
                    is MsgLikeKind.Message -> {
                        val msgKind = mapMessageType(
                            msgType = k.content.msgType,
                            fallbackBody = k.content.body,
                            homeserverUrl = homeserverUrl,
                            onMediaSourceDiscovered = onMediaSourceDiscovered,
                        )
                        Triple(msgKind, k.content.isEdited, mappedReply)
                    }

                    is MsgLikeKind.Sticker -> {
                        val mxcUrl = runCatching { k.source.url() }.getOrDefault("")
                        if (mxcUrl.isNotBlank()) onMediaSourceDiscovered?.invoke(mxcUrl, k.source)
                        val meta = StickerEventCodec.decodeStickerMetadata(rawJson, k.body)
                        val stickerKind = MessageKind.Sticker(
                            body = k.body,
                            mxcUrl = mxcUrl,
                            resolvedUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl),
                            width = k.info.width?.toInt(),
                            height = k.info.height?.toInt(),
                            mimeType = k.info.mimetype,
                            emoji = meta.emoji,
                            packInfo = meta.packRef,
                        )
                        val replyPreview = mappedReply ?: meta.replyToEventId?.let { replyEventId ->
                            ReplyPreview(
                                eventId = replyEventId,
                                senderId = "",
                                senderName = "",
                                bodyPreview = "",
                            )
                        }
                        Triple(stickerKind, false, replyPreview)
                    }

                    is MsgLikeKind.Redacted -> {
                        Triple(MessageKind.Redacted, false, null)
                    }

                    is MsgLikeKind.UnableToDecrypt -> {
                        val sessionId = when (val encrypted = k.msg) {
                            is EncryptedMessage.MegolmV1AesSha2 -> encrypted.sessionId
                            else -> null
                        }
                        Triple(MessageKind.UnableToDecrypt(sessionId = sessionId), false, mappedReply)
                    }

                    is MsgLikeKind.Poll -> {
                        Triple(MessageKind.Notice("[Poll]"), false, mappedReply)
                    }

                    is MsgLikeKind.LiveLocation -> {
                        Triple(MessageKind.Notice("[Live Location]"), false, mappedReply)
                    }

                    is MsgLikeKind.Other -> {
                        return null
                    }
                }
            }

            is TimelineItemContent.CallInvite -> {
                Triple(MessageKind.Notice("Started a call"), false, null)
            }

            is TimelineItemContent.RtcNotification -> {
                Triple(MessageKind.Notice("Call notification"), false, null)
            }

            else -> return null
        }

        val (senderName, senderAvatarMxc) = extractProfile(
            userId = event.sender,
            profile = event.senderProfile,
            memberProfiles = memberProfiles,
        )
        val resolvedReplyTo = replyTo?.let { reply ->
            val cachedReplyName = memberProfiles[reply.senderId]?.first?.takeIf { it.isNotBlank() }
            if (cachedReplyName != null && (reply.senderName.isBlank() || reply.senderName == reply.senderId.removePrefix("@").substringBefore(':'))) {
                reply.copy(senderName = cachedReplyName)
            } else {
                reply
            }
        }
        val reactions = mapReactions(event.reactions, ownUserId)
        val status = mapDeliveryStatus(event, ownUserId)
        val isMine = event.isOwn || event.sender == ownUserId
        val canRedact = isMine && kind !is MessageKind.Redacted && transactionId == null

        return TimelineMessage(
            eventId = eventId,
            transactionId = transactionId,
            roomId = roomId,
            senderId = event.sender,
            senderName = senderName,
            senderAvatarUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, senderAvatarMxc, 128, 128),
            isMine = isMine,
            timestamp = event.timestamp.toLong(),
            kind = kind,
            replyTo = resolvedReplyTo,
            reactions = reactions,
            status = status,
            isEdited = isEdited,
            canEdit = event.isEditable && kind is MessageKind.Text,
            canRedact = canRedact,
        )
    }

    fun mapRoomSummary(
        roomInfo: RoomInfo,
        latestEvent: LatestEventValue?,
        draftText: String?,
        ownUserId: String,
        homeserverUrl: String?,
        isSavedMessages: Boolean,
        isMutedOverride: Boolean? = null,
    ): RoomSummary {
        val rawName = roomInfo.displayName?.takeIf { it.isNotBlank() }
            ?: roomInfo.rawName?.takeIf { it.isNotBlank() }
            ?: roomInfo.heroes.firstOrNull()?.let { it.displayName ?: it.userId }
            ?: roomInfo.canonicalAlias
            ?: roomInfo.id

        val name = if (isSavedMessages) "Saved Messages" else rawName
        val isDirect = (roomInfo.isDirect || roomInfo.isDm) && !isSavedMessages
        val directHero = if (isDirect) {
            roomInfo.heroes.firstOrNull { it.userId != ownUserId } ?: roomInfo.heroes.firstOrNull()
        } else {
            null
        }
        val avatarMxc = roomInfo.avatarUrl ?: directHero?.avatarUrl

        val (preview, lastSender, lastTimestamp, lastStatus, isLastFromMe) = extractLatestEventSummary(
            latestEvent = latestEvent,
            ownUserId = ownUserId,
        )

        val unreadCount = maxOf(
            roomInfo.numUnreadMessages.toInt(),
            roomInfo.numUnreadNotifications.toInt(),
            roomInfo.notificationCount.toInt(),
        ).let { count ->
            if (count == 0 && roomInfo.isMarkedUnread) 1 else count
        }

        val highlightCount = maxOf(
            roomInfo.numUnreadMentions.toInt(),
            roomInfo.highlightCount.toInt(),
        )

        val isMuted = isMutedOverride
            ?: (roomInfo.cachedUserDefinedNotificationMode == RoomNotificationMode.MUTE)

        return RoomSummary(
            roomId = roomInfo.id,
            name = name,
            avatarMxcUrl = avatarMxc,
            resolvedAvatarUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, avatarMxc, 128, 128),
            topic = roomInfo.topic,
            isDirect = isDirect,
            isEncrypted = roomInfo.encryptionState == EncryptionState.ENCRYPTED,
            isPinned = roomInfo.isFavourite || isSavedMessages,
            isMuted = isMuted,
            isSavedMessages = isSavedMessages,
            unreadCount = unreadCount,
            highlightCount = highlightCount,
            memberCount = roomInfo.joinedMembersCount.toInt().coerceAtLeast(1),
            lastMessagePreview = preview,
            lastMessageSender = lastSender,
            lastMessageTimestamp = lastTimestamp,
            lastMessageStatus = lastStatus,
            isLastMessageFromMe = isLastFromMe,
            draftText = draftText?.takeIf { it.isNotBlank() },
            directUserId = directHero?.userId,
            isOnline = false,
        )
    }

    fun mapImagePack(
        pack: ImagePack,
        homeserverUrl: String?,
    ): StickerPack? {
        val displayName = pack.displayName?.takeIf { it.isNotBlank() }
            ?: pack.stateKey.takeIf { it.isNotBlank() }
            ?: "Room Stickers"
        val shortName = pack.stateKey.trim().ifBlank {
            displayName.lowercase()
                .replace(Regex("[^a-z0-9_]+"), "_")
                .trim('_')
                .ifBlank { "room_pack" }
        }

        val stickers = pack.images.mapNotNull { img ->
            val mxcUrl = img.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val body = img.body.takeIf { it.isNotBlank() } ?: img.shortcode
            val emoji = body.takeIf { it.length <= 12 && it.any { ch -> ch.code > 0x2000 } } ?: "🙂"
            StickerItem(
                id = "${shortName}_${img.shortcode}",
                body = body,
                emoji = emoji,
                mxcUrl = mxcUrl,
                remoteUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl, 256, 256),
                width = img.info?.width?.toInt() ?: 512,
                height = img.info?.height?.toInt() ?: 512,
                mimeType = img.info?.mimetype ?: "image/webp",
                packRef = StickerPackRef(
                    shortName = shortName,
                    title = displayName,
                    source = StickerPackRef.SOURCE_MATRIX_MSC2545,
                    stickerId = img.shortcode,
                    emoji = emoji,
                ),
            )
        }

        if (stickers.isEmpty()) return null

        val thumbnailMxc = pack.avatarUrl ?: stickers.firstOrNull()?.mxcUrl
        return StickerPack(
            shortName = shortName,
            title = displayName,
            thumbnailUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, thumbnailMxc, 128, 128),
            source = StickerPackRef.SOURCE_MATRIX_MSC2545,
            isSaved = false,
            stickers = stickers,
        )
    }

    private fun mapMessageType(
        msgType: MessageType,
        fallbackBody: String,
        homeserverUrl: String?,
        onMediaSourceDiscovered: ((String, org.matrix.rustcomponents.sdk.MediaSource) -> Unit)? = null,
    ): MessageKind {
        return when (msgType) {
            is MessageType.Text -> {
                val html = msgType.content.formatted?.let { formatted ->
                    if (formatted.format is MessageFormat.Html) formatted.body else null
                }
                MessageKind.Text(
                    body = msgType.content.body,
                    formattedHtml = html,
                )
            }

            is MessageType.Image -> {
                val c = msgType.content
                val mxcUrl = runCatching { c.source.url() }.getOrDefault("")
                if (mxcUrl.isNotBlank()) onMediaSourceDiscovered?.invoke(mxcUrl, c.source)
                val thumbMxc = c.info?.thumbnailSource?.let { ts ->
                    runCatching { ts.url() }.getOrNull()?.also { url ->
                        if (url.isNotBlank()) onMediaSourceDiscovered?.invoke(url, ts)
                    }
                }
                MessageKind.Image(
                    body = c.caption?.takeIf { it.isNotBlank() } ?: c.filename,
                    mxcUrl = mxcUrl,
                    resolvedUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl),
                    thumbnailUrl = MatrixFormatUtils.resolveMxcUrl(
                        homeserverUrl,
                        thumbMxc ?: mxcUrl,
                        512,
                        512,
                    ),
                    width = c.info?.width?.toInt(),
                    height = c.info?.height?.toInt(),
                    mimeType = c.info?.mimetype,
                    sizeBytes = c.info?.size?.toLong(),
                )
            }

            is MessageType.Video -> {
                val c = msgType.content
                val mxcUrl = runCatching { c.source.url() }.getOrDefault("")
                if (mxcUrl.isNotBlank()) onMediaSourceDiscovered?.invoke(mxcUrl, c.source)
                val thumbMxc = c.info?.thumbnailSource?.let { ts ->
                    runCatching { ts.url() }.getOrNull()?.also { url ->
                        if (url.isNotBlank()) onMediaSourceDiscovered?.invoke(url, ts)
                    }
                }
                MessageKind.Video(
                    body = c.caption?.takeIf { it.isNotBlank() } ?: c.filename,
                    mxcUrl = mxcUrl,
                    resolvedUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl),
                    thumbnailUrl = thumbMxc?.let {
                        MatrixFormatUtils.resolveMxcUrl(homeserverUrl, it, 512, 512)
                    },
                    width = c.info?.width?.toInt(),
                    height = c.info?.height?.toInt(),
                    durationMs = c.info?.duration?.toMillis(),
                    mimeType = c.info?.mimetype,
                    sizeBytes = c.info?.size?.toLong(),
                )
            }

            is MessageType.Audio -> {
                val c = msgType.content
                val mxcUrl = runCatching { c.source.url() }.getOrDefault("")
                if (mxcUrl.isNotBlank()) onMediaSourceDiscovered?.invoke(mxcUrl, c.source)
                val waveform = c.audio?.waveform?.map { it.toInt() }.orEmpty()
                val durationMs = c.info?.duration?.toMillis() ?: c.audio?.duration?.toMillis()
                MessageKind.Audio(
                    body = c.caption?.takeIf { it.isNotBlank() } ?: c.filename,
                    mxcUrl = mxcUrl,
                    resolvedUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl),
                    durationMs = durationMs,
                    mimeType = c.info?.mimetype,
                    sizeBytes = c.info?.size?.toLong(),
                    isVoice = c.voice != null,
                    waveform = waveform,
                )
            }

            is MessageType.File -> {
                val c = msgType.content
                val mxcUrl = runCatching { c.source.url() }.getOrDefault("")
                if (mxcUrl.isNotBlank()) onMediaSourceDiscovered?.invoke(mxcUrl, c.source)
                MessageKind.File(
                    fileName = c.filename.ifBlank { c.caption ?: fallbackBody },
                    mxcUrl = mxcUrl,
                    resolvedUrl = MatrixFormatUtils.resolveMxcUrl(homeserverUrl, mxcUrl),
                    mimeType = c.info?.mimetype,
                    sizeBytes = c.info?.size?.toLong(),
                )
            }

            is MessageType.Notice -> {
                MessageKind.Notice(body = msgType.content.body)
            }

            is MessageType.Emote -> {
                val html = msgType.content.formatted?.let { formatted ->
                    if (formatted.format is MessageFormat.Html) formatted.body else null
                }
                MessageKind.Text(
                    body = "* ${msgType.content.body}",
                    formattedHtml = html,
                )
            }

            else -> MessageKind.Text(body = fallbackBody)
        }
    }

    private fun mapReplyPreview(
        details: InReplyToDetails,
        homeserverUrl: String?,
        memberProfiles: Map<String, Pair<String?, String?>> = emptyMap(),
        parentPlainBody: String? = null,
        onMissingDetails: (() -> Unit)? = null,
    ): ReplyPreview {
        val replyEventId = details.eventId()
        return when (val embedded = details.event()) {
            is EmbeddedEventDetails.Ready -> {
                val (senderName, _) = extractProfile(embedded.sender, embedded.senderProfile, memberProfiles)
                val (preview, thumbMxc, isSticker) = summarizeContentForReply(embedded.content)
                ReplyPreview(
                    eventId = replyEventId,
                    senderId = embedded.sender,
                    senderName = senderName,
                    bodyPreview = preview,
                    thumbnailUrl = thumbMxc?.let {
                        MatrixFormatUtils.resolveMxcUrl(homeserverUrl, it, 128, 128)
                    },
                    isSticker = isSticker,
                )
            }

            else -> {
                onMissingDetails?.invoke()
                val parsedFallback = extractMatrixReplyFallbackFromPlainBody(parentPlainBody, memberProfiles)
                ReplyPreview(
                    eventId = replyEventId,
                    senderId = parsedFallback?.first.orEmpty(),
                    senderName = parsedFallback?.second.orEmpty(),
                    bodyPreview = parsedFallback?.third?.takeIf { it.isNotBlank() } ?: "...",
                )
            }
        }
    }

    private fun extractMatrixReplyFallbackFromPlainBody(
        plainBody: String?,
        memberProfiles: Map<String, Pair<String?, String?>>,
    ): Triple<String, String, String>? {
        if (plainBody.isNullOrBlank() || !plainBody.startsWith("> ")) return null
        val quoteLines = mutableListOf<String>()
        for (line in plainBody.lines()) {
            if (line.startsWith("> ")) {
                quoteLines.add(line.removePrefix("> "))
            } else if (line == ">") {
                quoteLines.add("")
            } else {
                break
            }
        }
        if (quoteLines.isEmpty()) return null
        val firstLine = quoteLines.first()
        val match = Regex("^<([^>]+)>\\s*(.*)$").find(firstLine)
        return if (match != null) {
            val rawSender = match.groupValues[1].trim()
            val restFirst = match.groupValues[2]
            val bodyParts = buildList {
                if (restFirst.isNotBlank()) add(restFirst)
                quoteLines.drop(1).filter { it.isNotBlank() }.forEach { add(it) }
            }
            val displayName = memberProfiles[rawSender]?.first?.takeIf { it.isNotBlank() }
                ?: rawSender.removePrefix("@").substringBefore(':')
            Triple(rawSender, displayName, bodyParts.joinToString(" ").trim())
        } else {
            Triple("", "", quoteLines.joinToString(" ").trim())
        }
    }

    private fun stripNestedReplyFallback(body: String): String {
        if (!body.startsWith("> ")) return body
        val lines = body.lines()
        var idx = 0
        while (idx < lines.size && (lines[idx].startsWith("> ") || lines[idx] == ">")) {
            idx++
        }
        while (idx < lines.size && lines[idx].isBlank()) {
            idx++
        }
        return if (idx < lines.size) lines.drop(idx).joinToString("\n") else body
    }

    private fun summarizeTimelineMessageForReply(message: TimelineMessage): String {
        return when (val k = message.kind) {
            is MessageKind.Text -> stripNestedReplyFallback(k.body).ifBlank { "Message" }
            is MessageKind.Image -> k.body.ifBlank { "Photo" }
            is MessageKind.Video -> k.body.ifBlank { "Video" }
            is MessageKind.Audio -> if (k.isVoice) "Voice message" else "Audio"
            is MessageKind.File -> k.fileName.ifBlank { "File" }
            is MessageKind.Sticker -> k.body.ifBlank { "Sticker" }
            is MessageKind.Notice -> k.body
            is MessageKind.Redacted -> "Message deleted"
            is MessageKind.UnableToDecrypt -> "Encrypted message"
        }
    }

    private fun summarizeContentForReply(
        content: TimelineItemContent,
    ): Triple<String, String?, Boolean> {
        if (content !is TimelineItemContent.MsgLike) {
            return Triple("Message", null, false)
        }
        return when (val k = content.content.kind) {
            is MsgLikeKind.Message -> {
                when (val m = k.content.msgType) {
                    is MessageType.Text -> Triple(stripNestedReplyFallback(m.content.body), null, false)
                    is MessageType.Image -> {
                        val mxc = runCatching { m.content.source.url() }.getOrNull()
                        Triple(m.content.caption?.takeIf { it.isNotBlank() } ?: "Photo", mxc, false)
                    }

                    is MessageType.Video -> {
                        val thumb = m.content.info?.thumbnailSource?.let { runCatching { it.url() }.getOrNull() }
                        Triple(m.content.caption?.takeIf { it.isNotBlank() } ?: "Video", thumb, false)
                    }

                    is MessageType.Audio -> {
                        val label = if (m.content.voice != null) "Voice message" else "Audio"
                        Triple(label, null, false)
                    }

                    is MessageType.File -> Triple(m.content.filename.ifBlank { "File" }, null, false)
                    is MessageType.Notice -> Triple(m.content.body, null, false)
                    is MessageType.Emote -> Triple(m.content.body, null, false)
                    else -> Triple(k.content.body, null, false)
                }
            }

            is MsgLikeKind.Sticker -> {
                val mxc = runCatching { k.source.url() }.getOrNull()
                Triple(k.body.ifBlank { "Sticker" }, mxc, true)
            }

            is MsgLikeKind.Redacted -> Triple("Message deleted", null, false)
            is MsgLikeKind.UnableToDecrypt -> Triple("Encrypted message", null, false)
            else -> Triple("Message", null, false)
        }
    }

    private fun mapReactions(
        reactions: List<Reaction>,
        ownUserId: String,
    ): List<ReactionItem> {
        if (reactions.isEmpty()) return emptyList()
        return reactions.map { reaction ->
            val senderIds = reaction.senders.map { it.senderId }
            ReactionItem(
                key = reaction.key,
                count = senderIds.size,
                isSentByMe = senderIds.contains(ownUserId),
                senderIds = senderIds,
            )
        }
    }

    private fun mapDeliveryStatus(
        event: EventTimelineItem,
        ownUserId: String,
    ): DeliveryStatus {
        return when (event.localSendState) {
            is EventSendState.NotSentYet -> DeliveryStatus.SENDING
            is EventSendState.SendingFailed -> DeliveryStatus.FAILED
            is EventSendState.Sent -> DeliveryStatus.SENT
            null -> {
                val readByOthers = event.readReceipts.keys.any { it != ownUserId }
                if (readByOthers) DeliveryStatus.READ else DeliveryStatus.DELIVERED
            }
        }
    }

    private fun extractProfile(
        userId: String,
        profile: ProfileDetails,
        memberProfiles: Map<String, Pair<String?, String?>> = emptyMap(),
    ): Pair<String, String?> {
        val fallbackLocalpart = userId.removePrefix("@").substringBefore(':')
        val cached = memberProfiles[userId]
        return when (profile) {
            is ProfileDetails.Ready -> {
                val name = profile.displayName?.takeIf { it.isNotBlank() }
                    ?: cached?.first?.takeIf { it.isNotBlank() }
                    ?: fallbackLocalpart
                val avatar = profile.avatarUrl?.takeIf { it.isNotBlank() }
                    ?: cached?.second?.takeIf { it.isNotBlank() }
                name to avatar
            }

            else -> {
                val name = cached?.first?.takeIf { it.isNotBlank() } ?: fallbackLocalpart
                val avatar = cached?.second?.takeIf { it.isNotBlank() }
                name to avatar
            }
        }
    }

    private data class LatestSummary(
        val preview: String,
        val senderName: String?,
        val timestamp: Long,
        val status: DeliveryStatus,
        val isFromMe: Boolean,
    )

    private fun extractLatestEventSummary(
        latestEvent: LatestEventValue?,
        ownUserId: String,
    ): LatestSummary {
        return when (latestEvent) {
            is LatestEventValue.Remote -> {
                val (senderName, _) = extractProfile(latestEvent.sender, latestEvent.profile)
                val (preview, _, _) = summarizeContentForReply(latestEvent.content)
                LatestSummary(
                    preview = preview,
                    senderName = senderName,
                    timestamp = latestEvent.timestamp.toLong(),
                    status = DeliveryStatus.DELIVERED,
                    isFromMe = latestEvent.isOwn || latestEvent.sender == ownUserId,
                )
            }

            is LatestEventValue.Local -> {
                val (senderName, _) = extractProfile(latestEvent.sender, latestEvent.profile)
                val (preview, _, _) = summarizeContentForReply(latestEvent.content)
                val status = when (latestEvent.state) {
                    LatestEventValueLocalState.IS_SENDING -> DeliveryStatus.SENDING
                    LatestEventValueLocalState.HAS_BEEN_SENT -> DeliveryStatus.SENT
                    LatestEventValueLocalState.CANNOT_BE_SENT -> DeliveryStatus.FAILED
                }
                LatestSummary(
                    preview = preview,
                    senderName = senderName,
                    timestamp = latestEvent.timestamp.toLong(),
                    status = status,
                    isFromMe = true,
                )
            }

            is LatestEventValue.RemoteInvite -> {
                LatestSummary(
                    preview = "Invited you to chat",
                    senderName = null,
                    timestamp = 0L,
                    status = DeliveryStatus.DELIVERED,
                    isFromMe = false,
                )
            }

            else -> LatestSummary(
                preview = "",
                senderName = null,
                timestamp = 0L,
                status = DeliveryStatus.SENT,
                isFromMe = false,
            )
        }
    }
}
