package app.clearsms.data.repository

import androidx.paging.PagingSource
import app.clearsms.data.db.CategoryUnreadCount
import app.clearsms.data.db.InboxThreadRow
import app.clearsms.data.db.MessageEntity
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.MessageSortOrder
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The Gmail-style undo window semantics, on virtual time: one pending
 * action at a time, timeout commits the deferred provider deletion, a new
 * destructive action commits the previous one, undo inside the window
 * reverts without any commit, and archives revert as pure flag flips.
 */
class UndoManagerTest {
    private val repository = RecordingRepository()
    private var binEnabled = false

    private fun kotlinx.coroutines.test.TestScope.manager(windowMs: Long = 5_000) =
        UndoManager(
            repository = repository,
            scope = backgroundScope,
            recycleBinEnabled = { binEnabled },
            undoWindowMs = windowMs,
            elapsedMs = { testScheduler.currentTime },
        )

    @Test
    fun `timeout commits the deferred provider deletion`() =
        runTest {
            val manager = manager()
            manager.stageDeleteMessages(listOf(1L, 2L))
            assertThat(repository.commits).isEmpty()

            advanceTimeBy(5_001)
            runCurrent()

            assertThat(repository.commits).containsExactly(listOf(1L, 2L) to false)
        }

    @Test
    fun `deleteNow commits immediately honoring the bin - the notification path`() =
        runTest {
            binEnabled = true
            val manager = manager()
            manager.deleteNow(listOf(7L))
            runCurrent()
            // No undo window: committed at once, to the bin.
            assertThat(repository.commits).containsExactly(listOf(7L) to true)
        }

    @Test
    fun `deleteNow with the bin off hard-deletes immediately`() =
        runTest {
            binEnabled = false
            val manager = manager()
            manager.deleteNow(listOf(7L))
            runCurrent()
            assertThat(repository.commits).containsExactly(listOf(7L) to false)
        }

    @Test
    fun `deleteNow first commits a pending UI undo`() =
        runTest {
            val manager = manager()
            manager.stageDeleteMessages(listOf(1L))
            manager.deleteNow(listOf(2L))
            runCurrent()
            // The pending UI delete commits before the immediate one.
            assertThat(repository.commits).containsExactly(listOf(1L) to false, listOf(2L) to false).inOrder()
        }

    @Test
    fun `commit honors the recycle-bin setting read at commit time`() =
        runTest {
            binEnabled = true
            val manager = manager()
            manager.stageDeleteMessages(listOf(1L))

            advanceTimeBy(5_001)
            runCurrent()

            assertThat(repository.commits).containsExactly(listOf(1L) to true)
        }

    @Test
    fun `undo inside the window reverts and nothing ever commits`() =
        runTest {
            val manager = manager()
            manager.stageDeleteMessages(listOf(1L))

            manager.undo()
            advanceTimeBy(60_000)
            runCurrent()

            assertThat(repository.undos).containsExactly(listOf(1L))
            assertThat(repository.commits).isEmpty()
        }

    @Test
    fun `a second destructive action commits the first - one undo at a time`() =
        runTest {
            val manager = manager()
            manager.stageDeleteMessages(listOf(1L))

            manager.stageDeleteMessages(listOf(2L))
            // The first delete committed immediately (superseded)…
            assertThat(repository.commits).containsExactly(listOf(1L) to false)

            // …and undo now only reverts the second.
            manager.undo()
            advanceTimeBy(60_000)
            runCurrent()
            assertThat(repository.undos).containsExactly(listOf(2L))
            assertThat(repository.commits).containsExactly(listOf(1L) to false)
        }

    @Test
    fun `a tracked thread delete undoes by its token, never a newer action`() =
        runTest {
            val manager = manager()
            val first = manager.stageDeleteThreadsTracked(listOf(7L))
            assertThat(first.count).isEqualTo(1)
            // A newer action replaces it (committing the first).
            manager.stageDeleteMessages(listOf(2L))

            assertThat(manager.undo(first.token)).isFalse()
            assertThat(repository.undos).isEmpty()

            val second = manager.stageDeleteThreadsTracked(listOf(8L))
            assertThat(second.token).isNotEqualTo(first.token)
            assertThat(manager.undo(second.token)).isTrue()
            assertThat(repository.undos).containsExactly(listOf(8L))
        }

