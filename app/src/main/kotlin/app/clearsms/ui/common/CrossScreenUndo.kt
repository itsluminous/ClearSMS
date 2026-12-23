package app.clearsms.ui.common

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** The tab side of the cross-screen Undo: reads [UndoNotices], acts on the shared [UndoManager]. */
@HiltViewModel
class CrossScreenUndoViewModel
    @Inject
    constructor(
        private val notices: UndoNotices,
        private val undoManager: UndoManager,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        val pending: StateFlow<UndoNotice?> = notices.pending

        /**
         * How long [notice]'s snackbar stays up and its UNDO keeps working:
         * the standard window, lengthened to [recommendedMs] (Android's
         * accessibility "time to take action") when that is longer - in
         * which case the manager's commit is pushed back to match - minus
         * the time already gone. Computed from the notice's own post time,
         * so a rotation re-showing it never stretches the window again.
         * Zero or less when the window has closed.
         */
        suspend fun openWindowMs(
            notice: UndoNotice,
            recommendedMs: (Long) -> Long,
        ): Long {
            val standard = UndoManager.UNDO_WINDOW_MS
            val extra = maxOf(0L, recommendedMs(standard) - standard)
            if (notices.remainingMs(notice) + extra <= 0) return 0
            if (extra > 0) undoManager.extendWindow(notice.token, notice.deadlineMs + extra)
            return notices.remainingMs(notice) + extra
        }

        /** [notice]'s snackbar is done (acted on, timed out or swiped away). */
        fun finished(notice: UndoNotice) = notices.finished(notice)

        /** Reverts [notice]'s own action, never a newer one staged meanwhile. */
        fun undo(notice: UndoNotice) {
            viewModelScope.launch(ioDispatcher) { undoManager.undo(notice.token) }
        }
    }

/**
 * Shows, on [snackbarHostState], the Undo for an action another screen
 * staged and then left (issue #184: a conversation deleted from its own
 * overflow menu). Every tab the conversation can return to hosts it; see
 * CrossScreenUndoHostContractTest.
 *
 * The snackbar lasts exactly as long as its UNDO can still work: the rest
 * of the undo window, lengthened (with the window) to the accessibility
 * timeout. It takes the host from any snackbar already showing, because it
 * is the only one with a deadline and a consequence.
 */
@Composable
fun CrossScreenUndoEffect(
    snackbarHostState: SnackbarHostState,
    viewModel: CrossScreenUndoViewModel = hiltViewModel(),
) {
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val undoLabel = stringResource(R.string.undo_action)
    val resources = LocalContext.current.resources
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(pending) {
        val notice = pending ?: return@LaunchedEffect
        val windowMs = viewModel.openWindowMs(notice) { recommendedUndoTimeoutMs(accessibility, it) }
        if (windowMs <= 0) {
            viewModel.finished(notice)
            return@LaunchedEffect
        }
        val message =
            when (val event = notice.event) {
                is UndoUiEvent.Deleted -> resources.getQuantityString(R.plurals.undo_deleted, event.count, event.count)
                is UndoUiEvent.Archived -> resources.getQuantityString(R.plurals.undo_archived, event.count, event.count)
            }
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            withTimeoutOrNull(windowMs) {
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = undoLabel,
                    duration = SnackbarDuration.Indefinite,
                )
            }
        if (result == SnackbarResult.ActionPerformed) viewModel.undo(notice)
        // Not reached when this host leaves composition first: the notice
        // then stays for the host that takes over (or the same one after a
        // rotation), for whatever is left of its window.
        viewModel.finished(notice)
    }
}

/** The timeout Material gives an action snackbar, for [baseMs]. */
private fun recommendedUndoTimeoutMs(
    accessibility: AccessibilityManager?,
    baseMs: Long,
): Long =
    accessibility?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = baseMs,
        containsIcons = false,
        containsText = true,
        containsControls = true,
    ) ?: baseMs
