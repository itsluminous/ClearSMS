package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import app.clearsms.testing.FakeMessageRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The tab side of the cross-screen Undo (issue #184): the UndoManager is the
 * one authority on whether the Undo still works. The snackbar's time on
 * screen keeps the action open, an action that stopped being undoable gets
 * no snackbar (or loses the one it had), and UNDO reverts exactly the
 * notice's own action.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrossScreenUndoViewModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val undone = mutableListOf<List<Long>>()
    private val commits = mutableListOf<List<Long>>()
    private val repository =
        object : FakeMessageRepository() {
            override suspend fun stageDeleteThreads(threadIds: List<Long>): List<Long> = threadIds.map { it * 10 }

            override suspend fun undoStagedDelete(ids: List<Long>) {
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

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
    }

    private fun vm(manager: UndoManager) = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)

    private suspend fun staged(
        manager: UndoManager,
        threadId: Long,
    ): UndoNotice {
        val staged = manager.stageDeleteThreadsTracked(listOf(threadId))
        notices.post(UndoUiEvent.Deleted(staged.count), staged.token)
        return checkNotNull(notices.pending.value)
    }

    @Test
    fun `showing the snackbar keeps the action undoable for as long as it shows`() =
        runBlocking<Unit> {
            // A 50 ms standard window, and a snackbar the accessibility
            // timeout keeps up for 300 ms.
            val manager = UndoManager(repository, scope, { true }, undoWindowMs = 50)
            val vm = vm(manager)
            val notice = staged(manager, 7L)

            assertThat(vm.keepOpenWhileShown(notice, showMs = 300)).isTrue()
            delay(200)
            assertThat(commits).isEmpty()
            vm.undo(notice)
            delay(50)
            assertThat(undone).containsExactly(listOf(70L))
        }

    @Test
    fun `an action that is no longer undoable gets no snackbar`() =
        runBlocking<Unit> {
            val manager = UndoManager(repository, scope, { true }, undoWindowMs = 20)
            val vm = vm(manager)
            val notice = staged(manager, 7L)
            delay(200)
            assertThat(commits).containsExactly(listOf(70L))
            assertThat(vm.keepOpenWhileShown(notice, showMs = 4_000)).isFalse()
        }

    @Test
    fun `a newer action closes the shown snackbar and its undo does nothing`() =
        runBlocking<Unit> {
            val manager = UndoManager(repository, scope, { true })
            val vm = vm(manager)
            val notice = staged(manager, 7L)
            assertThat(vm.keepOpenWhileShown(notice, showMs = 4_000)).isTrue()
            val gone = scope.async { vm.awaitGone(notice) }
            assertThat(gone.isCompleted).isFalse()

            // The inbox stages its own delete while the snackbar is up.
            manager.stageDeleteThreads(listOf(8L))

            withTimeout(1_000) { gone.await() }
            vm.undo(notice)
            delay(50)
            assertThat(undone).isEmpty()
            vm.finished(notice)
            assertThat(notices.pending.value).isNull()
        }
}