    @Test
    fun `keepOpen keeps a tracked delete undoable past the standard window`() =
        runTest {
            val manager = manager()
            val staged = manager.stageDeleteThreadsTracked(listOf(7L))
            // The accessibility timeout asked for 15 s instead of 5 s.
            assertThat(manager.keepOpen(staged.token, 15_000)).isTrue()

            advanceTimeBy(10_000)
            runCurrent()
            assertThat(repository.commits).isEmpty()
            assertThat(manager.pendingUndo.value).isEqualTo(staged.token)
            assertThat(manager.undo(staged.token)).isTrue()
            assertThat(repository.undos).containsExactly(listOf(7L))
            assertThat(manager.pendingUndo.value).isNull()
        }

    @Test
    fun `a kept-open window still commits when it closes, and never shortens`() =
        runTest {
            val manager = manager()
            val staged = manager.stageDeleteThreadsTracked(listOf(7L))
            manager.keepOpen(staged.token, 15_000)
            manager.keepOpen(staged.token, 1_000)

            advanceTimeBy(14_000)
            runCurrent()
            assertThat(repository.commits).isEmpty()
            advanceTimeBy(1_001)
            runCurrent()
            assertThat(repository.commits).containsExactly(listOf(7L) to false)
            // Committed: the Undo is no longer live, and the token is refused.
            assertThat(manager.pendingUndo.value).isNull()
            assertThat(manager.keepOpen(staged.token, 5_000)).isFalse()
            assertThat(manager.undo(staged.token)).isFalse()
        }

    @Test
    fun `a newer action ends the tracked one's undo - live state, keepOpen and undo all say so`() =
        runTest {
            val manager = manager()
            val first = manager.stageDeleteThreadsTracked(listOf(7L))
            assertThat(manager.pendingUndo.value).isEqualTo(first.token)
            manager.stageDeleteMessages(listOf(2L))

            assertThat(manager.pendingUndo.value).isNotEqualTo(first.token)
            assertThat(manager.keepOpen(first.token, 60_000)).isFalse()
            advanceTimeBy(5_001)
            runCurrent()
            assertThat(repository.commits).containsExactly(listOf(7L) to false, listOf(2L) to false).inOrder()
            assertThat(manager.pendingUndo.value).isNull()
        }

    @Test
    fun `a tracked delete that staged nothing leaves the pending action and its undo alone`() =
        runTest {
            val manager = manager()
            val first = manager.stageDeleteThreadsTracked(listOf(7L))
            repository.stageNothing = true
            val empty = manager.stageDeleteThreadsTracked(listOf(9L))

            assertThat(empty.count).isEqualTo(0)
            assertThat(empty.token).isEqualTo(UndoManager.NO_TOKEN)
            assertThat(repository.commits).isEmpty()
            assertThat(manager.pendingUndo.value).isEqualTo(first.token)
            assertThat(manager.undo(first.token)).isTrue()
        }

    @Test
    fun `a second tracked delete commits the first and takes over the undo`() =
        runTest {
            val manager = manager()
            manager.stageDeleteThreadsTracked(listOf(7L))
            val second = manager.stageDeleteThreadsTracked(listOf(8L))

            assertThat(repository.commits).containsExactly(listOf(7L) to false)
            assertThat(manager.pendingUndo.value).isEqualTo(second.token)
        }

    @Test
    fun `a failing commit of the previous action never orphans the new tracked delete`() =
        runTest {
            val manager = manager()
            manager.stageDeleteThreadsTracked(listOf(7L))
            repository.failNextCommit = true

            val second = manager.stageDeleteThreadsTracked(listOf(8L))

            // The new action is installed with its Undo and its timer.
            assertThat(manager.pendingUndo.value).isEqualTo(second.token)
            assertThat(manager.undo(second.token)).isTrue()
            assertThat(repository.undos).containsExactly(listOf(8L))
        }

