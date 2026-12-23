package app.clearsms.ui.common

import androidx.annotation.VisibleForTesting
import app.clearsms.data.repository.UndoManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An [UndoUiEvent] whose snackbar belongs to a different screen than the
 * one that staged the action, with the moment its standard undo window
 * closes. [id] makes two otherwise equal notices distinct.
 */
data class UndoNotice(
    val id: Long,
    val event: UndoUiEvent,
    /** The staged action's [UndoManager.Staged.token]: its Undo acts on that action only. */
    val token: Long,
    /** Wall-clock time the [UndoManager] timer commits the action, unless extended. */
    val deadlineMs: Long,
)

/**
 * App-wide holder of the [UndoNotice] waiting to be shown (issue #184): a
 * conversation deleted from its own overflow menu closes, and the tab it
 * returns to (the inbox, or the start tab when the inbox is hidden) shows
 * the Undo through [CrossScreenUndoEffect].
 *
 * Observed, not consumed: every tab host sees the same notice, and only the
 * host that actually showed its snackbar clears it ([finished]), so a host
 * that leaves composition mid-way (a fading tab, a rotation) never takes the
 * Undo with it. The staged action itself lives in the shared [UndoManager];
 * only the newest notice is kept, because only the newest action is
 * undoable.
 */
@Singleton
class UndoNotices
    @Inject
    constructor() {
        @Volatile
        @set:VisibleForTesting
        internal var clock: () -> Long = System::currentTimeMillis

        private val ids = AtomicLong()
        private val held = MutableStateFlow<UndoNotice?>(null)

        /** The notice waiting for a tab to show it, if any. */
        val pending: StateFlow<UndoNotice?> = held.asStateFlow()

        /** Call right after staging, so the deadline matches the manager's timer. */
        fun post(
            event: UndoUiEvent,
            token: Long,
        ) {
            held.value = UndoNotice(ids.incrementAndGet(), event, token, clock() + UndoManager.UNDO_WINDOW_MS)
        }

        /** Milliseconds left in [notice]'s standard window (zero or less once it closed). */
        fun remainingMs(notice: UndoNotice): Long = notice.deadlineMs - clock()

        /** [notice]'s snackbar is done; a newer notice is left alone. */
        fun finished(notice: UndoNotice) {
            held.compareAndSet(notice, null)
        }
    }
