package app.clearsms.ui.common

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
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
import app.clearsms.R
import app.clearsms.data.repository.UndoManager
import app.clearsms.di.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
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
         * Shows [notice]'s Undo on [host] for as long as - and only while -
         * it can work, then clears the notice. The [UndoManager] is the one
         * authority on that:
         *  - no snackbar at all when the action is no longer undoable;
         *  - while the snackbar waits in the host's queue, the action is kept
         *    open in short [TICK_MS] steps;
         *  - once it is on screen (Material's own countdown starts then), the
         *    action is kept open for [showMs], the time Material will show it
         *    for, accessibility timeout included;
         *  - the moment the action stops being undoable (committed, or
         *    replaced by a newer one), the snackbar is taken down.
         * Returns the snackbar's result, or null when it was not shown or
         * was taken down. Cancelling the caller (the host left composition)
         * leaves the notice for the host that takes over.
         */
        suspend fun runUndoSnackbar(
            notice: UndoNotice,
            host: SnackbarHostState,
            message: String,
            actionLabel: String,
            showMs: Long,
        ): SnackbarResult? {
            if (!keepOpen(notice, TICK_MS * 2)) {
                notices.finished(notice)
                return null
            }
            // An unbounded accessibility timeout must not hold a staged
            // delete (still present for other SMS apps) open indefinitely.
            val holdMs = showMs.coerceAtMost(MAX_HOLD_MS)
            val visuals = UndoVisuals(message, actionLabel)
            val result =
                coroutineScope {
                    val shown = async { host.showSnackbar(visuals) }
                    val gone = async { undoManager.pendingUndo.first { it != notice.token } }
                    val heartbeat =
                        launch {
                            // Renewed every tick until the snackbar is done:
                            // two ticks while queued, the full showing time
                            // once this snackbar is the host's current one.
                            // keepOpen never shortens, so a late tick is safe.
                            while (true) {
                                val current = host.currentSnackbarData?.visuals === visuals
                                if (!keepOpen(notice, if (current) holdMs + TICK_MS else TICK_MS * 2)) return@launch
                                delay(TICK_MS)
                            }
                        }
                    select<SnackbarResult?> {
                        shown.onAwait { it }
                        gone.onAwait { null }
                    }.also {
                        // Cancelling showSnackbar takes the snackbar down,
                        // or out of the queue if it was still waiting.
                        heartbeat.cancel()
                        shown.cancel()
                        gone.cancel()
                    }
                }
            // Non-cancellable: a rotation or a tab change right after the tap
            // must not cut the revert short, or the held action would then
            // commit - to the bin, or forever with the bin off - after the
            // user pressed UNDO. Token-checked: never reverts a newer action.
            withContext(NonCancellable + ioDispatcher) {
                if (result == SnackbarResult.ActionPerformed) undoManager.undo(notice.token)
                notices.finished(notice)
            }
            return result
        }

        private suspend fun keepOpen(
            notice: UndoNotice,
            forMs: Long,
        ): Boolean = withContext(ioDispatcher) { undoManager.keepOpen(notice.token, forMs) }

        /** A distinct instance, so the host's current snackbar can be told apart from others. */
        private class UndoVisuals(
            override val message: String,
            override val actionLabel: String,
        ) : SnackbarVisuals {
            override val withDismissAction = false
            override val duration = SnackbarDuration.Short
        }

        companion object {
            /** How often a queued Undo renews its hold on the action. */
            const val TICK_MS = 500L

            /** [SnackbarDuration.Short], as Material times it before accessibility. */
            const val SHORT_SNACKBAR_MS = 4_000L

            /** Android's longest "time to take action" choice: 2 minutes. */
            const val MAX_HOLD_MS = 120_000L
        }
    }

/**
 * Shows, on [snackbarHostState], the Undo for an action another screen
 * staged and then left (issue #184: a conversation deleted from its own
 * overflow menu). Every tab the conversation can return to hosts it; see
 * CrossScreenUndoHostContractTest. The snackbar is a normal Short one, so
 * Material applies Android's accessibility "time to take action" to it
 * exactly as it does to the inbox's own Undo; see
 * [CrossScreenUndoViewModel.runUndoSnackbar] for how long its UNDO works.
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
        val message =
            when (val event = notice.event) {
                is UndoUiEvent.Deleted -> resources.getQuantityString(R.plurals.undo_deleted, event.count, event.count)
                is UndoUiEvent.Archived -> resources.getQuantityString(R.plurals.undo_archived, event.count, event.count)
            }
        viewModel.runUndoSnackbar(notice, snackbarHostState, message, undoLabel, shortSnackbarMs(accessibility))
    }
}

/**
 * How long Material shows a Short snackbar with an action, accessibility
 * timeout included: the same call, with the same arguments, as Material's
 * own SnackbarDuration timing.
 */
internal fun shortSnackbarMs(accessibility: AccessibilityManager?): Long =
    accessibility?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = CrossScreenUndoViewModel.SHORT_SNACKBAR_MS,
        containsIcons = true,
        containsText = true,
        containsControls = true,
    ) ?: CrossScreenUndoViewModel.SHORT_SNACKBAR_MS