    @Test
    fun `archive undo restores the archived threads`() =
        runTest {
            val manager = manager()
            manager.stageArchiveThreads(listOf(7L, 8L))
            assertThat(repository.archives).containsExactly(listOf(7L, 8L) to true)

            manager.undo()

            assertThat(repository.archives)
                .containsExactly(listOf(7L, 8L) to true, listOf(7L, 8L) to false)
                .inOrder()
        }

    @Test
    fun `single-message archive undo reverts the message flag`() =
        runTest {
            val manager = manager()
            manager.stageArchiveMessage(42L)
            assertThat(repository.messageArchives).containsExactly(42L to true)

            manager.undo()

            assertThat(repository.messageArchives).containsExactly(42L to true, 42L to false).inOrder()
        }

    @Test
    fun `archive commit after the window is a no-op - nothing deferred`() =
        runTest {
            val manager = manager()
            manager.stageArchiveThreads(listOf(7L))

            advanceTimeBy(60_000)
            runCurrent()

            assertThat(repository.commits).isEmpty()
            assertThat(repository.archives).containsExactly(listOf(7L) to true)
        }

    @Test
    fun `a delete staged over a pending archive keeps the archive applied`() =
        runTest {
            val manager = manager()
            manager.stageArchiveThreads(listOf(7L))
            manager.stageDeleteMessages(listOf(1L))

            manager.undo()

            // Undo reverts only the delete; the superseded archive stands.
            assertThat(repository.undos).containsExactly(listOf(1L))
            assertThat(repository.archives).containsExactly(listOf(7L) to true)
        }

    @Test
    fun `onAppStart commits leftovers and purges the expired bin`() =
        runTest {
            binEnabled = true
            manager().onAppStart()
            runCurrent()

            assertThat(repository.commitAllCalls).containsExactly(true)
            assertThat(repository.purgeCutoffs).hasSize(1)
        }

    /** Records the calls the manager routes; everything else is unused. */
    private class RecordingRepository : MessageRepository {
        val commits = mutableListOf<Pair<List<Long>, Boolean>>()
        val undos = mutableListOf<List<Long>>()
        val archives = mutableListOf<Pair<List<Long>, Boolean>>()
        val messageArchives = mutableListOf<Pair<Long, Boolean>>()
        val commitAllCalls = mutableListOf<Boolean>()
        val purgeCutoffs = mutableListOf<Long>()

        override suspend fun stageDeleteMessages(ids: List<Long>) = ids

        var stageNothing = false
        var failNextCommit = false

        override suspend fun stageDeleteThreads(threadIds: List<Long>) = if (stageNothing) emptyList() else threadIds

        override suspend fun undoStagedDelete(ids: List<Long>) {
            undos += ids
        }

        override suspend fun commitStagedDelete(
            ids: List<Long>,
            toBin: Boolean,
        ) {
            if (failNextCommit) {
                failNextCommit = false
                error("synthetic provider failure")
            }
            commits += ids to toBin
        }

        override suspend fun commitAllPendingDeletes(toBin: Boolean) {
            commitAllCalls += toBin
        }

        override suspend fun archiveThreads(
            threadIds: List<Long>,
            archived: Boolean,
        ) {
            archives += threadIds to archived
        }

        override suspend fun archive(
            messageId: Long,
            archived: Boolean,
        ) {
            messageArchives += messageId to archived
        }

        override suspend fun unarchiveAll(): Int = 0

        override suspend fun anyArchivedFlag(): Boolean = false

        override suspend fun purgeExpiredBin(cutoffMs: Long): Int {
            purgeCutoffs += cutoffMs
            return 0
        }

        // region unused

