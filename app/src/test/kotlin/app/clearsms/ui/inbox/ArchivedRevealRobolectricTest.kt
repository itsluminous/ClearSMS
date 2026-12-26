package app.clearsms.ui.inbox

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.res.Configuration
import android.view.accessibility.AccessibilityManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import app.clearsms.R
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.prefs.SettingsRepositoryImpl
import app.clearsms.data.repository.SenderBlocker
import app.clearsms.data.repository.SenderMuter
import app.clearsms.data.repository.UndoManager
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * Without the gesture (issue #184): while a screen reader, Switch Access or
 * a keyboard is in use the Archived row is always shown, as an ordinary
 * focusable item, because none of them can perform the pull.
 */
@RunWith(RobolectricTestRunner::class)
class AssistiveNavigationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager

    private fun active(
        touch: Boolean = false,
        ids: List<String> = emptyList(),
        spoken: Boolean = false,
        keyboard: Boolean = false,
        keyMode: Boolean = false,
    ) = AssistiveNavigation.isActive(touch, ids, spoken, keyboard, keyMode)

    @Test
    fun `touch-only use with no assistive service keeps the gesture`() {
        assertThat(active()).isFalse()
        // An unrelated accessibility service (an autofill helper, say) does not count.
        assertThat(active(ids = listOf("com.example.helper/.HelperService"))).isFalse()
    }

    @Test
    fun `a screen reader, Switch Access, Voice Access or a keyboard shows the row`() {
        assertThat(active(touch = true)).isTrue()
        assertThat(active(spoken = true)).isTrue()
        assertThat(active(ids = listOf("com.google.android.accessibility.switchaccess/.SwitchAccessService"))).isTrue()
        assertThat(active(ids = listOf("com.google.android.marvin.talkback/com.android.switchaccess.SwitchAccessService"))).isTrue()
        assertThat(active(ids = listOf("com.google.android.apps.accessibility.voiceaccess/.JustSpeakService"))).isTrue()
        assertThat(active(keyboard = true)).isTrue()
        assertThat(active(keyMode = true)).isTrue()
        // Any switch or scanning service that filters key events, whoever makes it.
        assertThat(AssistiveNavigation.isActive(false, listOf("com.vendor.switch/.Svc"), false, false, false, keyFilteringService = true))
            .isTrue()
    }

    @Test
    fun `a physical keyboard counts only while it is attached`() {
        val attached =
            Configuration().apply {
                keyboard = Configuration.KEYBOARD_QWERTY
                hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_NO
            }
        val hidden = Configuration(attached).apply { hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_YES }
        val none = Configuration().apply { keyboard = Configuration.KEYBOARD_NOKEYS }
        assertThat(AssistiveNavigation.hardKeyboardAttached(attached)).isTrue()
        assertThat(AssistiveNavigation.hardKeyboardAttached(hidden)).isFalse()
        assertThat(AssistiveNavigation.hardKeyboardAttached(none)).isFalse()
    }

    @Test
    fun `the manager's touch exploration and spoken feedback are read`() {
        assertThat(readAssistiveServices(manager)).isEqualTo(AssistiveServices())
        val shadow = shadowOf(manager)
        shadow.setEnabled(true)
        shadow.setTouchExplorationEnabled(true)
        shadow.setEnabledAccessibilityServiceList(
            listOf(AccessibilityServiceInfo().apply { feedbackType = AccessibilityServiceInfo.FEEDBACK_SPOKEN }),
        )
        val read = readAssistiveServices(manager)
        assertThat(read.touchExploration).isTrue()
        assertThat(read.spokenOrBraille).isTrue()
        assertThat(AssistiveNavigation.isActive(read.touchExploration, read.ids, read.spokenOrBraille, false, false)).isTrue()
    }
}

