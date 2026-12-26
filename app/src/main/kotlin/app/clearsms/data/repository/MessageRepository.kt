package app.clearsms.data.repository

import androidx.paging.PagingSource
import app.clearsms.data.db.CategoryUnreadCount
import app.clearsms.data.db.InboxThreadRow
import app.clearsms.data.db.MessageEntity
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.MessageSortOrder
import kotlinx.coroutines.flow.Flow

/** Metadata of one stored MMS attachment file, pending its Room row. */
data class MmsAttachmentDraft(
    val mimeType: String,
    val fileName: String,
    val sizeBytes: Long,
)

/** Outcome of a recycle-bin restore. */
data class BinRestoreResult(
    /** Rows made live again in the app database. */
    val restored: Int,
    /** Of [restored], how many were re-inserted into the system provider. */
    val reinserted: Int,
) {
    /** True when every restored row is back in the system provider too. */
    val fullyReinserted: Boolean get() = restored == reinserted
}

/** Access to messages: inbox observation, search, mutations and ingestion. */
interface MessageRepository {
    /** Latest message per thread, optionally filtered by category / unread state. */
    fun observeInbox(
        category: Category?,
        unreadOnly: Boolean,
    ): Flow<List<MessageEntity>>

    fun observeThread(threadId: Long): Flow<List<MessageEntity>>

    /** Paged variant of [observeInbox] for incremental list loading. */
    fun pagedInbox(
        category: Category?,
        unreadOnly: Boolean,
        /** Received (default) or sender's sent time - see [MessageSortOrder]. */
        sortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    ): PagingSource<Int, InboxThreadRow>

    // region drafts

    /** The thread's saved draft text, or null when it has none. */
    suspend fun draftFor(threadId: Long): String?

    /**
     * Saves [text] as the thread's draft; blank text deletes the draft
     * (sending, scheduling or clearing the compose field all clear it).
     */
    suspend fun saveDraft(
        threadId: Long,
        text: String,
    )

    // endregion

    // region pinned conversations

    /**
     * Pins or unpins the given threads. Pins are stored per normalized
     * sender (threads are derived, sender identity is stable), so a pin
     * survives message backup/restore and thread-id reassignment.
     */
    suspend fun setPinned(
        threadIds: List<Long>,
        pinned: Boolean,
    )

    /** How many of the given threads are currently pinned. */
    suspend fun pinnedCountInThreads(threadIds: List<Long>): Int

    // endregion

    /**
     * Paged thread messages, newest first (rendered reversed) under
     * [sortOrder]; [positionInThread] must be asked with the SAME order.
     */
    fun pagedThread(
        threadId: Long,
        sortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    ): PagingSource<Int, MessageEntity>

    /** Oldest message of the thread (stable carrier of the sender address). */
    suspend fun firstInThread(threadId: Long): MessageEntity?

    /** Thread ids matching the current inbox view, for select-all. */
    suspend fun inboxThreadIds(
        category: Category?,
        unreadOnly: Boolean,
    ): List<Long>

    suspend fun messageIdsInThread(threadId: Long): List<Long>

    /**
     * Index of [messageId] in the newest-first thread ordering under
     * [sortOrder] (0 when unknown) - the pager's initial key for a jump.
     */
    suspend fun positionInThread(
        threadId: Long,
        messageId: Long,
        sortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    ): Int

    /** Bodies of the given messages in chronological order (bulk copy). */
    suspend fun bodiesInOrder(ids: List<Long>): List<String>

    /**
     * The SIM of the newest message in the thread that recorded one (the
     * thread's natural sending SIM when the user never chose one). Default
     * null: implementations without SIM bookkeeping simply have no history.
     */
    suspend fun lastSubscriptionIdInThread(threadId: Long): Int? = null

    /** Every distinct SIM the stored corpus spans (drives bubble SIM tags). */
    suspend fun distinctSubscriptionIds(): List<Int> = emptyList()

    fun observeUnreadCounts(): Flow<List<CategoryUnreadCount>>

