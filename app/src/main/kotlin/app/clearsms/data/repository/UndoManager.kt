package app.clearsms.data.repository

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

    /** When the pending action's window closes, on [elapsedMs] (its timer commits it then). */
    private var deadlineMs = 0L

    /** Counts staged actions; identifies [pending] for the token-checked calls. */
    private var generation = 0L

    /** A staged action as a cross-screen Undo knows it: its size and its identity. */
    data class Staged(
        val count: Int,
        val token: Long,
    )

    /** The action that can still be undone, if any, and when its window closes. */
    data class Live(
        val token: Long,
        /** On the manager's monotonic clock; compare with [remainingMs]. */
        val deadlineMs: Long,
    )

    private val live = MutableStateFlow<Live?>(null)

    /**
     * The ONE answer to "can this Undo still work?": the pending action's
     * token while its window is open, null once it is undone or committed
     * (a timeout, a newer action, a dismissed snackbar). A snackbar offering
     * UNDO for a token that is no longer here must close.
     */
    val pendingUndo: StateFlow<Live?> = live.asStateFlow()

    /** Milliseconds left before [action] commits (zero or less once it has). */
    fun remainingMs(action: Live): Long = action.deadlineMs - elapsedMs()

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
    suspend fun stageDeleteThreadsTracked(threadIds: List<Long>): Staged {
        var stagedIds: List<Long> = emptyList()
        val token = stageTracked { Pending.Delete(repository.stageDeleteThreads(threadIds).also { stagedIds = it }) }
        return Staged(if (stagedIds.isEmpty()) 0 else threadIds.size, token)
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
            if (until > deadlineMs) {
                timer?.cancel()
                deadlineMs = until
                timer = armTimer(staged, forMs)
                live.value = Live(token, until)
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
    private suspend fun stage(action: suspend () -> Pending): Pending {
        var staged: Pending? = null
        stageTracked { action().also { staged = it } }
        return checkNotNull(staged)
    }

    /** [stage], returning the token it gave the new action. */
    private suspend fun stageTracked(action: suspend () -> Pending): Long =
        mutex.withLock {
            commitLocked()
            val staged = action()
            pending = staged
            val token = ++generation
            deadlineMs = elapsedMs() + undoWindowMs
            timer = armTimer(staged, undoWindowMs)
            live.value = Live(token, deadlineMs)
            token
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
        // Never self-cancel: when the expiring timer itself commits, its own
        // job must stay live through the suspend calls below.
        val armed = timer
        timer = null
        if (armed != null && armed !== currentCoroutineContext()[Job]) armed.cancel()
        clearLive()
        when (val action = pending.also { pending = null }) {
            is Pending.Delete -> repository.commitStagedDelete(action.messageIds, toBin = recycleBinEnabled())

            // An archive is already fully applied; nothing is deferred.
            is Pending.Archive, null -> Unit
        }
    }

    private fun clearLive() {
        live.value = null
        deadlineMs = 0L
    }

    companion object {
        /** Snackbar-length window, matching Gmail's transient undo. */
        const val UNDO_WINDOW_MS = 5_000L

        /** Fixed recycle-bin retention: 30 days, stated in the settings row. */
        const val BIN_RETENTION_MS = 30L * 24 * 60 * 60 * 1_000
    }
}
