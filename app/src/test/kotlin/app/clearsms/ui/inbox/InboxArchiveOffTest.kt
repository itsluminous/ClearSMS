package app.clearsms.ui.inbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.repository.SenderBlocker
import app.clearsms.data.repository.SenderMuter
import app.clearsms.data.repository.UndoManager
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SwipeAction
import app.clearsms.sms.ContactsSource
import app.clearsms.testing.FakeMessageRepository
import app.clearsms.testing.FakeSettingsRepository
import app.clearsms.testing.InMemoryPreferencesDataStore
import app.clearsms.testing.ViewModelDatabaseFixture
import app.clearsms.work.CatchUpSyncScheduler
import app.clearsms.work.SyncCheckpointStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Settings -> Messages -> Archived messages switches ARCHIVING itself, not
 * just the inbox's pull-down row: with it off the inbox offers no way to
 * archive (no swipe, no selection-bar action) and the ViewModel refuses an
 * archive request that reaches it anyway. With it on and nothing archived,
 * the pull-down row still exists, saying nothing is archived.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class InboxArchiveOffTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var context: Context
    private lateinit var db: ClearSmsDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var repository: RecordingRepository
    private lateinit var settings: FakeSettingsRepository

    /** Records every archive write the inbox makes. */
    private class RecordingRepository : FakeMessageRepository() {
        val archiveWrites = mutableListOf<String>()

        override suspend fun archiveThreads(
            threadIds: List<Long>,
            archived: Boolean,
        ) {
            archiveWrites += "threads $threadIds -> $archived"
        }

        override suspend fun archive(
            messageId: Long,
            archived: Boolean,
        ) {
            archiveWrites += "message $messageId -> $archived"
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        db =
            fixture
                .onDatabase(Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java))
                .allowMainThreadQueries()
                .build()
        repository = RecordingRepository()
        settings = FakeSettingsRepository()
    }

    @After
    fun tearDown() {
        WorkManager
            .getInstance(context)
            .cancelAllWork()
            .result
            .get()
        scope.cancel()
        fixture.close(db)
        Dispatchers.resetMain()
    }

    private fun viewModel(): InboxViewModel {
        val senderMuter = SenderMuter(settings)
        val vm =
            InboxViewModel(
                context = context,
                messageRepository = repository,
                undoManager = UndoManager(repository, scope, { true }),
                senderBlocker = SenderBlocker(settings, repository, senderMuter, InMemoryPreferencesDataStore(), scope),
                senderMuter = senderMuter,
                senderIdLookup = SenderIdLookup { null },
                contactsSource = ContactsSource(context),
                settings = settings,
                catchUpSyncScheduler =
                    CatchUpSyncScheduler(
                        context,
                        db.messageDao(),
                        WorkManager.getInstance(context),
                        SyncCheckpointStore(InMemoryPreferencesDataStore()),
                        dispatcher,
                    ),
                workManager = WorkManager.getInstance(context),
                ioDispatcher = dispatcher,
            )
        return fixture.own(vm)
    }

    private fun archived(id: Long) =
        MessageEntity(
            id = id,
            threadId = id,
            sender = "SYNTH$id",
            normalizedSender = "SYNTH$id",
            body = "synthetic archived body $id",
            timestamp = 1_000 * id,
            category = Category.PROMOTIONAL,
            isRead = true,
            isArchived = true,
        )

    @Test
    fun `with archiving off neither swipe direction archives`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            settings.swipeActionStart.value = SwipeAction.ARCHIVE
            settings.swipeActionEnd.value = SwipeAction.ARCHIVE
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(vm.uiState.value.swipeStart).isEqualTo(SwipeAction.NONE)
            assertThat(vm.uiState.value.swipeEnd).isEqualTo(SwipeAction.NONE)

            // Turning archiving back on restores the stored choice.
            settings.archivingEnabled.value = true
            advanceUntilIdle()
            assertThat(vm.uiState.value.swipeStart).isEqualTo(SwipeAction.ARCHIVE)
            assertThat(vm.uiState.value.swipeEnd).isEqualTo(SwipeAction.ARCHIVE)
        }

    @Test
    fun `with archiving off the other swipe actions are untouched`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            settings.swipeActionStart.value = SwipeAction.TOGGLE_READ
            settings.swipeActionEnd.value = SwipeAction.DELETE
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertThat(vm.uiState.value.swipeStart).isEqualTo(SwipeAction.TOGGLE_READ)
            assertThat(vm.uiState.value.swipeEnd).isEqualTo(SwipeAction.DELETE)
        }

    @Test
    fun `with archiving off an archive request writes nothing`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.archive(7)
            vm.enterSelection(7)
            vm.archiveSelected()
            advanceUntilIdle()

            assertThat(repository.archiveWrites).isEmpty()
        }

    @Test
    fun `with archiving on an archive request still archives`() =
        runTest(dispatcher) {
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.archive(7)
            advanceUntilIdle()

            assertThat(repository.archiveWrites).containsExactly("message 7 -> true")
        }

    @Test
    fun `with archiving on and nothing archived the pull-down row still exists, empty`() =
        runTest(dispatcher) {
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val row = vm.uiState.value.archivedRow
            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(row).isNotNull()
            assertThat(row!!.count).isEqualTo(0)
            assertThat(row.newestNames).isEmpty()

            // Archiving something fills the same row in.
            repository.archived.value = listOf(archived(1))
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.archivedRow
                    ?.count,
            ).isEqualTo(1)
        }

    @Test
    fun `with archiving off there is no row, archived or not`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()
            assertThat(vm.uiState.value.archivedRow).isNull()

            repository.archived.value = listOf(archived(1))
            advanceUntilIdle()
            assertThat(vm.uiState.value.archivedRow).isNull()
        }
}