    /** Full-text search (token-prefix match); empty flow for unsearchable input. */
    fun search(query: String): Flow<List<MessageEntity>>

    /**
     * Paged full-text search with the category / date filters composed into
     * the SQL. [query] is raw user input - sanitized here; an unsearchable
     * query yields an empty page source.
     */
    fun pagedSearch(
        query: String,
        category: Category?,
        cutoffMs: Long?,
    ): PagingSource<Int, MessageEntity>

    /**
     * [pagedSearch] that additionally returns messages whose sender address
     * is in [senderAddresses] (resolved from contact / sender names before
     * the query). Merged in SQL: each message appears once even when both
     * its body and sender match. Default ignores the addresses.
     */
    fun pagedSearch(
        query: String,
        category: Category?,
        cutoffMs: Long?,
        senderAddresses: List<String>,
    ): PagingSource<Int, MessageEntity> = pagedSearch(query, category, cutoffMs)

    /** Every distinct sender address in the live corpus (search-by-name join). */
    suspend fun distinctSenders(): List<String> = emptyList()

    /** Latest message per archived thread, newest first. */
    fun observeArchived(): Flow<List<MessageEntity>>

    /** Thread ids of the archived view, for select-all. */
    suspend fun archivedThreadIds(): List<Long>

    /** Sender of the newest [limit] archived conversations, newest first. */
    fun observeArchivedSenders(limit: Int): Flow<List<String>>

    /** How many conversations are archived. */
    fun observeArchivedCount(): Flow<Int>

    suspend fun markRead(
        messageId: Long,
        read: Boolean = true,
    )

    suspend fun delete(messageId: Long)

    /** Batched delete; also removes the rows from the system SMS provider. */
    suspend fun deleteMessages(ids: List<Long>)

    /** Batched whole-thread delete; also removes rows from the system provider. */
    suspend fun deleteThreads(threadIds: List<Long>)

    // region undoable delete / recycle bin

    /**
     * Soft-deletes [ids]: the rows disappear from every read path
     * immediately and their notifications are cancelled, but the system-
     * provider deletion is DEFERRED until [commitStagedDelete] - so
     * [undoStagedDelete] can restore them without re-inserting provider
     * rows.
     *
     * @return the ids actually staged (already-deleted rows are skipped).
     */
    suspend fun stageDeleteMessages(ids: List<Long>): List<Long>

    /** Whole-thread variant of [stageDeleteMessages]; returns staged message ids. */
    suspend fun stageDeleteThreads(threadIds: List<Long>): List<Long>

    /** Reverts a staged deletion: rows are live again, provider untouched. */
    suspend fun undoStagedDelete(ids: List<Long>)

    /**
     * Commits a staged deletion: the deferred provider rows are deleted,
     * then the app rows are hard-deleted ([toBin] false) or left resting in
     * the recycle bin ([toBin] true).
     */
    suspend fun commitStagedDelete(
        ids: List<Long>,
        toBin: Boolean,
    )

    /** Commits every staged deletion that never committed (startup recovery). */
    suspend fun commitAllPendingDeletes(toBin: Boolean)

    /** Recycle-bin contents, most recently deleted first. */
    fun observeBin(): Flow<List<MessageEntity>>

    suspend fun binMessageIds(): List<Long>

    /**
     * Restores bin rows to the inbox and re-inserts them into the system
     * provider when possible (default SMS app only).
     */
    suspend fun restoreFromBin(ids: List<Long>): BinRestoreResult

    /** Hard-deletes bin rows - exactly what [deleteMessages] does today. */
    suspend fun deleteForever(ids: List<Long>)

    /**
     * Hard-deletes bin rows older than [cutoffMs] (the 30-day retention
     * sweep). @return the number of purged messages.
     */
    suspend fun purgeExpiredBin(cutoffMs: Long): Int

    // endregion

    /**
     * Number of messages categorized [Category.OTP] older than [cutoffMs]
     * (strict `<`). Counted first so the manual "Clear older OTPs" action can
     * confirm before deleting. Only the OTP category is eligible: a message
     * that merely contains an OTP code but was categorized elsewhere is not
     * counted.
     */
    suspend fun countOtpOlderThan(cutoffMs: Long): Int

