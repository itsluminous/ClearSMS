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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The tab side of the cross-screen Undo: reads [UndoNotices], asks the shared [UndoManager]. */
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
         * Keeps [notice]'s action undoable for at least [showMs] from now
         * (how long the snackbar about to show will stay up). False when the
         * action is no longer undoable - undone, committed, or replaced by a
         * newer one - and no snackbar may offer its UNDO.
         */
        suspend fun keepOpenWhileShown(
            notice: UndoNotice,
            showMs: Long,
        ): Boolean = withContext(ioDispatcher) { undoManager.keepOpen(notice.token, showMs + SHOW_MARGIN_MS) }

        /** Suspends until [notice]'s action stops being undoable. */
        suspend fun awaitGone(notice: UndoNotice) {
            undoManager.pendingUndo.first { it?.token != notice.token }
        }

        /** [notice]'s snackbar is done (acted on, timed out, swiped away or closed). */
        fun finished(notice: UndoNotice) = notices.finished(notice)

        /** Reverts [notice]'s own action, never a newer one staged meanwhile. */
        fun undo(notice: UndoNotice) {
            viewModelScope.launch(ioDispatcher) { undoManager.undo(notice.token) }
        }

        companion object {
            /** Covers the snackbar's enter animation and the tap's trip to the manager. */
            const val SHOW_MARGIN_MS = 1_000L

            /** [SnackbarDuration.Short], as Material times it before accessibility. */
            const val SHORT_SNACKBAR_MS = 4_000L
        }
    }

/**
 * Shows, on [snackbarHostState], the Undo for an action another screen
 * staged and then left (issue #184: a conversation deleted from its own
 * overflow menu). Every tab the conversation can return to hosts it; see
 * CrossScreenUndoHostContractTest.
 *
 * The [UndoManager] is the one authority on whether the UNDO can still
 * work. The snackbar is a normal Short one, so Material applies Android's
 * accessibility "time to take action" to it exactly as it does to the
 * inbox's own Undo, and the manager is asked to keep the action open for
 * that whole time. The moment the action stops being undoable (a newer
 * action committed it, its window closed), the snackbar is taken down, so
 * an UNDO never shows for something that can no longer be undone.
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
        val showMs = shortSnackbarMs(accessibility)
        if (!viewModel.keepOpenWhileShown(notice, showMs)) {
            viewModel.finished(notice)
            return@LaunchedEffect
        }
        val message =
            when (val event = notice.event) {
                is UndoUiEvent.Deleted -> resources.getQuantityString(R.plurals.undo_deleted, event.count, event.count)
                is UndoUiEvent.Archived -> resources.getQuantityString(R.plurals.undo_archived, event.count, event.count)
            }
        val result =
            coroutineScope {
                val shown =
                    async {
                        snackbarHostState.showSnackbar(
                            message = message,
                            actionLabel = undoLabel,
                            duration = SnackbarDuration.Short,
                        )
                    }
                val gone = async { viewModel.awaitGone(notice) }
                // Cancelling showSnackbar takes the snackbar down (or out of
                // the queue, if another one is still showing).
                select<SnackbarResult?> {
                    shown.onAwait { it }
                    gone.onAwait { null }
                }.also {
                    shown.cancel()
                    gone.cancel()
                }
            }
        if (result == SnackbarResult.ActionPerformed) viewModel.undo(notice)
        // Not reached when this host leaves composition first: the notice
        // then stays for the host that takes over (or the same one after a
        // rotation), while its action is still undoable.
        viewModel.finished(notice)
    }
}

/** How long Material shows a Short snackbar with an action, accessibility timeout included. */
private fun shortSnackbarMs(accessibility: AccessibilityManager?): Long =
    accessibility?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = CrossScreenUndoViewModel.SHORT_SNACKBAR_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
    ) ?: CrossScreenUndoViewModel.SHORT_SNACKBAR_MS