        override fun observeInbox(
            category: Category?,
            unreadOnly: Boolean,
        ): Flow<List<MessageEntity>> = emptyFlow()

        override fun observeThread(threadId: Long): Flow<List<MessageEntity>> = emptyFlow()

        override fun pagedInbox(
            category: Category?,
            unreadOnly: Boolean,
            sortOrder: MessageSortOrder,
        ): PagingSource<Int, InboxThreadRow> = error("unused")

        override suspend fun draftFor(threadId: Long): String? = null

        override suspend fun setPinned(
            threadIds: List<Long>,
            pinned: Boolean,
        ) = Unit

        override suspend fun pinnedCountInThreads(threadIds: List<Long>): Int = 0

        override suspend fun saveDraft(
            threadId: Long,
            text: String,
        ) = Unit

        override fun pagedThread(
            threadId: Long,
            sortOrder: MessageSortOrder,
        ): PagingSource<Int, MessageEntity> = error("unused")

        override suspend fun firstInThread(threadId: Long): MessageEntity? = null

        override suspend fun inboxThreadIds(
            category: Category?,
            unreadOnly: Boolean,
        ): List<Long> = emptyList()

        override suspend fun messageIdsInThread(threadId: Long): List<Long> = emptyList()

        override suspend fun positionInThread(
            threadId: Long,
            messageId: Long,
            sortOrder: MessageSortOrder,
        ): Int = 0

        override suspend fun bodiesInOrder(ids: List<Long>): List<String> = emptyList()

        override fun observeUnreadCounts(): Flow<List<CategoryUnreadCount>> = emptyFlow()

        override fun search(query: String): Flow<List<MessageEntity>> = emptyFlow()

        override fun pagedSearch(
            query: String,
            category: Category?,
            cutoffMs: Long?,
        ): PagingSource<Int, MessageEntity> = error("unused")

        override fun observeArchived(): Flow<List<MessageEntity>> = emptyFlow()

        override fun observeArchivedSenders(limit: Int): Flow<List<String>> = emptyFlow()

        override fun observeArchivedCount(): Flow<Int> = emptyFlow()

        override suspend fun archivedThreadIds(): List<Long> = emptyList()

        override suspend fun markRead(
            messageId: Long,
            read: Boolean,
        ) = Unit

        override suspend fun delete(messageId: Long) = Unit

        override suspend fun deleteMessages(ids: List<Long>) = Unit

        override suspend fun deleteThreads(threadIds: List<Long>) = Unit

        override fun observeBin(): Flow<List<MessageEntity>> = emptyFlow()

        override suspend fun binMessageIds(): List<Long> = emptyList()

        override suspend fun restoreFromBin(ids: List<Long>): BinRestoreResult = BinRestoreResult(0, 0)

        override suspend fun deleteForever(ids: List<Long>) = Unit

        override suspend fun countOtpOlderThan(cutoffMs: Long): Int = 0

        override suspend fun deleteOtpOlderThan(cutoffMs: Long): Int = 0

        override suspend fun setReadForMessages(
            ids: List<Long>,
            read: Boolean,
        ) = Unit

        override suspend fun setReadForThreads(
            threadIds: List<Long>,
            read: Boolean,
        ) = Unit

        override suspend fun unreadCountInThreads(threadIds: List<Long>): Int = 0

        override suspend fun insertIncoming(
            sender: String,
            body: String,
            timestampMs: Long,
            systemSmsId: Long?,
        ): MessageEntity = error("unused")

        override suspend fun recategorizeAll(
            checkpoints: RecategorizeCheckpointStore?,
            onProgress: suspend (Int, Int) -> Unit,
        ): Int = 0

        /** Sender-scoped re-sort: records the request, does no work. */
        var recategorizedSenderCores = mutableListOf<String>()

        override suspend fun recategorizeSenderCore(senderCore: String): Int {
            recategorizedSenderCores += senderCore
            return 0
        }

        override suspend fun setBlocked(
            sender: String,
            blocked: Boolean,
        ) = Unit

        // endregion
    }
}
