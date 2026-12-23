package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An [UndoUiEvent] whose snackbar belongs to a different screen than the
 * one that staged the action, with the moment its undo window closes.
 */
data class UndoNotice(
    val event: UndoUiEvent,
    /** Wall-clock time after which [UndoManager] has committed the action. */
    val deadlineMs: Long,
)

/**
 * In-process mailbox for an [UndoNotice] (issue #184): a conversation
 * deleted from its own overflow menu closes, and the tab it returns to
 * (the inbox, or the start tab when the inbox is hidden) offers the Undo
 * through [CrossScreenUndoEffect].
 *
 * The staged action itself lives in the shared [UndoManager]; this only
 * carries the "show the snackbar" request across the navigation. It is
 * single-consumer (the first collector takes it), and a notice whose
 * window has already closed is dropped on delivery, because by then the
 * delete has committed and an Undo would do nothing.
 */
@Singleton
class UndoNotices
    @Inject
    constructor() {
        /** Test seam; production reads the wall clock. */
        internal var clock: () -> Long = System::currentTimeMillis

        // Conflated: only the newest staged action is undoable (UndoManager
        // commits the previous one when a new one is staged), so only the
        // newest notice is worth showing.
        private val notices = Channel<UndoNotice>(Channel.CONFLATED)

        /**
         * Hands [event] to whichever screen next collects [events]. Call it
         * right after staging, so the deadline matches the manager's timer.
         */
        fun post(event: UndoUiEvent) {
            notices.trySend(UndoNotice(event, clock() + UndoManager.UNDO_WINDOW_MS))
        }

        /** Milliseconds left in [notice]'s undo window (zero or less once it closed). */
        fun remainingMs(notice: UndoNotice): Long = notice.deadlineMs - clock()

        /** The posted notices, minus any whose window closed before delivery. */
        val events: Flow<UndoNotice> = notices.receiveAsFlow().filter { remainingMs(it) > 0 }
    }
