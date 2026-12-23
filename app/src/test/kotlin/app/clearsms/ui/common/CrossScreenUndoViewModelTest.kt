package app.clearsms.ui.common

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import app.clearsms.data.repository.UndoManager
import app.clearsms.testing.FakeMessageRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The cross-screen Undo snackbar (issue #184), run against a real
 * [SnackbarHostState] on virtual time. The [UndoManager] is the one
 * authority on whether the Undo works: no snackbar for an action that is no
 * longer undoable, the snackbar is taken down the moment a newer action
 * replaces it, a snackbar waiting in the queue keeps its action open, and
 * UNDO reverts exactly the notice's own action. No SnackbarHost is composed
 * here, so nothing times a snackbar out except the manager.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrossScreenUndoViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val undone = mutableListOf<List<Long>>()

    /** When set, the revert waits on it, so a test can cancel mid-revert. */
    private var revertGate: CompletableDeferred<Unit>? = null
    private val commits = mutableListOf<List<Long>>()
    private val repository =
        object : FakeMessageRepository() {
            override suspend fun stageDeleteThreads(threadIds: List<Long>): List<Long> = threadIds.map { it * 10 }

            override suspend fun undoStagedDelete(ids: List<Long>) {
                revertGate?.await()
                undone += ids
            }

            override suspend fun commitStagedDelete(
                ids: List<Long>,
                toBin: Boolean,
            ) {
                commits += ids
            }
        }
    private val notices = UndoNotices()
    private val host = SnackbarHostState()

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private fun TestScope.manager() = UndoManager(repository, backgroundScope, { true }, elapsedMs = { testScheduler.currentTime })

    private fun vm(manager: UndoManager) = CrossScreenUndoViewModel(notices, manager, dispatcher)

    private suspend fun staged(manager: UndoManager): UndoNotice {
        val staged = manager.stageDeleteThreadsTracked(listOf(7L))
        notices.post(UndoUiEvent.Deleted(staged.count), staged.token)
        return checkNotNull(notices.pending.value)
    }

    private fun TestScope.show(
        vm: CrossScreenUndoViewModel,
        notice: UndoNotice,
    ) = async { vm.runUndoSnackbar(notice, host, "1 deleted", "Undo", showMs = 4_000) }

    @Test
    fun `undo on the shown snackbar reverts the notice's action and clears the notice`() =
        runTest(dispatcher) {
            val manager = manager()
            val notice = staged(manager)
            val run = show(vm(manager), notice)
            runCurrent()
            assertThat(host.currentSnackbarData?.visuals?.message).isEqualTo("1 deleted")

            host.currentSnackbarData!!.performAction()
            runCurrent()

            assertThat(run.await()).isEqualTo(SnackbarResult.ActionPerformed)
            assertThat(undone).containsExactly(listOf(70L))
            assertThat(commits).isEmpty()
            assertThat(notices.pending.value).isNull()
        }

    @Test
    fun `a newer action takes the snackbar down`() =
        runTest(dispatcher) {
            val manager = manager()
            val notice = staged(manager)
            val run = show(vm(manager), notice)
            runCurrent()
            assertThat(host.currentSnackbarData).isNotNull()

            // The inbox stages its own delete while the snackbar is up.
            manager.stageDeleteThreads(listOf(8L))
            runCurrent()

            assertThat(run.await()).isNull()
            assertThat(host.currentSnackbarData).isNull()
            assertThat(commits).containsExactly(listOf(70L))
            assertThat(undone).isEmpty()
            assertThat(notices.pending.value).isNull()
        }

    @Test
    fun `an action that is no longer undoable gets no snackbar`() =
        runTest(dispatcher) {
            val manager = manager()
            val notice = staged(manager)
            advanceTimeBy(UndoManager.UNDO_WINDOW_MS + 1)
            runCurrent()
            assertThat(commits).containsExactly(listOf(70L))

            val run = show(vm(manager), notice)
            runCurrent()
            assertThat(run.await()).isNull()
            assertThat(host.currentSnackbarData).isNull()
        }

    @Test
    fun `while queued behind another snackbar the action stays open, then gets its full showing time`() =
        runTest(dispatcher) {
            val manager = manager()
            val notice = staged(manager)
            val other = async { host.showSnackbar("OTP copied") }
            runCurrent()
            val run = show(vm(manager), notice)

            // Far past the standard 5 s window, still queued: not committed.
            advanceTimeBy(20_000)
            runCurrent()
            assertThat(commits).isEmpty()
            assertThat(host.currentSnackbarData?.visuals?.message).isEqualTo("OTP copied")

            host.currentSnackbarData!!.dismiss()
            runCurrent()
            assertThat(other.await()).isEqualTo(SnackbarResult.Dismissed)
            assertThat(host.currentSnackbarData?.visuals?.message).isEqualTo("1 deleted")

            // On screen, the action stays held: 4 s later it is still open.
            advanceTimeBy(4_000)
            runCurrent()
            assertThat(commits).isEmpty()
            // Material times the snackbar out (this is what SnackbarHost
            // does after its own 4 s). The action then commits within the
            // last hold, which never outlasts the showing by more than a tick.
            host.currentSnackbarData!!.dismiss()
            runCurrent()
            assertThat(run.await()).isEqualTo(SnackbarResult.Dismissed)
            assertThat(commits).isEmpty()
            advanceTimeBy(4_000 + CrossScreenUndoViewModel.TICK_MS + 1)
            runCurrent()
            assertThat(commits).containsExactly(listOf(70L))
            assertThat(notices.pending.value).isNull()
        }

    @Test
    fun `a host that leaves composition leaves the notice for the next one`() =
        runTest(dispatcher) {
            val manager = manager()
            val notice = staged(manager)
            val run = show(vm(manager), notice)
            runCurrent()
            run.cancel()
            runCurrent()
            assertThat(host.currentSnackbarData).isNull()
            assertThat(notices.pending.value).isEqualTo(notice)

            // The next host (or the same one after a rotation) shows it.
            val again = show(vm(manager), notice)
            runCurrent()
            host.currentSnackbarData!!.performAction()
            runCurrent()
            assertThat(again.await()).isEqualTo(SnackbarResult.ActionPerformed)
            assertThat(undone).containsExactly(listOf(70L))
        }

    @Test
    fun `a rotation during the revert does not cut it short - the delete never commits`() =
        runTest(dispatcher) {
            val manager = manager()
            val notice = staged(manager)
            val gate = CompletableDeferred<Unit>()
            revertGate = gate
            val run = show(vm(manager), notice)
            runCurrent()

            host.currentSnackbarData!!.performAction()
            runCurrent()
            // The revert is under way (waiting inside the repository) when
            // the host leaves composition.
            run.cancel()
            gate.complete(Unit)
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()

            assertThat(undone).containsExactly(listOf(70L))
            assertThat(commits).isEmpty()
            assertThat(notices.pending.value).isNull()
        }
}