    /**
     * Deletes messages categorized [Category.OTP] older than [cutoffMs]
     * through the same batched path as [deleteMessages] (chunked single
     * transaction + system-provider sync).
     *
     * @return the number of messages deleted.
     */
    suspend fun deleteOtpOlderThan(cutoffMs: Long): Int

    suspend fun setReadForMessages(
        ids: List<Long>,
        read: Boolean,
    )

    suspend fun setReadForThreads(
        threadIds: List<Long>,
        read: Boolean,
    )

    suspend fun archiveThreads(
        threadIds: List<Long>,
        archived: Boolean = true,
    )

    suspend fun unreadCountInThreads(threadIds: List<Long>): Int

    suspend fun archive(
        messageId: Long,
        archived: Boolean = true,
    )

    /**
     * Unarchives everything (Settings -> Messages -> Archived messages
     * turned off): every archived conversation goes back to the inbox.
     * Clears a flag only; deletes nothing. Returns the messages changed.
     */
    suspend fun unarchiveAll(): Int

    /** Whether any message carries the archived flag, binned and older ones included. */
    suspend fun anyArchivedFlag(): Boolean

    /**
     * Ingests an incoming SMS: runs the categorizer and parsers, persists the
     * message plus any derived account / transaction / reminder rows, and
     * returns the enriched entity.
     */
    suspend fun insertIncoming(
        sender: String,
        body: String,
        timestampMs: Long,
        /**
         * The system-provider row id (`content://sms/<id>`) the default-app
         * write produced, when known. Linking it lets delete commits remove
         * the provider row too, instead of silently no-oping.
         */
        systemSmsId: Long? = null,
    ): MessageEntity

    /**
     * Outcome of [ingestIncoming]: the stored entity plus whether the row
     * already existed (a concurrent catch-up import won the `systemSmsId`
     * race). Exactly one of the two paths may notify; [duplicate] is the
     * receiver's cue that the import path owns this message's notification.
     */
    data class IncomingIngest(
        val entity: MessageEntity,
        val duplicate: Boolean,
    )

    /**
     * Like [insertIncoming], but reports whether the message row already
     * existed under the same `systemSmsId` (inserted first by a racing
     * catch-up import). Implementations that cannot race default to
     * `duplicate = false`.
     */
    suspend fun ingestIncoming(
        sender: String,
        body: String,
        timestampMs: Long,
        systemSmsId: Long? = null,
        /**
         * The sender's network (SMSC) timestamp from the PDU, when the
         * network reported one - stored as [MessageEntity.dateSent] beside
         * the received [timestampMs]. Null = unknown; never invented.
         */
        dateSentMs: Long? = null,
        /**
         * The provider's `thread_id` for the row the default-app write
         * produced - the platform's own conversation identity, THE primary
         * thread anchor (see [app.clearsms.data.repository.ThreadIdentity]).
         * Null when the provider write failed or the id could not be read
         * back; the sender key then decides the thread.
         */
        providerThreadId: Long? = null,
    ): IncomingIngest = IncomingIngest(insertIncoming(sender, body, timestampMs, systemSmsId), duplicate = false)

    // region MMS

    /**
     * Stores the pending row for a just-announced MMS (m-notification-ind):
     * an empty-bodied message in [app.clearsms.data.db.MmsStatus.PENDING]
     * that the conversation renders as "downloading" until
     * [completeMmsDownload] or [markMmsFailed] resolves it.
     */
    suspend fun insertMmsNotification(
        sender: String,
        timestampMs: Long,
        transactionId: String,
        contentLocation: String,
        subscriptionId: Int? = null,
    ): MessageEntity = insertIncoming(sender, "", timestampMs)

