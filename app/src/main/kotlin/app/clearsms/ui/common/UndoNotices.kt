package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-process mailbox for an [UndoUiEvent] whose snackbar belongs to a
 * DIFFERENT screen than the one that staged the action (issue #184): a
 * conversation deleted from its own overflow menu closes, and the inbox it
 * returns to offers the Undo.
 *
 * The staged action itself lives in the shared [UndoManager]; this only
 * carries the "show the snackbar" request across the navigation. It is
 * single-consumer (the first collector takes it) and a notice older than
 * the undo window is dropped on delivery, because by then the delete has
 * already committed and an Undo would revert whatever is pending instead.
 */
@Singleton
class UndoNotices(
    private val clock: () -> Long,
) {
    @Inject
    constructor() : this(System::currentTimeMillis)

    private class Notice(
        val event: UndoUiEvent,
        val postedAtMs: Long,
    )

    // Conflated: only the newest staged action is undoable (UndoManager
    // commits the previous one when a new one is staged), so only the
    // newest notice is worth showing.
    private val notices = Channel<Notice>(Channel.CONFLATED)

    /** Hands [event] to whichever screen next collects [events]. */
    fun post(event: UndoUiEvent) {
        notices.trySend(Notice(event, clock()))
    }

    /** The posted notices, minus any that outlived the undo window before delivery. */
    val events: Flow<UndoUiEvent> =
        notices
            .receiveAsFlow()
            .filter { clock() - it.postedAtMs <= UndoManager.UNDO_WINDOW_MS }
            .map { it.event }
}