/**
 * Source contracts for the UI wiring a unit test cannot drive: the
 * selection bar renders FROM [SelectionBarLayout.inlineActions] with the
 * archiving switch, the empty row says nothing is archived, and Settings
 * asks before turning archiving off.
 */
class ArchiveOffContractTest {
    private fun source(path: String) = java.io.File("src/main/kotlin/app/clearsms/$path").readText()

    @Test
    fun `the selection bar renders its inline icons from the layout, with the archiving switch`() {
        val screen = source("ui/inbox/InboxScreen.kt")
        assertThat(screen).contains("SelectionBarLayout.inlineActions(archivingEnabled).forEach")
        assertThat(screen).contains("archivingEnabled = state.archivingEnabled,")
        // The swipes read the ViewModel's effective actions, never the stored ones.
        assertThat(screen).contains("else state.swipeStart")
        assertThat(screen).contains("else state.swipeEnd")
    }

    @Test
    fun `the empty Archived row says nothing is archived and shows no count badge`() {
        val row = source("ui/inbox/ArchivedReveal.kt")
        assertThat(row).contains("summary.isEmpty -> stringResource(R.string.archived_empty_title)")
        assertThat(row).contains("if (summary.isEmpty) {\n                    null")
    }

    @Test
    fun `the empty row is spoken as what it shows`() {
        val row = source("ui/inbox/ArchivedReveal.kt")
        assertThat(row).contains("stringResource(R.string.inbox_archived_row_empty_description)")
        // The title's "Show archived" action and the row share one description.
        assertThat(source("ui/inbox/InboxScreen.kt")).contains("archivedRow?.let { archivedRowDescription(it) }")
    }

    @Test
    fun `an inbox with no conversation anywhere keeps its empty state and offers no row`() {
        val screen = source("ui/inbox/InboxScreen.kt")
        assertThat(screen).contains("val archivedRow = state.archivedRow.takeIf { state.loaded && !inboxAndArchiveEmpty }")
        assertThat(screen).contains("} else if (inboxAndArchiveEmpty) {")
    }

    @Test
    fun `Settings confirms turning archiving off with the shared dialog shape`() {
        val settings = source("ui/settings/SettingsScreen.kt")
        val dialog = settings.substringAfter("pendingArchivingOff?.let { count ->").substringBefore("\n    }\n")
        assertThat(dialog).contains("AlertDialog(")
        assertThat(dialog).contains("onDismissRequest = viewModel::dismissArchivingOff")
        assertThat(dialog).contains("TextButton(onClick = viewModel::confirmArchivingOff)")
        assertThat(dialog).contains("TextButton(onClick = viewModel::dismissArchivingOff)")
        assertThat(dialog).contains("R.plurals.settings_archived_off_text")
        // The swipe pickers hide Archive while archiving is off.
        assertThat(settings).contains("SwipeAction.choices(state.archivingEnabled)")
    }
}
