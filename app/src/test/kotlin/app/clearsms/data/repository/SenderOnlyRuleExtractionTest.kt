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
                        senderIdLookup = SenderIdLookup { null },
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
            assertThat(entity.extractedDataJson).contains("\"bank\":\"Bank of Baroda\"")
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(78.0)
            assertThat(tx.accountNumber).isEqualTo("4421")
            assertThat(tx.bankName).isEqualTo("Bank of Baroda")
            assertThat(tx.merchantName).isEqualTo("shopkeeper.demo@ptys")
            assertThat(tx.balance).isEqualTo(1234.56)
        }

    @Test
    fun `adding the rule re-sorts existing debits without losing their finance rows`() =
        runBlocking {
            val before = repository.insertIncoming("TM-BOBSMS-S", bobUpiDebit, 1_000L)
            assertThat(
                db
                    .transactionDao()
                    .getAll()
                    .single()
                    .rawSmsId,
            ).isEqualTo(before.id)
            rules.addUserRule(SenderRule.definition("TM-BOBSMS-S", "important", id = "user_bob"))
            assertThat(repository.recategorizeSenderCore(SenderRule.senderCore("TM-BOBSMS-S"))).isEqualTo(1)
            val after = db.messageDao().getById(before.id)!!
            assertThat(after.category).isEqualTo(Category.IMPORTANT)
            assertThat(after.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(
                db
                    .transactionDao()
                    .getAll()
                    .single()
                    .amount,
            ).isEqualTo(78.0)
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
    fun `a bank with only generic rules keeps its transaction tag`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-DEMOBK", "important", id = "user_demo"))
            val entity =
                repository.insertIncoming(
                    "VM-DEMOBK",
                    "Rs.2,500.00 debited from A/c XX1234 on 12-07-26 to VPA shop@upi. Avl Bal Rs.10,000.00",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(
                db
                    .transactionDao()
                    .getAll()
                    .single()
                    .amount,
            ).isEqualTo(2500.0)
        }

    @Test
    fun `a body-matched brand cashback under always promotional is lifted with its finance row`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("AX-AMAZON", "promotional", id = "user_amazon"))
            val lifted =
                repository.insertIncoming(
                    "AX-AMAZON",
                    "Cashback of Rs 25.00 for NoRush Cashback added to your Amazon Pay balance. Total balance: Rs 90.0.",
                    1_000L,
                )
            assertThat(lifted.category).isEqualTo(Category.IMPORTANT)
            assertThat(lifted.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(
                db
                    .transactionDao()
                    .getAll()
                    .single()
                    .amount,
            ).isEqualTo(25.0)
        }

    @Test
    fun `a body-matched mandate under always important is a bank alert with no transaction`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-ICICIB", "important", id = "user_icici"))
            val mandate =
                repository.insertIncoming(
                    "VM-ICICIB",
                    "Mandate towards Netflix has been successfully created for Rs 649.00 via UPI on your ICICI Bank account.",
                    1_000L,
                )
            assertThat(mandate.category).isEqualTo(Category.IMPORTANT)
            assertThat(mandate.subCategory).isEqualTo(SubCategory.BANK_ALERT)
            assertThat(db.transactionDao().getAll()).isEmpty()
        }

    @Test
    fun `a higher scam verdict still vetoes the borrow`() =
        runBlocking {
            // generic-scam-02 (600) and hdfc-debit-info-01 (325) both match: the
            // scam verdict wins, so no transaction details are borrowed.
            rules.addUserRule(SenderRule.definition("VM-HDFCBK", "important", id = "user_hdfc"))
            val entity =
                repository.insertIncoming(
                    "VM-HDFCBK",
                    "Rs 5,000.00 debited from HDFC Bank A/c XX1234 on 12-07-26. Info: UPI-DEMO. " +
                        "Your KYC will expire today, update now at http://kyc-demo.example",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isNull()
        }

    @Test
    fun `a phone number filed as spam still gets the money lift`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("+919812345678", "spam", id = "user_num"))
            val entity = repository.insertIncoming("+919812345678", "Recharge of Rs 299 is successful for 9812345678.", 1_000L)
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.RECHARGE)
        }

    @Test
    fun `always personal on a phone number borrows nothing from generic rules`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("+919812345678", "personal", id = "user_friend"))
            val entity = repository.insertIncoming("+919812345678", "Recharge of Rs 299 is successful, thanks!", 1_000L)
            assertThat(entity.category).isEqualTo(Category.PERSONAL)
            assertThat(entity.subCategory).isNull()
            assertThat(db.reminderDao().getAll()).isEmpty()
        }

    @Test
    fun `a bank debit that carries an anchored otp stays in the user's category`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-ICICIB", "important", id = "user_icici"))
            val entity =
                repository.insertIncoming(
                    "VM-ICICIB",
                    "Refund of Rs 500.00 from DEMOSHOP has been credited to your ICICI Bank Credit Card XX1234. " +
                        "OTP is 482910 to view details.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isNull()
        }

    @Test
    fun `always spam still lifts a bank balance alert, and always promotional keeps a delivery`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-HDFCBK", "spam", id = "user_hdfc"))
            val balance =
                repository.insertIncoming("VM-HDFCBK", "Avl bal in A/c XX1234 is INR 5,000.00 as on 12-07-26.", 1_000L)
            assertThat(balance.category).isEqualTo(Category.IMPORTANT)
            assertThat(balance.subCategory).isEqualTo(SubCategory.BANK_ALERT)

            rules.addUserRule(SenderRule.definition("VM-SFXDEL", "promotional", id = "user_sfx"))
            val delivery =
                repository.insertIncoming("VM-SFXDEL", "Your order has been delivered by Shadowfax. Rate us!", 2_000L)
            assertThat(delivery.category).isEqualTo(Category.PROMOTIONAL)
            assertThat(delivery.subCategory).isNull()
        }

    @Test
    fun `a sender rule with a guard is applied as written`() =
        runBlocking {
            rules.addUserRule(
                RuleDefinition(
                    id = "user_guarded",
                    name = "BOB guarded",
                    priority = 1000,
                    match = RuleMatch(senderPattern = "(?i)BOBSMS", guardsNone = listOf("otp_mention")),
                    action = RuleAction(category = "personal"),
                ),
            )
            val entity = repository.insertIncoming("TM-BOBSMS-S", bobUpiDebit, 1_000L)
            assertThat(entity.category).isEqualTo(Category.PERSONAL)
            assertThat(entity.subCategory).isNull()
        }

    @Test
    fun `an otp from a ruled bank sender stays in the user's category`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-HDFCBK-S", "important", id = "user_hdfc"))
            val entity =
                repository.insertIncoming(
                    "VM-HDFCBK-S",
                    "OTP is 482910 for txn of INR 500.00 at DEMOSHOP on HDFC Bank card ending 1234. Do not share.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(db.transactionDao().getAll()).isEmpty()
        }

    @Test
    fun `always personal keeps a pin message personal, not otp`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("+919812345678", "personal", id = "user_friend"))
            val entity = repository.insertIncoming("+919812345678", "the gate pin is 1234, see you at 7", 1_000L)
            assertThat(entity.category).isEqualTo(Category.PERSONAL)
        }

    @Test
    fun `always promotional still lifts a recharge and a balance alert to important`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-VICARE", "promotional", id = "user_vi"))
            val recharge = repository.insertIncoming("VM-VICARE", "Recharge of Rs 299 is successful for 9812345678.", 1_000L)
            assertThat(recharge.category).isEqualTo(Category.IMPORTANT)
            assertThat(recharge.subCategory).isEqualTo(SubCategory.RECHARGE)
            assertThat(
                db
                    .transactionDao()
                    .getAll()
                    .single()
                    .amount,
            ).isEqualTo(299.0)

            rules.addUserRule(SenderRule.definition("VM-HDFCBK", "promotional", id = "user_hdfc"))
            val balance =
                repository.insertIncoming("VM-HDFCBK", "Avl bal in A/c XX1234 is INR 5,000.00 as on 12-07-26.", 2_000L)
            assertThat(balance.category).isEqualTo(Category.IMPORTANT)
            assertThat(balance.subCategory).isEqualTo(SubCategory.BANK_ALERT)
            assertThat(
                db
                    .accountDao()
                    .getAll()
                    .single { it.accountNumber == "1234" }
                    .lastKnownBalance,
            ).isEqualTo(5000.0)
        }

    @Test
    fun `offer and scam tags are never borrowed onto the user's category`() =
        runBlocking {
            rules.addUserRule(SenderRule.definition("VM-SBICRD", "important", id = "user_sbic"))
            val offer = repository.insertIncoming("VM-SBICRD", "Convert your big spends with Flexipay. Apply now.", 1_000L)
            assertThat(offer.category).isEqualTo(Category.IMPORTANT)
            assertThat(offer.subCategory).isNull()

            rules.addUserRule(SenderRule.definition("VM-JUNKCO", "spam", id = "user_junk"))
            val scam =
                repository.insertIncoming(
                    "VM-JUNKCO",
                    "Congratulations, you are the lucky draw winner! Claim your prize at bit.ly/demo-prize",
                    2_000L,
                )
            assertThat(scam.category).isEqualTo(Category.SPAM)
            assertThat(scam.subCategory).isNotEqualTo(SubCategory.SCAM)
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
