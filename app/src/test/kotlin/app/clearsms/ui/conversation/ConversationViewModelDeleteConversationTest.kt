package app.clearsms.ui.conversation

import android.content.Context
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageDao
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.repository.SenderMuter
import app.clearsms.data.repository.UndoManager
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.mms.AttachmentStore
import app.clearsms.mms.FakeCarrierMmsLimits
import app.clearsms.mms.MmsCapability
import app.clearsms.mms.MmsDownloader
import app.clearsms.mms.MmsGateway
import app.clearsms.mms.MmsInbound
import app.clearsms.mms.MmsRadioConditionsProbe
import app.clearsms.mms.MmsSender
import app.clearsms.mms.OutgoingAttachmentStager
import app.clearsms.notification.IncomingMessageRouter
import app.clearsms.notification.MessageNotifier
import app.clearsms.notification.MutedSenderGate
import app.clearsms.notification.NotificationSectionGate
import app.clearsms.notification.NotificationSenderResolver
import app.clearsms.notification.OtpNotifier
import app.clearsms.notification.SenderIconFactory
import app.clearsms.notification.TransactionNotifier
import app.clearsms.sms.ContactsSource
import app.clearsms.sms.OutgoingSendDispatcher
import app.clearsms.sms.SimChoiceStore
import app.clearsms.sms.SimInfo
import app.clearsms.sms.SmsSender
import app.clearsms.sms.SubscriptionSource
import app.clearsms.sms.TelephonyWriter
import app.clearsms.testing.FakeMessageRepository
import app.clearsms.testing.FakeSettingsRepository
import app.clearsms.testing.FakeSmsGateway
import app.clearsms.testing.ViewModelDatabaseFixture
import app.clearsms.ui.common.ComposerHandOffs
import app.clearsms.ui.common.ScheduleTipGate
import app.clearsms.ui.common.UiPrefs
import app.clearsms.ui.common.UndoNotices
import app.clearsms.ui.common.UndoUiEvent
import app.clearsms.work.MessageScheduler
import app.clearsms.work.ScheduledSendAlarms
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * The conversation overflow's "Delete conversation" (issue #184): it must
 * do exactly what the inbox's delete does - stage the whole thread through
 * the shared [UndoManager] (so the recycle-bin setting picks bin or delete
 * forever at commit, and Undo reverts it) - and hand the Undo snackbar to
 * the inbox through [UndoNotices] before telling the screen to close.
 * Fixtures are synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class ConversationViewModelDeleteConversationTest {
    private lateinit var context: Context
    private lateinit var db: ClearSmsDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var dao: MessageDao
    private lateinit var repository: RecordingRepository
    private val settings = FakeSettingsRepository()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    /** Records what the delete path asks the repository to do. */
    private class RecordingRepository : FakeMessageRepository() {
        val stagedThreads = mutableListOf<List<Long>>()
        val commits = mutableListOf<Pair<List<Long>, Boolean>>()
        val undone = mutableListOf<List<Long>>()

        /** When set, staging waits on it, so a second tap lands mid-stage. */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun firstInThread(threadId: Long): MessageEntity? =
            MessageEntity(
                id = 1L,
                threadId = threadId,
                sender = "+15550001234",
                normalizedSender = "5550001234",
                body = "hi",
                timestamp = 1L,
                isRead = true,
                category = Category.PERSONAL,
            )

        override suspend fun stageDeleteThreads(threadIds: List<Long>): List<Long> {
            stagedThreads += threadIds
            gate?.await()
            return THREAD_MESSAGES
        }

        override suspend fun commitStagedDelete(
            ids: List<Long>,
            toBin: Boolean,
        ) {
            commits += ids to toBin
        }

        override suspend fun undoStagedDelete(ids: List<Long>) {
            undone += ids
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            fixture
                .onDatabase(Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java))
                .allowMainThreadQueries()
                .build()
        dao = db.messageDao()
        repository = RecordingRepository()
    }

    @After
    fun tearDown() {
        scope.cancel()
        fixture.close(db)
    }

    /** Polls [condition], draining the main looper. */
    private suspend fun awaitUntil(
        timeoutMs: Long = 5_000,
        condition: suspend () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.currentTimeMillis() < deadline) { "condition not met within ${timeoutMs}ms" }
            delay(10)
        }
    }

    private fun undoManager(
        recycleBin: Boolean,
        windowMs: Long = UndoManager.UNDO_WINDOW_MS,
    ) = UndoManager(repository, scope, { recycleBin }, undoWindowMs = windowMs)

    private class FakeSubscriptionSource : SubscriptionSource {
        override fun activeSims(): List<SimInfo> = emptyList()

        override fun defaultSmsSubscriptionId(): Int? = null

        override fun defaultDataSubscriptionId(): Int? = null
    }

    private class FakeMmsGateway : MmsGateway {
        override fun sendMultimediaMessage(
            messageId: Long,
            subscriptionId: Int?,
            pduFile: File,
            sentIntent: android.app.PendingIntent,
        ) = Unit
    }

    private fun viewModel(
        undoManager: UndoManager,
        notices: UndoNotices,
    ): ConversationViewModel {
        val uiPrefs =
            UiPrefs(
                PreferenceDataStoreFactory.create {
                    File.createTempFile("ui_settings", ".preferences_pb")
                },
            )
        val smsSender =
            SmsSender(context, dao, TelephonyWriter(context), uiPrefs, Dispatchers.Unconfined, FakeSmsGateway())
        val mmsSender =
            MmsSender(
                context,
                dao,
                db.attachmentDao(),
                AttachmentStore(context),
                OutgoingAttachmentStager(context, FakeCarrierMmsLimits()),
                FakeMmsGateway(),
                MmsRadioConditionsProbe(context, FakeSubscriptionSource()),
                FakeCarrierMmsLimits(),
                Dispatchers.Unconfined,
            )
        val json = Json { ignoreUnknownKeys = true }
        val resolver = NotificationSenderResolver(context, ContactsSource(context), SenderIdLookup { null })
        val iconFactory = SenderIconFactory(context)
        val router =
            IncomingMessageRouter(
                context,
                FakeSettingsRepository(),
                OtpNotifier(
                    context,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
                MessageNotifier(
                    context,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
                TransactionNotifier(
                    context,
                    json,
                    resolver,
                    iconFactory,
                    NotificationSectionGate(FakeSettingsRepository()),
                    MutedSenderGate(FakeSettingsRepository()),
                ),
                MutedSenderGate(FakeSettingsRepository()),
                CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            )
        val mmsInbound =
            MmsInbound(
                repository,
                object : MmsDownloader {
                    override fun download(
                        messageId: Long,
                        contentLocation: String,
                        attempt: Int,
                        subscriptionId: Int?,
                    ) = Unit
                },
                AttachmentStore(context),
                router,
            )
        val scheduler = MessageScheduler(dao, smsSender, ScheduledSendAlarms(context), uiPrefs, Dispatchers.Unconfined)
        val vm =
            ConversationViewModel(
                savedStateHandle = SavedStateHandle(mapOf("threadId" to THREAD_ID)),
                messageRepository = repository,
                undoManager = undoManager,
                undoNotices = notices,
                senderIdLookup = SenderIdLookup { null },
                contactsSource = ContactsSource(context),
                smsSender = smsSender,
                mmsSender = mmsSender,
                attachmentStager = OutgoingAttachmentStager(context, FakeCarrierMmsLimits()),
                sentMessageWatcher = SentMessageWatcher(dao, Dispatchers.Unconfined),
                subscriptionSource = FakeSubscriptionSource(),
                simChoiceStore =
                    SimChoiceStore(
                        PreferenceDataStoreFactory.create {
                            File.createTempFile("sim_choice", ".preferences_pb")
                        },
                    ),
                mmsCapability = MmsCapability(context),
                messageScheduler = scheduler,
                sendDispatcher = OutgoingSendDispatcher(settings, scheduler, smsSender, mmsSender, dao),
                composerHandOffs = ComposerHandOffs(),
                scheduleTipGate = ScheduleTipGate(FakeSettingsRepository()),
                attachmentDao = db.attachmentDao(),
                mmsInbound = mmsInbound,
                settings = settings,
                senderMuter = SenderMuter(settings),
                json = json,
                appContext = context,
                applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                ioDispatcher = Dispatchers.Unconfined,
            )
        return fixture.own(vm)
    }

    @Test
    fun `delete conversation stages the open thread, hands the undo to the inbox and closes`() =
        runBlocking<Unit> {
            val notices = UndoNotices()
            val vm = viewModel(undoManager(recycleBin = true), notices)

            vm.deleteConversation()

            withTimeout(5_000) { vm.conversationDeleted.first() }
            assertThat(repository.stagedThreads).containsExactly(listOf(THREAD_ID))
            assertThat(withTimeout(5_000) { notices.events.first() }.event).isEqualTo(UndoUiEvent.Deleted(1))
            // Staged, not committed: the undo window is still open.
            assertThat(repository.commits).isEmpty()
        }

    @Test
    fun `a second tap while the first delete is still staging stages nothing more`() =
        runBlocking<Unit> {
            val gate = CompletableDeferred<Unit>()
            repository.gate = gate
            val vm = viewModel(undoManager(recycleBin = true), UndoNotices())

            vm.deleteConversation()
            // The first stage is suspended inside the repository right now.
            assertThat(repository.stagedThreads).hasSize(1)
            vm.deleteConversation()
            gate.complete(Unit)

            withTimeout(5_000) { vm.conversationDeleted.first() }
            assertThat(repository.stagedThreads).containsExactly(listOf(THREAD_ID))
        }

    @Test
    fun `with the recycle bin on the conversation commits to the bin`() =
        runBlocking<Unit> {
            val vm = viewModel(undoManager(recycleBin = true, windowMs = 20), UndoNotices())

            vm.deleteConversation()

            awaitUntil { repository.commits.isNotEmpty() }
            assertThat(repository.commits).containsExactly(THREAD_MESSAGES to true)
        }

    @Test
    fun `with the recycle bin off the conversation is deleted forever`() =
        runBlocking<Unit> {
            val vm = viewModel(undoManager(recycleBin = false, windowMs = 20), UndoNotices())

            vm.deleteConversation()

            awaitUntil { repository.commits.isNotEmpty() }
            assertThat(repository.commits).containsExactly(THREAD_MESSAGES to false)
        }

    @Test
    fun `undo inside the window restores the conversation and nothing commits`() =
        runBlocking<Unit> {
            val manager = undoManager(recycleBin = true)
            val vm = viewModel(manager, UndoNotices())

            vm.deleteConversation()
            withTimeout(5_000) { vm.conversationDeleted.first() }
            // The inbox's Undo: InboxViewModel.undo() calls this same manager.
            manager.undo()

            assertThat(repository.undone).containsExactly(THREAD_MESSAGES)
            manager.commitPending()
            assertThat(repository.commits).isEmpty()
        }

    companion object {
        const val THREAD_ID = 7L
        val THREAD_MESSAGES = listOf(11L, 12L)
    }
}