/**
 * The inbox state behind the Archived row: present whenever archiving is
 * on - with a count and names while something is archived, empty while
 * nothing is; absent - so no row and no pull - when archiving is off.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class InboxArchivedRowStateTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var context: Context
    private lateinit var db: ClearSmsDatabase
    private val fixture = ViewModelDatabaseFixture()
    private lateinit var repository: FakeMessageRepository
    private lateinit var settings: FakeSettingsRepository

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
        repository = FakeMessageRepository()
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

    private fun archived(
        id: Long,
        sender: String,
    ) = MessageEntity(
        id = id,
        threadId = id,
        sender = sender,
        normalizedSender = sender,
        body = "synthetic archived body $id",
        timestamp = 1_000 * id,
        category = Category.PROMOTIONAL,
        isRead = true,
        isArchived = true,
    )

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

    @Test
    fun `with archived conversations and the switch on the row carries the count and names`() =
        runTest(dispatcher) {
            repository.archived.value = listOf(archived(3, "AIRTEL"), archived(2, "MYNTRA"), archived(1, "ZOMATO"), archived(0, "JIO"))
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val row = vm.uiState.value.archivedRow
            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(row).isNotNull()
            assertThat(row!!.count).isEqualTo(4)
            assertThat(row.newestNames).hasSize(ArchivedRowSummary.NAMES_SHOWN)
            assertThat(row.moreCount).isEqualTo(1)
        }

    @Test
    fun `with every conversation archived the row still exists`() =
        runTest(dispatcher) {
            repository.inbox.value = emptyList()
            repository.archived.value = listOf(archived(2, "MYNTRA"), archived(1, "ZOMATO"))
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // The screen keeps the list (and the row) whenever this is non-null.
            assertThat(
                vm.uiState.value.archivedRow
                    ?.count,
            ).isEqualTo(2)
        }

    @Test
    fun `with nothing archived the row still exists, empty`() =
        runTest(dispatcher) {
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(vm.uiState.value.archivedRow).isEqualTo(ArchivedRowSummary.EMPTY)

            // Archiving something fills the row in; unarchiving it all empties it again.
            repository.archived.value = listOf(archived(1, "ZOMATO"))
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.archivedRow
                    ?.count,
            ).isEqualTo(1)
            repository.archived.value = emptyList()
            advanceUntilIdle()
            assertThat(vm.uiState.value.archivedRow).isEqualTo(ArchivedRowSummary.EMPTY)
        }

    @Test
    fun `with the Settings switch off the inbox has no row even when things are archived`() =
        runTest(dispatcher) {
            repository.archived.value = listOf(archived(1, "ZOMATO"))
            settings.archivedInboxRow.value = false
            val vm = viewModel()
            backgroundScope.launch { vm.uiState.collect {} }
            advanceUntilIdle()

            assertThat(vm.uiState.value.archivedRow).isNull()

            settings.archivedInboxRow.value = true
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.archivedRow
                    ?.count,
            ).isEqualTo(1)
        }
}

/**
 * Source contracts for the parts a unit test cannot drive without a UI test
 * harness: where the reveal sits in the nested-scroll chain, that the row
 * is not a swipeable conversation, the title's "Show archived" action, the
 * Settings switch, and that no pull-to-refresh came back.
 */
class ArchivedRevealContractTest {
    private fun source(path: String) = File("src/main/kotlin/app/clearsms/$path").readText()

    @Test
    fun `the reveal connection wraps the app bar's, so it sees pre-scroll first and post-scroll last`() {
        val screen = source("ui/inbox/InboxScreen.kt")
        val reveal = screen.indexOf(".nestedScroll(revealConnection)")
        val bar = screen.indexOf(".nestedScroll(scrollBehavior.nestedScrollConnection)")
        assertThat(reveal).isGreaterThan(0)
        assertThat(bar).isGreaterThan(reveal)
    }

    @Test
    fun `the row sits between the pills and the conversations, always emitted, and never swipes`() {
        val screen = source("ui/inbox/InboxScreen.kt")
        val pills = screen.indexOf("item(key = \"filters\")")
        val row = screen.indexOf("item(key = ARCHIVED_ROW_KEY")
        val conversations = screen.indexOf("SwipeableMessageItem(")
        assertThat(pills).isGreaterThan(0)
        assertThat(row).isGreaterThan(pills)
        assertThat(conversations).isGreaterThan(row)
        val rowSource = source("ui/inbox/ArchivedReveal.kt")
        assertThat(rowSource).doesNotContain("SwipeableMessageItem")
        assertThat(rowSource).contains("clickable(enabled = enabled, role = Role.Button, onClick = onClick)")
    }

    @Test
    fun `the title offers Show archived, and only the inbox passes extra actions`() {
        val screen = source("ui/inbox/InboxScreen.kt")
        assertThat(screen).contains("stringResource(R.string.action_show_archived)")
        // An empty inbox with an archive keeps the list, so the row and the pull stay.
        assertThat(screen).contains("emptyLoaded && state.filter == InboxFilterState() && state.archivedRow?.isEmpty != false")
        assertThat(screen).contains("accessibilityActions =")
        assertThat(source("ui/finance/FinanceScreen.kt")).doesNotContain("accessibilityActions")
        assertThat(source("ui/alerts/AlertsScreen.kt")).doesNotContain("accessibilityActions")
        assertThat(R.string.action_show_archived).isNotEqualTo(0)
    }

    @Test
    fun `Settings carries the switch on the Archived messages row`() {
        val settings = source("ui/settings/SettingsScreen.kt")
        val archived = settings.substringAfter("SettingsItem.ARCHIVED -> {").substringBefore("SettingsItem.RECYCLE_BIN ->")
        assertThat(archived).contains("NavigableToggleRow(")
        assertThat(archived).contains("checked = state.archivedInboxRow")
        assertThat(archived).contains("onClick = onArchived")
        assertThat(archived).contains("onToggle = viewModel::setArchivedInboxRow")
    }

    @Test
    fun `the pull never refreshes or re-sorts`() {
        val screen = source("ui/inbox/InboxScreen.kt")
        assertThat(screen).doesNotContain("PullToRefresh")
        assertThat(screen).doesNotContain("pullToRefresh")
        assertThat(screen.lowercase()).doesNotContain("recategorize(")
        assertThat(source("ui/inbox/ArchivedReveal.kt").lowercase()).doesNotContain("recategoriz")
    }
}
