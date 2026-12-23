package app.clearsms.ui.common

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.clearsms.R
import app.clearsms.data.repository.UndoManager
import app.clearsms.di.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Holds the [UndoNotice] a tab is showing, so a rotation (which restarts the
 * composition and cancels the snackbar) shows it again for whatever is left
 * of its window instead of losing the Undo.
 */
@HiltViewModel
class CrossScreenUndoViewModel
    @Inject
    constructor(
        private val notices: UndoNotices,
        private val undoManager: UndoManager,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val held = MutableStateFlow<UndoNotice?>(null)
        val pending: StateFlow<UndoNotice?> = held.asStateFlow()

        /**
         * Takes notices while the hosting screen is composed (never from
         * here, in the ViewModel: a tab kept in the saved back stack would
         * then take a notice meant for the tab the user is looking at).
         */
        suspend fun collectNotices() {
            notices.events.collect { held.value = it }
        }

        fun remainingMs(notice: UndoNotice): Long = notices.remainingMs(notice)

        /** The snackbar for [notice] is done (acted on, timed out or swiped away). */
        fun finished(notice: UndoNotice) {
            held.compareAndSet(notice, null)
        }

        fun undo() {
            viewModelScope.launch(ioDispatcher) { undoManager.undo() }
        }
    }

/**
 * Shows, on [snackbarHostState], the Undo for an action another screen
 * staged and then left (issue #184: a conversation deleted from its own
 * overflow menu). Hosted by every tab the conversation can return to.
 *
 * The snackbar lives only as long as the undo window the shared
 * [UndoManager] still has open: an UNDO still on screen after the delete
 * committed would do nothing, and the window started before this screen
 * appeared.
 */
@Composable
fun CrossScreenUndoEffect(
    snackbarHostState: SnackbarHostState,
    viewModel: CrossScreenUndoViewModel = hiltViewModel(),
) {
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val undoLabel = stringResource(R.string.undo_action)
    val resources = LocalContext.current.resources
    LaunchedEffect(viewModel) { viewModel.collectNotices() }
    LaunchedEffect(pending) {
        val notice = pending ?: return@LaunchedEffect
        val remaining = viewModel.remainingMs(notice)
        if (remaining <= 0) {
            viewModel.finished(notice)
            return@LaunchedEffect
        }
        val message =
            when (val event = notice.event) {
                is UndoUiEvent.Deleted -> resources.getQuantityString(R.plurals.undo_deleted, event.count, event.count)
                is UndoUiEvent.Archived -> resources.getQuantityString(R.plurals.undo_archived, event.count, event.count)
            }
        // Indefinite, bounded by the window: Short (4s) could outlive the
        // remaining window, and accessibility timeouts lengthen it further.
        val result =
            withTimeoutOrNull(remaining) {
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Indefinite,
                )
            }
        if (result == SnackbarResult.ActionPerformed) viewModel.undo()
        viewModel.finished(notice)
    }
}
