package app.clearsms.ui.settings

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.cash.turbine.test
import app.clearsms.data.backup.BackupManager
import app.clearsms.data.backup.RoomUserRuleStore
import app.clearsms.data.backup.SettingsBackupManager
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.prefs.SettingsRepositoryImpl
import app.clearsms.data.repository.ArchivingReconciler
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
import kotlinx.coroutines.flow.first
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
import java.io.File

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
            archivingAtUnarchive += settings.archivingEnabled.value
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

    private val json = Json { ignoreUnknownKeys = true }

    /** A real (empty) message backup and settings backup on disk, for the restore paths. */
    private suspend fun backupFile(
        settingsFile: Boolean,
        source: InMemoryPreferencesDataStore = InMemoryPreferencesDataStore(),
    ): Uri {
        val file = File.createTempFile(if (settingsFile) "settings" else "messages", ".json", context.cacheDir)
        file.outputStream().use { out ->
            if (settingsFile) {
                SettingsBackupManager(
                    source,
                    json,
                    appVersion = "test",
                    userRules = RoomUserRuleStore(db),
                    ruleImporter = RuleImporter(json),
                ).exportTo(out)
            } else {
                BackupManager(db, json).exportTo(out)
            }
        }
        return Uri.fromFile(file)
    }

    /**
     * The real view model over [repo] (the fake by default). [settingsStore]
     * is the DataStore its settings backup reads and writes; pass the one
     * behind a [SettingsRepositoryImpl] so a restored file really changes
     * the switch the view model reads.
     */
    private fun viewModel(
        repo: SettingsRepository = settings,
        settingsStore: InMemoryPreferencesDataStore = InMemoryPreferencesDataStore(),
    ): SettingsViewModel {
        val senderMuter = SenderMuter(repo)
        val vm =
            SettingsViewModel(
                context = context,
                settings = repo,
                uiPrefs = UiPrefs(InMemoryPreferencesDataStore()),
                messageRepository = messages,
                senderBlocker = SenderBlocker(repo, messages, senderMuter, InMemoryPreferencesDataStore(), scope),
                senderMuter = senderMuter,
                contactSuggestions = ContactSuggestions(context),
                backupManager = BackupManager(db, json),
                settingsBackupManager =
                    SettingsBackupManager(
                        settingsStore,
                        json,
                        appVersion = "test",
                        userRules = RoomUserRuleStore(db),
                        ruleImporter = RuleImporter(json),
                    ),
                workManager = WorkManager.getInstance(context),
                balanceVisibility = BalanceVisibility(),
                reminderAlarmScheduler = ReminderAlarmScheduler(context, db.reminderDao(), repo),
                archivingReconciler = ArchivingReconciler(repo, messages, scope),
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

            vm.setArchivingEnabled(false)
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isEqualTo(2)
            assertThat(settings.archivingEnabled.value).isTrue()
            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
            assertThat(messages.archived.value).hasSize(2)
        }

    @Test
    fun `cancel keeps archiving on and every conversation archived`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1))
            val vm = viewModel()
            vm.setArchivingEnabled(false)
            advanceUntilIdle()

            vm.dismissArchivingOff()
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(settings.archivingEnabled.value).isTrue()
            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
            assertThat(messages.archived.value).hasSize(1)
        }

    @Test
    fun `agree unarchives everything, then turns archiving off`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1), archived(2), archived(3))
            val vm = viewModel()
            vm.setArchivingEnabled(false)
            advanceUntilIdle()

            vm.confirmArchivingOff()
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(messages.archived.value).isEmpty()
            assertThat(settings.archivingEnabled.value).isFalse()
            // Unarchived while the switch was still on: OFF is stored last.
            assertThat(messages.archivingAtUnarchive).containsExactly(true)
        }

    @Test
    fun `a second agree does nothing more`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1))
            val vm = viewModel()
            vm.setArchivingEnabled(false)
            advanceUntilIdle()

            vm.confirmArchivingOff()
            vm.confirmArchivingOff()
            advanceUntilIdle()

            assertThat(messages.unarchiveAllCalls).isEqualTo(1)
        }

    @Test
    fun `turning off with nothing archived needs no question`() =
        runTest(dispatcher) {
            // An older message still flagged under an unarchived newest one.
            messages.strayArchivedFlags = true
            val vm = viewModel()

            vm.setArchivingEnabled(false)
            advanceUntilIdle()

            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(settings.archivingEnabled.value).isFalse()
            // The stray flag is cleared anyway, so no thread can hide later.
            assertThat(messages.unarchiveAllCalls).isEqualTo(1)
        }

    @Test
    fun `turning on is immediate and drops an unanswered question`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            val vm = viewModel()

            vm.setArchivingEnabled(true)
            advanceUntilIdle()

            assertThat(settings.archivingEnabled.value).isTrue()
            assertThat(vm.pendingArchivingOff.value).isNull()
            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
        }

    @Test
    fun `agreeing announces how many conversations went back to the inbox`() =
        runTest(dispatcher) {
            messages.archived.value = listOf(archived(1), archived(2))
            val vm = viewModel()
            vm.eventFlow.test {
                vm.setArchivingEnabled(false)
                advanceUntilIdle()
                vm.confirmArchivingOff()
                advanceUntilIdle()
                assertThat(awaitItem()).isEqualTo(SettingsEvent.ArchivingTurnedOff(2))
                expectNoEvents()
            }
        }

    @Test
    fun `a message restore while archiving is off brings archived conversations back to the inbox`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            val vm = viewModel()
            val uri = backupFile(settingsFile = false)
            // What the restore wrote back archived (the fake stands in for the table).
            messages.archived.value = listOf(archived(1))

            vm.eventFlow.test {
                vm.restoreFrom(uri)
                advanceUntilIdle()
                // The restore runs on Room's own executor: wait for its result.
                val done = awaitItem() as SettingsEvent.RestoreDone
                assertThat(done.unarchived).isEqualTo(1)
                cancelAndIgnoreRemainingEvents()
            }

            assertThat(messages.unarchiveAllCalls).isEqualTo(1)
            assertThat(messages.archived.value).isEmpty()
            assertThat(settings.archivingEnabled.value).isFalse()
        }

    @Test
    fun `a restore while archiving is on leaves the archive alone`() =
        runTest(dispatcher) {
            val vm = viewModel()
            messages.archived.value = listOf(archived(1))

            vm.eventFlow.test {
                vm.restoreFrom(backupFile(settingsFile = false))
                advanceUntilIdle()
                assertThat(awaitItem()).isInstanceOf(SettingsEvent.RestoreDone::class.java)
                vm.restoreSettingsFrom(backupFile(settingsFile = true))
                advanceUntilIdle()
                assertThat(awaitItem()).isInstanceOf(SettingsEvent.SettingsRestoreDone::class.java)
                cancelAndIgnoreRemainingEvents()
            }

            assertThat(messages.unarchiveAllCalls).isEqualTo(0)
            assertThat(messages.archived.value).hasSize(1)
        }

    @Test
    fun `a settings restore that leaves archiving off empties the archive`() =
        runTest(dispatcher) {
            settings.archivingEnabled.value = false
            val vm = viewModel()
            messages.archived.value = listOf(archived(1), archived(2))

            vm.eventFlow.test {
                vm.restoreSettingsFrom(backupFile(settingsFile = true))
                advanceUntilIdle()
                assertThat(awaitItem()).isInstanceOf(SettingsEvent.SettingsRestoreDone::class.java)
                cancelAndIgnoreRemainingEvents()
            }

            assertThat(messages.unarchiveAllCalls).isEqualTo(1)
            assertThat(messages.archived.value).isEmpty()
        }

    @Test
    fun `a settings file that turns archiving off empties the archive and says how many moved`() =
        runTest(dispatcher) {
            // A file written on a device with archiving off.
            val oldDevice = InMemoryPreferencesDataStore()
            SettingsRepositoryImpl(oldDevice).setArchivingEnabled(false)
            val uri = backupFile(settingsFile = true, source = oldDevice)
            // This device: archiving on, two conversations archived.
            val store = InMemoryPreferencesDataStore()
            val repo = SettingsRepositoryImpl(store)
            messages.archived.value = listOf(archived(1), archived(2))
            val vm = viewModel(repo = repo, settingsStore = store)

            vm.eventFlow.test {
                vm.restoreSettingsFrom(uri)
                advanceUntilIdle()
                // One snackbar carries both: the restore and how many moved.
                val done = awaitItem() as SettingsEvent.SettingsRestoreDone
                assertThat(done.unarchived).isEqualTo(2)
                expectNoEvents()
                cancelAndIgnoreRemainingEvents()
            }

            assertThat(repo.archivingEnabled.first()).isFalse()
            assertThat(messages.archived.value).isEmpty()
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
