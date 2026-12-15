package app.clearsms.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import app.clearsms.ui.settings.CleanupAge
import app.clearsms.ui.settings.CleanupKind
import app.clearsms.ui.settings.MessageCleanupFilter
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Settings → "Clean up messages" end to end below the UI: the SQL pre-filter
 * (category, age, live, received), the Kotlin filter (sub-category, sender,
 * card ending), and the bin-aware delete through [UndoManager.deleteNow].
 * Every body is synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class MessageCleanupTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val deletedFromProvider = mutableListOf<List<Long>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val json = Json { ignoreUnknownKeys = true }
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopDataStore),
                json = json,
                systemSmsDeleter = { ids ->
                    deletedFromProvider += ids
                    ids.size
                },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun message(
        id: Long,
        body: String,
        timestamp: Long,
        category: Category = Category.IMPORTANT,
        subCategory: SubCategory? = SubCategory.TRANSACTION,
        sender: String = "DEMOBK",
        isOutgoing: Boolean = false,
    ) = MessageEntity(
        id = id,
        threadId = if (isOutgoing) 99 else sender.hashCode().toLong(),
        sender = "VM-$sender-S",
        normalizedSender = sender,
        body = body,
        timestamp = timestamp,
        category = category,
        subCategory = subCategory,
        systemSmsId = 1000 + id,
        isOutgoing = isOutgoing,
    )

    private suspend fun run(filter: MessageCleanupFilter): List<Long> =
        repository
            .cleanupCandidates(filter.categories, cutoffMs = 5_000)
            .filter { filter.matches(it.sender, it.normalizedSender, it.body, it.category, it.subCategory) }
            .map { it.id }

    @Test
    fun `candidates are live received messages in the categories, older than the cutoff, newest first`() =
        runBlocking<Unit> {
            db.messageDao().insertAll(
                listOf(
                    message(1, "old txn", timestamp = 1_000),
                    message(2, "newer txn", timestamp = 3_000),
                    message(3, "too new", timestamp = 9_000),
                    message(4, "promo", timestamp = 1_000, category = Category.PROMOTIONAL, subCategory = null),
                    message(5, "sent by me", timestamp = 1_000, isOutgoing = true),
                    message(6, "already binned", timestamp = 1_000),
                ),
            )
            repository.commitStagedDelete(repository.stageDeleteMessages(listOf(6L)), toBin = true)

            val ids = repository.cleanupCandidates(setOf(Category.IMPORTANT), cutoffMs = 5_000).map { it.id }

            assertThat(ids).containsExactly(2L, 1L).inOrder()
            assertThat(repository.cleanupCandidates(emptySet(), cutoffMs = Long.MAX_VALUE)).isEmpty()
        }

    @Test
    fun `a closed card is cleared out of a shared bank conversation without touching the active card`() =
        runBlocking<Unit> {
            db.messageDao().insertAll(
                listOf(
                    message(1, "Spent Rs.10 On DEMO Bank Card 1111 At SHOP", timestamp = 1_000, sender = "DEMOBK"),
                    message(2, "Rs.20 debited from A/c XX1111", timestamp = 2_000, sender = "DEMOBK", subCategory = SubCategory.BANK_ALERT),
                    message(3, "Spent Rs.30 On DEMO Bank Card 2222 At SHOP", timestamp = 1_500, sender = "DEMOBK"),
                    message(4, "Rs 1111 paid via card 3333", timestamp = 1_200, sender = "DEMOBK"),
                    message(5, "Spent Rs.40 On card 1111 At SHOP", timestamp = 1_000, sender = "OTHRBK"),
                    message(6, "Your FD XX1111 matured", timestamp = 1_000, sender = "DEMOBK", subCategory = SubCategory.FIXED_DEPOSIT),
                ),
            )
            val filter =
                MessageCleanupFilter(
                    kinds = setOf(CleanupKind.MONEY, CleanupKind.OTHER_IMPORTANT),
                    age = CleanupAge.ANY_AGE,
                    senderQuery = "demobk",
                    cardEnding = "1111",
                )

            assertThat(run(filter)).containsExactly(2L, 1L).inOrder()
        }

    @Test
    fun `confirmed cleanup goes to the recycle bin and can be restored`() =
        runBlocking<Unit> {
            db.messageDao().insertAll(
                listOf(
                    message(1, "promo one", timestamp = 1_000, category = Category.PROMOTIONAL, subCategory = SubCategory.OFFER),
                    message(2, "promo two", timestamp = 2_000, category = Category.PROMOTIONAL, subCategory = null),
                    message(3, "keep me", timestamp = 1_000),
                ),
            )
            val ids = run(MessageCleanupFilter(setOf(CleanupKind.PROMOTIONAL), CleanupAge.ANY_AGE))
            val undo = UndoManager(repository, scope, recycleBinEnabled = { true })

            undo.deleteNow(ids)

            assertThat(repository.observeBin().first().map { it.id }).containsExactly(1L, 2L)
            assertThat(deletedFromProvider.flatten()).containsExactly(1001L, 1002L)
            assertThat(run(MessageCleanupFilter(setOf(CleanupKind.PROMOTIONAL), CleanupAge.ANY_AGE))).isEmpty()

            repository.restoreFromBin(ids)
            assertThat(repository.observeBin().first()).isEmpty()
        }

    @Test
    fun `with the bin off the cleanup deletes outright`() =
        runBlocking<Unit> {
            db.messageDao().insertAll(listOf(message(1, "spam", timestamp = 1_000, category = Category.SPAM, subCategory = null)))
            val ids = run(MessageCleanupFilter(setOf(CleanupKind.SPAM), CleanupAge.ANY_AGE))

            UndoManager(repository, scope, recycleBinEnabled = { false }).deleteNow(ids)

            assertThat(db.messageDao().getAll()).isEmpty()
            assertThat(repository.observeBin().first()).isEmpty()
        }

    private object NoopDataStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }
}
