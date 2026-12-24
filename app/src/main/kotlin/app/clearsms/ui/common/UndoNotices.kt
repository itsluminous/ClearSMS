package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What a tab should say about an action another screen staged and then
 * left: the snackbar text ([event]) and which staged action its UNDO acts
 * on ([token], an [UndoManager.Staged.token]). [id] makes two otherwise
 * equal notices distinct. Whether the Undo can still work is NOT here: the
 * [UndoManager] alone answers that, through [UndoManager.pendingUndo].
 */
data class UndoNotice(
    val id: Long,
    val event: UndoUiEvent,
    val token: Long,
)

/**
 * App-wide holder of the [UndoNotice] waiting to be shown (issue #184): a
 * conversation deleted from its own overflow menu closes, and the tab it
 * returns to (the inbox, or the start tab when the inbox is hidden) shows
 * the Undo through [CrossScreenUndoEffect].
 *
 * Observed, not consumed: every tab host sees the same notice, and only the
 * host that actually finished showing it clears it ([finished]), so a host
 * that leaves composition mid-way (a fading tab, a rotation) never takes the
 * Undo with it. Only the newest notice is kept, because only the newest
 * staged action is undoable.
 */
@Singleton
class UndoNotices
    @Inject
    constructor() {
        private val ids = AtomicLong()
        private val held = MutableStateFlow<UndoNotice?>(null)

        /** The notice waiting for a tab to show it, if any. */
        val pending: StateFlow<UndoNotice?> = held.asStateFlow()

        /** Hands the Undo for the action [token] names to the tab the user lands on. */
        fun post(
            event: UndoUiEvent,
            token: Long,
        ) {
            held.value = UndoNotice(ids.incrementAndGet(), event, token)
        }

        /** [notice]'s snackbar is done; a newer notice is left alone. */
        fun finished(notice: UndoNotice) {
            held.compareAndSet(notice, null)
        }
    }
