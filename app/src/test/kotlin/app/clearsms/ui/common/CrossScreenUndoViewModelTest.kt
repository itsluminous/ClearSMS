package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import app.clearsms.testing.FakeMessageRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The tab side of the cross-screen Undo (issue #184): the window a snackbar
 * gets (standard, or the longer accessibility timeout with the manager's
 * commit pushed back to match), and an UNDO that reverts exactly the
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

    private suspend fun staged(
        manager: UndoManager,
        threadId: Long,
    ): UndoNotice {
        val staged = manager.stageDeleteThreadsTracked(listOf(threadId))
        notices.post(UndoUiEvent.Deleted(staged.count), staged.token)
        return checkNotNull(notices.pending.value)
    }

    @Test
    fun `without an accessibility timeout the snackbar gets what is left of the window`() =
        runBlocking<Unit> {
            val manager = UndoManager(repository, scope, { true })
            val vm = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)
            val notice = staged(manager, 7L)

            val window = vm.openWindowMs(notice) { it }
            assertThat(window).isAtMost(UndoManager.UNDO_WINDOW_MS)
            assertThat(window).isGreaterThan(UndoManager.UNDO_WINDOW_MS - 1_000)
        }

    @Test
    fun `a longer accessibility timeout lengthens the snackbar and the commit together`() =
        runBlocking<Unit> {
            val manager = UndoManager(repository, scope, { true }, undoWindowMs = 50)
            val vm = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)
            val notice = staged(manager, 7L)

            // The user's "time to take action" asks for 3x.
            val window = vm.openWindowMs(notice) { it * 3 }
            assertThat(window).isGreaterThan(UndoManager.UNDO_WINDOW_MS)
            delay(200)
            // The manager's own 50 ms window passed, but the commit waits.
            assertThat(commits).isEmpty()
            vm.undo(notice)
            delay(50)
            assertThat(undone).containsExactly(listOf(70L))
        }

    @Test
    fun `undo reverts the notice's own action only`() =
        runBlocking<Unit> {
            val manager = UndoManager(repository, scope, { true })
            val vm = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)
            val notice = staged(manager, 7L)
            // The inbox stages its own delete while the notice is up.
            manager.stageDeleteThreads(listOf(8L))

            vm.undo(notice)
            delay(50)
            assertThat(undone).isEmpty()
            vm.finished(notice)
            assertThat(notices.pending.value).isNull()
        }

    @Test
    fun `a notice whose window has closed gets no snackbar`() =
        runBlocking<Unit> {
            val manager = UndoManager(repository, scope, { true })
            val vm = CrossScreenUndoViewModel(notices, manager, Dispatchers.Unconfined)
            val notice = staged(manager, 7L)
            notices.clock = { System.currentTimeMillis() + UndoManager.UNDO_WINDOW_MS + 1 }
            assertThat(vm.openWindowMs(notice) { it }).isAtMost(0L)
        }
}
