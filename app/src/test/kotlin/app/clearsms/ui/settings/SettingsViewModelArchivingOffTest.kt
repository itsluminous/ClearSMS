package app.clearsms.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.clearsms.data.backup.BackupManager
import app.clearsms.data.backup.RoomUserRuleStore
import app.clearsms.data.backup.SettingsBackupManager
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.repository.SenderBlocker
import app.clearsms.data.repository.SenderMuter
import app.clearsms.data.rules.RuleImporter
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SwipeAction
import app.clearsms.testing.FakeMessageRepository
import app.clearsms.testing.FakeSettingsRepository
import app.clearsms.testing.InMemoryPreferencesDataStore
import app.clearsms.testing.ViewModelDatabaseFixture
import app.clearsms.ui.common.UiPrefs
import app.clearsms.ui.composemsg.ContactSuggestions
import app.clearsms.ui.finance.BalanceVisibility
import app.clearsms.work.ReminderAlarmScheduler
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Turning archiving off (Settings -> Messages -> Archived messages), on
 * the REAL [SettingsViewModel]: with conversations archived it only asks
 * ([SettingsViewModel.pendingArchivingOff]); Cancel changes nothing; Agree
 * unarchives everything and only then stores OFF. With nothing archived it
 * turns off at once, with no question.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelArchivingOffTest {
    private lateinit var context: Context
    private lateinit var db: ClearSmsDatabase
    private val fixture = ViewModelDatabaseFixture()
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val settings = FakeSettingsRepository()

    /** Records whether archiving was still ON at the moment the unarchive ran. */
    private inner class OrderRecordingRepository : FakeMessageRepository() {
        val archivingAtUnarchive = mutableListOf<Boolean>()

        override suspend fun unarchiveAll(): Int {
            archivingAtUnarchive += settings.archivedInboxRow.value
            return super.unarchiveAll()
        }
    }

    private val messages = OrderRecordingRepository()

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

    private fun viewModel(): SettingsViewModel {
        val json = Json { ignoreUnknownKeys = true }
        val senderMuter = SenderMuter(settings)
        val vm =
            SettingsViewModel(
                context = context,
                settings = settings,
                uiPrefs = UiPrefs(InMemoryPreferencesDataStore()),
                messageRepository = messages,
                senderBlocker = SenderBlocker(settings, messages, senderMuter, InMemoryPreferencesDataStore(), scope),
                senderMuter = senderMuter,
                contactSuggestions = ContactSuggestions(context),
                backupManager = BackupManager(db, json),
                settingsBackupManager =
                    SettingsBackupManager(
                        InMemoryPreferencesDataStore(),
                        json,
                        appVersion = "test",
                        userRules = RoomUserRuleStore(db),
                        ruleImporter = RuleImporter(json),
                    ),
                workManager = WorkManager.getInstance(context),
                balanceVisibility = BalanceVisibility(),
                reminderAlarmScheduler = ReminderAlarmScheduler(context, db.reminderDao(), settings),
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
    fun `turning off with conversations archived asks first and changes nothing yet`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1), archived(2))
            val vm = viewModel()

            vm.setArchivedInboxRow(false)
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isEqualTo(2)
            assertThat(settings.archivedInboxRow.value).isTrue()
            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
            assertThat(messages.archived.value).hasSize(2)
        }

    @Test
    fun `cancel keeps archiving on and every conversation archived`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1))
            val vm = viewModel()
            vm.setArchivedInboxRow(false)
            advanceUntilIdle()

            vm.dismissArchivingOff()
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(settings.archivedInboxRow.value).isTrue()
            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
            assertThat(messages.archived.value).hasSize(1)
        }

    @Test
    fun `agree unarchives everything, then turns archiving off`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1), archived(2), archived(3))
            val vm = viewModel()
            vm.setArchivedInboxRow(false)
            advanceUntilIdle()

            vm.confirmArchivingOff()
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(messages.archived.value).isEmpty()
            assertThat(settings.archivedInboxRow.value).isFalse()
            // Unarchived while the switch was still on: OFF is stored last.
            assertThat(messages.archivingAtUnarchive).containsExactly(true)
        }

    @Test
    fun `a second agree does nothing more`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1))
            val vm = viewModel()
            vm.setArchivedInboxRow(false)
            advanceUntilIdle()

            vm.confirmArchivingOff()
            vm.confirmArchivingOff()
            advanceUntilIdle()

            assertThat(messages.unarchiveAllCalls).isEqualTo(1)
        }

    @Test
    fun `turning off with nothing archived needs no question`() =
        runTest(dispatcher) {
            val vm = viewModel()

            vm.setArchivedInboxRow(false)
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(settings.archivedInboxRow.value).isFalse()
        }

    @Test
    fun `turning on is immediate and drops an unanswered question`() =
        runTest(dispatcher) {
            settings.archivedInboxRow.value = false
            val vm = viewModel()

            vm.setArchivedInboxRow(true)
            advanceUntilIdle()

            assertThat(settings.archivedInboxRow.value).isTrue()
            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
        }

    @Test
    fun `the swipe pickers offer Archive only while archiving is on`() {
        assertThat(SwipeAction.choices(archivingEnabled = true)).contains(SwipeAction.ARCHIVE)
        assertThat(SwipeAction.choices(archivingEnabled = false))
            .containsExactly(SwipeAction.NONE, SwipeAction.TOGGLE_READ, SwipeAction.DELETE)
            .inOrder()
        assertThat(SwipeAction.ARCHIVE.effective(archivingEnabled = false)).isEqualTo(SwipeAction.NONE)
        assertThat(SwipeAction.DELETE.effective(archivingEnabled = false)).isEqualTo(SwipeAction.DELETE)
    }
}
