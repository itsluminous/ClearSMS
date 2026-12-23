package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import app.clearsms.testing.FakeMessageRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The tab-side half of the cross-screen Undo (issue #184): the tab the
 * deleted conversation returns to takes the notice, holds it until its
 * snackbar is done (so a rotation shows it again), and its UNDO reverts the
 * staged delete in the one shared [UndoManager].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrossScreenUndoViewModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val undone = mutableListOf<List<Long>>()
    private val repository =
        object : FakeMessageRepository() {
            override suspend fun stageDeleteThreads(threadIds: List<Long>): List<Long> = listOf(11L, 12L)

            override suspend fun undoStagedDelete(ids: List<Long>) {
                undone += ids
            }
        }
    private val manager = UndoManager(repository, scope, { true })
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

    @Test
    fun `a notice is held until its snackbar finishes, then undo reverts the staged delete`() =
        runBlocking<Unit> {
            val vm = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)
            val collector = scope.launch { vm.collectNotices() }

            manager.stageDeleteThreads(listOf(7L))
            notices.post(UndoUiEvent.Deleted(1))
            val notice = checkNotNull(vm.pending.value)
            assertThat(notice.event).isEqualTo(UndoUiEvent.Deleted(1))
            assertThat(vm.remainingMs(notice)).isGreaterThan(0L)

            // A rotation re-collects the composition, not the ViewModel: the
            // notice is still there to be shown again.
            collector.cancel()
            assertThat(vm.pending.value).isEqualTo(notice)

            vm.undo()
            vm.finished(notice)
            assertThat(undone).containsExactly(listOf(11L, 12L))
            assertThat(vm.pending.value).isNull()
        }

    @Test
    fun `finishing an older notice never clears a newer one`() =
        runBlocking<Unit> {
            val vm = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)
            val collector = scope.launch { vm.collectNotices() }
            notices.post(UndoUiEvent.Deleted(1))
            val first = checkNotNull(vm.pending.value)
            notices.clock = { System.currentTimeMillis() + 1 }
            notices.post(UndoUiEvent.Deleted(2))
            vm.finished(first)
            assertThat(vm.pending.value?.event).isEqualTo(UndoUiEvent.Deleted(2))
            collector.cancel()
        }
}
