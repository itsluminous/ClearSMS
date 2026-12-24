package app.clearsms.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleAction
import app.clearsms.data.rules.RuleDefinition
import app.clearsms.data.rules.RuleEngine
import app.clearsms.data.rules.RuleMatch
import app.clearsms.data.rules.RuleSources
import app.clearsms.data.rules.toEntity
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

/**
 * End to end through [MessageRepositoryImpl]: a rule set written for one
 * country, scoped with `regions`, no longer misfiles another country's
 * messages on the receive path or the full re-sort.
 *
 * The foreign rules are a SYNTHETIC fixture shaped after the harmful rules
 * in the reviewed China contribution (a bare `618` promo, a bare `12306`
 * travel rule, an English OTP rule above the scam band). Without the gate
 * they move an Indian `Rs.618.00 Dr.` debit to Promotional with no
 * transaction, strip an OTP's code, and turn a KYC phishing SMS into an
 * OTP. Every message and value is invented.
 */
@RunWith(RobolectricTestRunner::class)
class RegionalRuleIsolationTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

    private fun scopedToChina(): List<RuleDefinition> =
        listOf(
            RuleDefinition(
                id = "fixture-cn-promo-618",
                priority = 320,
                match = RuleMatch(bodyPattern = "618", regions = listOf("CN")),
                action = RuleAction(category = "promotional", subCategory = "offer"),
            ),
            RuleDefinition(
                id = "fixture-cn-travel-12306",
                priority = 390,
                match = RuleMatch(bodyPattern = "12306", regions = listOf("CN")),
                action = RuleAction(category = "important", subCategory = "travel"),
            ),
            RuleDefinition(
                id = "fixture-cn-otp-en",
                priority = 646,
                match = RuleMatch(bodyPattern = "(?i)verification\\s+code\\s+is\\s+(\\d{4,8})", regions = listOf("CN")),
                action = RuleAction(category = "otp", subCategory = "otp", extract = mapOf("otp_code" to "$1")),
            ),
        )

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

    /** Community rows ride along with the builtins and survive the bundled reseed. */
    private suspend fun installForeignRules() {
        db.ruleDao().insertAll(scopedToChina().map { it.toEntity(json, RuleSources.COMMUNITY) })
    }

    @Test
    fun `an Indian debit from a DLT header keeps its transaction`() =
        runBlocking<Unit> {
            installForeignRules()
            val m =
                repository.insertIncoming(
                    "AX-UNKBNK-S",
                    "Rs.618.00 Dr. from A/c XX7788 on 11-11-26 to UPI demo@okbank. Avl Bal Rs 1,000.00",
                    1_796_000_000_000L,
                )
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            assertThat(m.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(db.transactionDao().getAll().map { it.amount }).containsExactly(618.0)
        }

    @Test
    fun `an Indian OTP keeps its code and phishing stays flagged`() =
        runBlocking<Unit> {
            installForeignRules()
            val otp = repository.insertIncoming("VM-ICICIB-S", "412306 is your OTP to login. Do not share.", 1_796_000_000_000L)
            assertThat(otp.category).isEqualTo(Category.OTP)
            assertThat(otp.extractedOtp).isEqualTo("412306")

            val phish =
                repository.insertIncoming(
                    "AX-RANDOM",
                    "Your verification code is 482913. Your bank account is blocked due to KYC, " +
                        "click http://bit.ly/kyc-update to verify now",
                    1_796_000_060_000L,
                )
            assertThat(phish.category).isEqualTo(Category.SPAM)
            assertThat(phish.subCategory).isEqualTo(SubCategory.SCAM)
        }

    @Test
    fun `the full re-sort respects the gate too`() =
        runBlocking<Unit> {
            val m =
                repository.insertIncoming(
                    "AX-UNKBNK-S",
                    "INR 12,306.00 is Cr. to your account no. XX7788 by NEFT. Bal INR 312306.00",
                    1_796_000_000_000L,
                )
            assertThat(m.subCategory).isEqualTo(SubCategory.TRANSACTION)
            installForeignRules()
            repository.recategorizeAll(null) { _, _ -> }
            val after = db.messageDao().getAll().single()
            assertThat(after.subCategory).isEqualTo(SubCategory.TRANSACTION)
            assertThat(db.transactionDao().getAll()).hasSize(1)
        }

    @Test
    fun `a scoped rule still serves its own country's senders`() =
        runBlocking<Unit> {
            installForeignRules()
            val m = repository.insertIncoming("+8613800000000", "618大促，满300减50", 1_796_000_000_000L)
            assertThat(m.category).isEqualTo(Category.PROMOTIONAL)
            val bare = repository.insertIncoming("1069000000", "618大促，满300减50", 1_796_000_060_000L)
            assertThat(bare.category).isEqualTo(Category.PROMOTIONAL)
        }
}
