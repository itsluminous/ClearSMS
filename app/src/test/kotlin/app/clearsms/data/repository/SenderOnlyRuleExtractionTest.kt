package app.clearsms.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleAction
import app.clearsms.data.rules.RuleDefinition
import app.clearsms.data.rules.RuleEngine
import app.clearsms.data.rules.RuleExporter
import app.clearsms.data.rules.RuleImporter
import app.clearsms.data.rules.RuleMatch
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SenderInfo
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.model.TransactionType
import app.clearsms.domain.rules.SenderRule
import com.google.common.truth.Truth.assertThat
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
 * A user rule from "Always sort as..." names only a sender and a category.
 * User rules are evaluated before every bundled rule, so such a rule used to
 * end the search: the bank's bundled transaction rules never ran, and a
 * debit the bundled rules read perfectly well never reached Finance. The
 * sender-only rule now picks the category while the bundled rules still
 * supply the sub-category and the extracts.
 *
 * Every message is SYNTHETIC: VPAs, tails, references and balances are invented.
 */
@RunWith(RobolectricTestRunner::class)
class SenderOnlyRuleExtractionTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private lateinit var rules: RuleRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val loader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore)
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup =
                            SenderIdLookup { sender ->
                                if (sender.uppercase().contains("BOBSMS")) SenderInfo("BOBSMS", Category.IMPORTANT, null) else null
                            },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = loader,
                json = json,
            )
        rules = RuleRepositoryImpl(db.ruleDao(), loader, RuleImporter(json), RuleExporter(json), json)
    }

    @After
    fun tearDown() = db.close()

    private val bobUpiDebit =
        "Rs.78.00 Dr. from A/C XXXXXX4421 and Cr. to shopkeeper.demo@ptys. Ref:512345678901. " +
            "AvlBal:Rs1234.56(2026:11:11 10:28:46). Not you? Call 18005700/5000-BOB"

    private val hdfcDebit =
        "Sent Rs.500.00 From HDFC Bank A/C x1234 To SWIGGY On 12/07/26 Ref 519912345678 Not You? Call 18002586161"

    @Test
    fun `always important on a bank sender still records its upi debit`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("TM-BOBSMS-S", "important", id = "user_bob"))
            val entity = repository.insertIncoming("TM-BOBSMS-S", bobUpiDebit, 1_000L)
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(78.0)
            assertThat(tx.accountNumber).isEqualTo("4421")
            assertThat(tx.bankName).isEqualTo("Bank of Baroda")
            assertThat(tx.merchantName).isEqualTo("shopkeeper.demo@ptys")
            assertThat(tx.balance).isEqualTo(1234.56)
        }

    @Test
    fun `the sender rule still decides the category`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-HDFCBK-S", "personal", id = "user_hdfc"))
            val entity = repository.insertIncoming("VM-HDFCBK-S", hdfcDebit, 1_000L)
            assertThat(entity.category).isEqualTo(Category.PERSONAL)
            assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.amount).isEqualTo(500.0)
            assertThat(tx.accountNumber).isEqualTo("1234")
        }

    @Test
    fun `always promotional on a bank sender never hides its debit`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("TM-BOBSMS-S", "promotional", id = "user_bob"))
            val entity = repository.insertIncoming("TM-BOBSMS-S", bobUpiDebit, 1_000L)
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(
                db
                    .transactionDao()
                    .getAll()
                    .single()
                    .amount,
            ).isEqualTo(78.0)
        }

    @Test
    fun `a sender rule with no matching bundled rule falls back to the content sub-category`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-DEMOCO", "important", id = "user_demo"))
            val entity =
                repository.insertIncoming(
                    "VM-DEMOCO",
                    "Your exclusive weekend offer is live. Visit the store today.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isNull()
            assertThat(db.transactionDao().getAll()).isEmpty()
        }

    @Test
    fun `a user rule with its own body pattern or sub-category is applied as written`() =
        runBlocking {
            rules.addUserRule(
                RuleDefinition(
                    id = "user_bill",
                    name = "BOB as bill",
                    priority = 1000,
                    match = RuleMatch(senderPattern = "(?i)BOBSMS", bodyPattern = "(?i)Dr\\."),
                    action = RuleAction(category = "important", subCategory = "bill"),
                ),
            )
            val withBody = repository.insertIncoming("TM-BOBSMS-S", bobUpiDebit, 1_000L)
            assertThat(withBody.subCategory).isEqualTo(SubCategory.BILL)

            db.ruleDao().deleteById("user_bill")
            rules.addUserRule(
                RuleDefinition(
                    id = "user_alert",
                    name = "BOB as bank alert",
                    priority = 1000,
                    match = RuleMatch(senderPattern = "(?i)BOBSMS"),
                    action = RuleAction(category = "important", subCategory = "bank_alert"),
                ),
            )
            val withSub = repository.insertIncoming("TM-BOBSMS-S", bobUpiDebit.replace("78.00", "79.00"), 200_000_000L)
            assertThat(withSub.subCategory).isEqualTo(SubCategory.BANK_ALERT)
        }
}
