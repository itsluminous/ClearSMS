package app.clearsms.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SenderInfo
import app.clearsms.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End to end through [MessageRepositoryImpl.insertIncoming] with the bundled
 * rules loaded on first ingest: offer amounts and airtime advances never become finance rows, and a
 * real money movement keeps its row even when its sender is filed as
 * promotional and its body carries marketing words ("eligible", "valid
 * till", "toll-free", "scratch card"). Many wallets, card issuers and
 * telcos are promotional in the sender directory, so for them invariant 2
 * (a parsed transaction lifts the message out of Promotional) is the only
 * thing keeping a real spend out of the Promotional tab. The directory here
 * is a fake carrying the bundled directory's category for each header,
 * because tests must not open the real store.
 */
@RunWith(RobolectricTestRunner::class)
class PromoOfferIngestionTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl

    private val promotionalSenders = setOf("PHONPE", "SBICRD", "JIOPAY", "AIRTEL", "KREDTB")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val json = Json { ignoreUnknownKeys = true }
        val directory =
            SenderIdLookup { raw ->
                val key =
                    raw
                        .uppercase()
                        .removePrefix("VM-")
                        .removePrefix("AD-")
                        .removePrefix("JM-")
                if (key in promotionalSenders) SenderInfo(key, Category.PROMOTIONAL, null) else null
            }
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = directory,
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopDataStore),
                json = json,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `offer amounts and airtime advances never become finance rows`() =
        runBlocking {
            val offers =
                listOf(
                    "VM-EXPIZZ" to
                        "Weekend offer at Example Pizza! Buy 2 Large Pizzas and get 1 FREE or Rs2000 OFF. " +
                        "Purchased pizza should be from the same range. StopAd? SMS NO EXAMPLE to 7000000000",
                    "VM-PHONPE" to
                        "Get a 10% Cashback on your 2nd utility bill paid over Rs 500/- between 5PM and 7PM today. " +
                        "StopAd? SMS NO ExamplePay to 7000000000",
                    "VM-EXTELC" to
                        "Dear customer, you have received an Auto Loan of Rs. 100/-. The processing fee of Rs.2/- " +
                        "will not be charged if you reload within next 24 hours.",
                    "VM-EXTELC" to "Dear customer, You have received Rs. 100/- Bonus.",
                    "VM-EXTELC" to "Talktime loan of Rs.10 credited to your account. Rs.12 will be deducted on next recharge.",
                    "VM-SBICRD" to
                        "Get 5% cashback on purchase above Rs.5,000 with your Example Bank Credit Card XX1234. " +
                        "Offer valid till 31-Oct. T&C apply.",
                )
            offers.forEach { (sender, body) ->
                val message = repository.insertIncoming(sender, body, 1_000L)
                assertWithMessage(body.take(60)).that(message.category).isNotEqualTo(Category.IMPORTANT)
            }
            assertThat(db.transactionDao().getAll()).isEmpty()
        }

    @Test
    fun `real movements from promotional senders keep their row and leave Promotional`() =
        runBlocking {
            val movements =
                listOf(
                    Triple(
                        "VM-SBICRD",
                        "Rs.2,499.00 spent on your SBI Credit Card ending with 1234 at EXAMPLE STORE on 12/12/26. " +
                            "You are eligible to convert this to EMI.",
                        2499.0 to TransactionType.DEBIT,
                    ),
                    Triple(
                        "JM-JIOPAY",
                        "You have paid Rs.299.00 for recharge of 98XXXXXX01. Plan valid till 10-Jan-27.",
                        299.0 to TransactionType.DEBIT,
                    ),
                    Triple(
                        "VM-KREDTB",
                        "Congratulations! You have received a loan of Rs.10,000 in your bank account.",
                        10_000.0 to TransactionType.CREDIT,
                    ),
                    Triple(
                        "VM-PHONPE",
                        "Sent Rs.500 to Example Name from your PhonePe wallet. Txn ID T1234. You won a scratch card!",
                        500.0 to TransactionType.DEBIT,
                    ),
                    Triple(
                        "VM-EXTELC",
                        "Recharge of Rs 299 is successful for 9812345678. Talktime loan of Rs 10 recovered.",
                        299.0 to TransactionType.DEBIT,
                    ),
                    Triple(
                        "AD-AIRTEL",
                        "Recharge successful! Rs.299 paid for your Airtel prepaid. Enjoy unlimited calls and " +
                            "1.5GB/day, valid for 28 days.",
                        299.0 to TransactionType.DEBIT,
                    ),
                )
            movements.forEach { (sender, body, expected) ->
                db.clearAllTables()
                val message = repository.insertIncoming(sender, body, 1_000L)
                assertWithMessage(body.take(60)).that(message.category).isEqualTo(Category.IMPORTANT)
                val tx = db.transactionDao().getAll().single()
                assertWithMessage(body.take(60)).that(tx.amount).isEqualTo(expected.first)
                assertWithMessage(body.take(60)).that(tx.type).isEqualTo(expected.second)
            }
        }

    @Test
    fun `an airtime advance a bundled rule tags keeps no signed amount`() =
        runBlocking {
            val message =
                repository.insertIncoming(
                    "VM-EXTELC",
                    "Talktime loan of Rs.10 credited to your account 9812345678. Rs.12 will be deducted on next recharge.",
                    1_000L,
                )
            assertThat(db.transactionDao().getAll()).isEmpty()
            assertThat(message.extractedDataJson.orEmpty()).doesNotContain("\"amount\"")
            assertThat(message.extractedDataJson.orEmpty()).doesNotContain("\"type\"")
        }

    @Test
    fun `the post-update re-sort keeps a real spend with marketing words and its note`() =
        runBlocking {
            repository.insertIncoming(
                "VM-SBICRD",
                "Rs.2,499.00 spent on your SBI Credit Card ending with 1234 at EXAMPLE STORE on 12/12/26. " +
                    "You are eligible to convert this to EMI.",
                1_000L,
            )
            val derived = db.transactionDao().getAll().single()
            db.transactionDao().setNote(derived.id, "new phone")

            repository.recategorizeAll { _, _ -> }

            val refreshed = db.transactionDao().getAll().single()
            assertThat(refreshed.amount).isEqualTo(2499.0)
            assertThat(refreshed.note).isEqualTo("new phone")
        }

    private object NoopDataStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }
}
