package app.clearsms.data.repository

import app.clearsms.diagnostics.Diag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates the Gmail-style transient undo for destructive message
 * actions (delete and archive), one pending action at a time.
 *
 * Delete uses the repository's deferred-commit design: the app database is
 * soft-deleted immediately (UI updates at once), while the system-provider
 * deletion is deferred until the undo window closes - undo then only flips
 * flags and never has to re-insert provider rows. A new destructive action
 * commits the previous pending one first, and any staged deletion that
 * outlives the process is committed by [onAppStart] on the next launch, so
 * deleted messages can never resurrect in other SMS apps.
 *
 * Archive undo is a trivial flag revert; committing an archive is a no-op.
 *
 * Bulk/background deletions (OTP auto-delete, "Clear older OTPs") do NOT go
 * through this manager - they keep committing immediately.
 */
class UndoManager(
    private val repository: MessageRepository,
    private val scope: CoroutineScope,
    /** Reads Settings → Messages → Recycle bin at commit time. */
    private val recycleBinEnabled: suspend () -> Boolean,
    private val undoWindowMs: Long = UNDO_WINDOW_MS,
    /** Wall clock, for the bin's 30-day retention only. */
    private val clock: () -> Long = System::currentTimeMillis,
    /** Monotonic clock for undo windows: a wall-clock change never moves one. */
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private sealed interface Pending {
        /** Staged (soft-deleted) message ids awaiting the provider commit. */
        data class Delete(
            val messageIds: List<Long>,
        ) : Pending

        /** Archived units to revert: whole threads and/or single messages. */
        data class Archive(
            val threadIds: List<Long> = emptyList(),
            val messageIds: List<Long> = emptyList(),
        ) : Pending
    }

    private val mutex = Mutex()
    private var pending: Pending? = null
    private var timer: Job? = null

    /** When the pending action's window closes, on [elapsedMs]; null when nothing is pending. */
    private var deadlineMs: Long? = null

    /** Counts staged actions; identifies [pending] for the token-checked calls. */
    private var generation = 0L

    /** A staged action as a cross-screen Undo knows it: its size and its identity. */
    data class Staged(
        val count: Int,
        val token: Long,
    )

    private val live = MutableStateFlow<Long?>(null)

    /**
     * The ONE answer to "can this Undo still work?": the token of the
     * pending action while its window is open, null once it is undone or
     * committed (a timeout, a newer action). A snackbar offering UNDO for a
     * token that is no longer here must close.
     */
    val pendingUndo: StateFlow<Long?> = live.asStateFlow()

    /**
     * Immediate bin-aware delete for callers with no undo surface
     * (notification action buttons): stages and commits in one step, so the
     * recycle-bin setting is honored exactly like a timed-out UI delete.
     * Any pending UI undo is committed first (one pending action at a time).
     */
    suspend fun deleteNow(ids: List<Long>) {
        if (ids.isEmpty()) return
        commitPending()
        val staged = repository.stageDeleteMessages(ids)
        repository.commitStagedDelete(staged, toBin = recycleBinEnabled())
    }

    /** Stages [ids] for deletion; returns the number of messages staged. */
    suspend fun stageDeleteMessages(ids: List<Long>): Int =
        stage { Pending.Delete(repository.stageDeleteMessages(ids)) }
            .let { (it as Pending.Delete).messageIds.size }

    /** Stages whole threads for deletion; returns the number of threads. */
    suspend fun stageDeleteThreads(threadIds: List<Long>): Int {
        stage { Pending.Delete(repository.stageDeleteThreads(threadIds)) }
        return threadIds.size
    }

    /**
     * Stages whole threads for deletion like [stageDeleteThreads], and also
     * returns the action's token, so an Undo shown on another screen can
     * act on exactly this action ([undo] and [keepOpen] with the token)
     * and never on a newer one staged in the meantime. A count of 0 means
     * the threads held nothing left to delete, so no Undo should be offered.
     */
    suspend fun stageDeleteThreadsTracked(threadIds: List<Long>): Staged =
        mutex.withLock {
            // Staged BEFORE the previous action commits, so a delete with
            // nothing left to stage leaves that action (and its Undo) alone.
            // Safe: both are flag flips on disjoint rows - rows already
            // staged are no longer live, so this stage never selects them.
            val ids = repository.stageDeleteThreads(threadIds)
            if (ids.isEmpty()) return@withLock Staged(0, NO_TOKEN)
            // The new action is installed before the previous one commits,
            // so a failing commit (a provider error) never orphans the rows
            // just staged: they keep their Undo and their timer. The failed
            // commit's rows keep providerDeletePending, which onAppStart
            // finishes on the next launch.
            val previous = takePendingLocked()
            val token = installLocked(Pending.Delete(ids))
            try {
                commitActionLocked(previous)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.e(TAG, "commit of the previous undoable action failed", e)
            }
            Staged(threadIds.size, token)
        }

    /** Archives [threadIds] undoably; returns the number of threads. */
    suspend fun stageArchiveThreads(threadIds: List<Long>): Int {
        stage {
            repository.archiveThreads(threadIds, archived = true)
            Pending.Archive(threadIds = threadIds)
        }
        return threadIds.size
    }

    /** Archives a single message undoably (the inbox swipe action). */
    suspend fun stageArchiveMessage(messageId: Long) {
        stage {
            repository.archive(messageId, archived = true)
            Pending.Archive(messageIds = listOf(messageId))
        }
    }

    /** Reverts the pending action, if its window is still open. */
    suspend fun undo() {
        mutex.withLock { undoLocked() }
    }

    /**
     * Reverts the action [token] names, only if it is still the pending one.
     * Returns whether it did.
     */
    suspend fun undo(token: Long): Boolean =
        mutex.withLock {
            if (pending == null || generation != token) return@withLock false
            undoLocked()
            true
        }

    private suspend fun undoLocked() {
        timer?.cancel()
        timer = null
        clearLive()
        when (val action = pending.also { pending = null }) {
            is Pending.Delete -> {
                repository.undoStagedDelete(action.messageIds)
            }

            is Pending.Archive -> {
                if (action.threadIds.isNotEmpty()) repository.archiveThreads(action.threadIds, archived = false)
                action.messageIds.forEach { repository.archive(it, archived = false) }
            }

            null -> {
                Unit
            }
        }
    }

    /**
     * Keeps the pending action undoable for at least [forMs] from now;
     * never shortens its window. For an Undo snackbar shown after (or for
     * longer than) the standard window: Android's accessibility "time to
     * take action" lengthens the snackbar, and its UNDO must keep working
     * for as long as it is on screen. Returns whether [token] still names
     * the pending action - false means the Undo must not be shown.
     */
    suspend fun keepOpen(
        token: Long,
        forMs: Long,
    ): Boolean =
        mutex.withLock {
            val staged = pending ?: return@withLock false
            if (generation != token) return@withLock false
            val until = elapsedMs() + forMs
            // Non-null while an action is pending: only clearLive() nulls it,
            // and every caller of clearLive() also clears pending.
            if (until > requireNotNull(deadlineMs)) {
                timer?.cancel()
                deadlineMs = until
                timer = armTimer(staged, forMs)
            }
            true
        }

    /** Closes the undo window now (snackbar dismissed, app backgrounded…). */
    suspend fun commitPending() {
        mutex.withLock { commitLocked() }
    }

    /**
     * Startup recovery + bin maintenance: commits any staged deletion that
     * survived process death, then purges bin rows past the 30-day
     * retention.
     */
    fun onAppStart() {
        scope.launch {
            repository.commitAllPendingDeletes(toBin = recycleBinEnabled())
            repository.purgeExpiredBin(clock() - BIN_RETENTION_MS)
        }
    }

    /** Commits the previous action, installs the new one, arms the timer. */
    private suspend fun stage(action: suspend () -> Pending): Pending =
        mutex.withLock {
            commitLocked()
            val staged = action()
            installLocked(staged)
            staged
        }

    /** Makes [staged] the pending action with a fresh window; returns its token. */
    private fun installLocked(staged: Pending): Long {
        pending = staged
        val token = ++generation
        deadlineMs = elapsedMs() + undoWindowMs
        timer = armTimer(staged, undoWindowMs)
        live.value = token
        return token
    }

    private fun armTimer(
        staged: Pending,
        delayMs: Long,
    ): Job =
        scope.launch {
            delay(delayMs)
            // Identity-checked: a timer that lost the race against a
            // newer stage/undo must never commit the newer action.
            mutex.withLock { if (pending === staged) commitLocked() }
        }

    private suspend fun commitLocked() {
        commitActionLocked(takePendingLocked())
    }

    /** Ends the pending action's window (timer, live state) and hands it over, uncommitted. */
    private suspend fun takePendingLocked(): Pending? {
        // Never self-cancel: when the expiring timer itself commits, its own
        // job must stay live through the suspend calls that follow.
        val armed = timer
        timer = null
        if (armed != null && armed !== currentCoroutineContext()[Job]) armed.cancel()
        clearLive()
        return pending.also { pending = null }
    }

    private suspend fun commitActionLocked(action: Pending?) {
        when (action) {
            is Pending.Delete -> repository.commitStagedDelete(action.messageIds, toBin = recycleBinEnabled())

            // An archive is already fully applied; nothing is deferred.
            is Pending.Archive, null -> Unit
        }
    }

    private fun clearLive() {
        live.value = null
        deadlineMs = null
    }

    companion object {
        private const val TAG = "UndoManager"

        /** The token of a [Staged] that staged nothing; never names a pending action. */
        const val NO_TOKEN = 0L

        /** Snackbar-length window, matching Gmail's transient undo. */
        const val UNDO_WINDOW_MS = 5_000L

        /** Fixed recycle-bin retention: 30 days, stated in the settings row. */
        const val BIN_RETENTION_MS = 30L * 24 * 60 * 60 * 1_000
    }
}