    /**
     * Finalizes a downloaded MMS: the text part becomes the body (run
     * through the normal categorization/extraction pipeline), attachment
     * metadata rows are written, the row is re-attributed to [sender] when
     * the notification lacked one, and group recipients are recorded on the
     * row. Returns the updated entity for notification routing, or null
     * when the row no longer exists.
     */
    suspend fun completeMmsDownload(
        messageId: Long,
        sender: String?,
        body: String,
        recipients: List<String>,
        attachments: List<MmsAttachmentDraft>,
    ): MessageEntity? = null

    /** Marks a pending MMS row [app.clearsms.data.db.MmsStatus.FAILED] (retry exhausted). */
    suspend fun markMmsFailed(messageId: Long) {}

    /**
     * Stores one MMS read out of the system MMS provider by the history
     * import (issues #94, #112), already DOWNLOADED - its content came from
     * the provider, so there is nothing to fetch.
     *
     * [address] is the other party and names the thread: the sender of a
     * received row, the recipient of a sent one. [isOutgoing] is true for a
     * row from the provider's SENT box; it is stored as the user's own
     * message at [app.clearsms.data.db.DeliveryStatus.SENT] - another app
     * sent it and no delivery report exists, so DELIVERED is never claimed.
     *
     * Idempotent: [systemMmsId] is unique, so re-importing a page can never
     * duplicate a message. Returns the stored row, or null when the id was
     * already present (nothing written) - which also tells the caller not
     * to write attachment files for it.
     */
    suspend fun insertImportedMms(
        systemMmsId: Long,
        address: String,
        isOutgoing: Boolean,
        body: String,
        timestampMs: Long,
        dateSentMs: Long?,
        isRead: Boolean,
        providerThreadId: Long?,
        subscriptionId: Int?,
        recipients: List<String>,
        attachments: List<MmsAttachmentDraft>,
    ): MessageEntity? = null

    /**
     * Flips a FAILED MMS row back to PENDING for a user-initiated retry;
     * returns the row (carrying its stored content location) or null when
     * it is gone or has no location to retry.
     */
    suspend fun markMmsPendingForRetry(messageId: Long): MessageEntity? = null

    // endregion

    /**
     * Re-runs categorization and extraction over every stored message in
     * paged batches (one transaction per page, so cancellation between pages
     * leaves the database consistent).
     *
     * @param checkpoints where to record progress after each committed page
     *   and where to resume from: a stored checkpoint makes the run continue
     *   after the last committed page instead of starting over (see
     *   [RecategorizeCheckpointStore]). Null = no checkpointing, always a
     *   full pass from the first row.
     * @param onProgress called after each committed page with
     *   (processed, total); also called once up front with (processed so
     *   far, total) - (0, total) for a run from the first row.
     * @return the number of messages re-categorized, including the pages a
     *   resumed run did not have to repeat.
     */
    suspend fun recategorizeAll(
        checkpoints: RecategorizeCheckpointStore? = null,
        onProgress: suspend (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): Int

    /**
     * Re-sorts only the messages whose sender contains [senderCore], returning
     * how many were processed.
     *
     * This is what makes a rule added from a message take effect at once: a
     * sender-bound rule can only affect that sender's messages, so re-sorting
     * the whole inbox for it would be minutes of work for a handful of rows.
     * Rules NOT bound to a sender still need the full re-sort - the caller is
     * expected to tell the user so rather than silently doing nothing.
     */
    suspend fun recategorizeSenderCore(senderCore: String): Int

    /**
     * Updates the derived per-row `isBlockedSender` cache for [sender]'s
     * existing rows. NOT the blocking authority - that is the settings
     * blocklist set, written via [app.clearsms.data.repository.SenderBlocker]
     * (which calls this to keep the cache honest).
     */
    suspend fun setBlocked(
        sender: String,
        blocked: Boolean,
    )

    /**
     * Moves [sender]'s live thread messages to the recycle bin (or deletes
     * them outright when the bin is off) - the "blocking hides the existing
     * conversation" effect. Provider copies are removed like a committed
     * delete. No-op when the sender has no thread.
     */
    suspend fun binThreadForSender(sender: String) {}

    /** Distinct senders flagged blocked at the row level (legacy reconcile input). */
    suspend fun legacyBlockedSenderFlags(): List<String> = emptyList()
}
