package app.clearsms.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleDocument
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import app.clearsms.testing.InMemoryPreferencesDataStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The bundled Pakistan and Vietnam rules carry `regions`, so a message whose
 * sender shows India (a DLT header, or a `+91` number) no longer reaches
 * them. Before the tags, the body-only `vn-generic-otp-01` read any "OTP
 * ... : <digits>" as a code, so an Indian debit that warns about OTPs became
 * an OTP holding its balance, and a helpline number became a code.
 *
 * Runs the real bundled asset through [MessageRepositoryImpl] on both the
 * receive path and the full re-sort. Every message and value is invented.
 */
@RunWith(RobolectricTestRunner::class)
class RegionalRuleTaggingTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java).allowMainThreadQueries().build()
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, InMemoryPreferencesDataStore()),
                json = json,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val debitWarningOtp = "Rs.500.00 debited from A/c XX1234 on 03-12-26. Never share OTP/PIN. Avl Bal: 12000.00"
    private val helplineNotice = "Your Debit Card XX1234 is blocked as requested. Never share your OTP with anyone. Helpline: 18002586"

    private val categorizer =
        MessageCategorizer(ruleEngine = RuleEngine(), senderIdLookup = SenderIdLookup { null }, contactLookup = ContactLookup { false })

    private fun bundledRules() =
        json
            .decodeFromString(
                RuleDocument.serializer(),
                listOf(File("src/main/assets/default_rules.json"), File("app/src/main/assets/default_rules.json"))
                    .first { it.exists() }
                    .readText(),
            ).rules

    @Test
    fun `an Indian debit from a DLT header that warns about OTPs keeps its transaction`() =
        runBlocking<Unit> {
            val m = repository.insertIncoming("AX-UNKBNK-S", debitWarningOtp, 1_796_000_000_000L)
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            assertThat(m.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(m.extractedOtp).isNull()
            assertThat(db.transactionDao().getAll().map { it.amount }).containsExactly(500.0)
        }

    @Test
    fun `an Indian helpline number is not read as a code`() =
        runBlocking<Unit> {
            val m = repository.insertIncoming("VM-UNKBNK-S", helplineNotice, 1_796_000_000_000L)
            assertThat(m.category).isNotEqualTo(Category.OTP)
            assertThat(m.extractedOtp).isNull()
        }

    @Test
    fun `an Indian number's chat is not read as a code`() =
        runBlocking<Unit> {
            val m = repository.insertIncoming("+919800000000", "Bhai OTP aaya kya? Call me at: 1830", 1_796_000_000_000L)
            assertThat(m.category).isNotEqualTo(Category.OTP)
            assertThat(m.extractedOtp).isNull()
        }

    @Test
    fun `an Indian English OTP keeps its code`() =
        runBlocking<Unit> {
            val m = repository.insertIncoming("AX-UNKBNK-S", "Your OTP for login: 4821. Do not share.", 1_796_000_000_000L)
            assertThat(m.category).isEqualTo(Category.OTP)
            assertThat(m.extractedOtp).isEqualTo("4821")
        }

    @Test
    fun `the full re-sort gives the same answers`() =
        runBlocking<Unit> {
            repository.insertIncoming("AX-UNKBNK-S", debitWarningOtp, 1_796_000_000_000L)
            repository.insertIncoming("VM-UNKBNK-S", helplineNotice, 1_796_000_060_000L)
            repository.insertIncoming("AX-UNKBNK-S", "Your OTP for login: 4821. Do not share.", 1_796_000_120_000L)
            repository.recategorizeAll(null) { _, _ -> }
            val byBody = db.messageDao().getAll().associateBy { it.body }
            assertThat(byBody.getValue(debitWarningOtp).subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(byBody.getValue(helplineNotice).extractedOtp).isNull()
            assertThat(byBody.getValue("Your OTP for login: 4821. Do not share.").extractedOtp).isEqualTo("4821")
            assertThat(db.transactionDao().getAll().map { it.amount }).containsExactly(500.0)
        }

    /** The rule that answers is the country's own, not a generic rule that happens to read the same code. */
    @Test
    fun `Pakistani and Vietnamese senders still reach their own rules`() {
        val rules = bundledRules()
        val cases =
            listOf(
                Triple("MEEZAN", "Your OTP is 482913 for e-commerce purchase.", "meezan-ecommerce-otp-01"),
                Triple(
                    "8079",
                    "PKR 1,250.00 charged at DARAZ PK as internet purchase, from A/C XXXX1234 on 03-Dec-26.",
                    "meezan-card-purchase-01",
                ),
                Triple("HBL", "482913 is your OTP for HBL Mobile login. Do not share.", "hbl-otp-01"),
                Triple("BIDV", "Quy khach vui long nhap OTP 482913 de xac thuc giao dich.", "bidv-otp-01"),
                Triple("TPBank", "TK: xxxx1234 luc 03/12/26 10:11 PS:-150,000 VND SD: 1,000,000 VND ND: Thanh toan", "tpbank-debit-01"),
                Triple("+84901234567", "Ma xac thuc cua ban la: 482913", "vn-generic-otp-01"),
                Triple("Vietcombank", "Ma xac thuc cua ban la: 482913", "vn-generic-otp-01"),
            )
        for ((sender, body, ruleId) in cases) {
            assertThat(categorizer.categorize(sender, body, emptyList(), rules).matchedRuleId).isEqualTo(ruleId)
        }
    }

    /** A Pakistani number shows PK, so the Vietnamese rule is skipped and the generic rule reads the same code as before. */
    @Test
    fun `a Pakistani number's English OTP is read by the generic rule`() {
        val result = categorizer.categorize("+923001234567", "Your OTP for login: 4821. Do not share.", emptyList(), bundledRules())
        assertThat(result.matchedRuleId).isEqualTo("generic-otp-06")
        assertThat(result.extracted["otp_code"]).isEqualTo("4821")
    }

    /**
     * Accepted with the region gate (PR #215): a sender whose number names
     * another country is turned away from the Vietnamese rules, whatever
     * language the message is in. Pinned so the trade is visible.
     */
    @Test
    fun `a Vietnamese-worded OTP from another country's number no longer reaches the Vietnamese rules`() {
        val result = categorizer.categorize("+6591234567", "Ma xac thuc cua ban la: 482913", emptyList(), bundledRules())
        assertThat(result.matchedRuleId).isNull()
        assertThat(result.extracted["otp_code"]).isNull()
    }

    /** Pakistani and Vietnamese senders show no country, or their own, so their rules still run. */
    @Test
    fun `Pakistani and Vietnamese senders keep their rules`() =
        runBlocking<Unit> {
            val meezan = repository.insertIncoming("MEEZAN", "Your OTP is 482913 for e-commerce purchase.", 1_796_000_000_000L)
            assertThat(meezan.extractedOtp).isEqualTo("482913")
            val pkNumber =
                repository.insertIncoming(
                    "8079",
                    "PKR 1,250.00 charged at DARAZ PK as internet purchase, from A/C XXXX1234 on 03-Dec-26.",
                    1_796_000_060_000L,
                )
            assertThat(pkNumber.subCategory).isEqualTo(SubCategory.TRANSACTION)
            val bidv = repository.insertIncoming("BIDV", "Quy khach vui long nhap OTP 482913 de xac thuc giao dich.", 1_796_000_120_000L)
            assertThat(bidv.extractedOtp).isEqualTo("482913")
            val vnNumber = repository.insertIncoming("+84901234567", "Ma xac thuc cua ban la: 482913", 1_796_000_180_000L)
            assertThat(vnNumber.extractedOtp).isEqualTo("482913")
            val tpbank =
                repository.insertIncoming(
                    "TPBank",
                    "TK: xxxx1234 luc 03/12/26 10:11 PS:-150,000 VND SD: 1,000,000 VND ND: Thanh toan",
                    1_796_000_240_000L,
                )
            assertThat(tpbank.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(db.transactionDao().getAll().map { it.currency }).containsExactly("PKR", "VND")
        }
}
