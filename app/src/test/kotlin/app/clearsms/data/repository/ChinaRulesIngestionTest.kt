package app.clearsms.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.TransactionType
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
 * End to end through [MessageRepositoryImpl] with the bundled rules: a
 * Chinese bank message reaches Finance as a typed transaction, and Indian
 * money messages that once collided with China rules keep theirs. Every
 * sender, card tail and amount is invented.
 */
@RunWith(RobolectricTestRunner::class)
class ChinaRulesIngestionTest {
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

    @Test
    fun `a Chinese card spend becomes a debit transaction`() =
        runBlocking<Unit> {
            val m = repository.insertIncoming("95588", "您尾号1234卡12月03日支出(消费)128.00元，余额1,000.00元。", 1_796_000_000_000L)
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(128.0)
            assertThat(tx.accountNumber).isEqualTo("1234")
        }

    @Test
    fun `a Chinese account credit becomes a credit transaction`() =
        runBlocking<Unit> {
            repository.insertIncoming("95555", "您尾号1234的账户12月03日入账人民币5,000.00元。", 1_796_000_000_000L)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.CREDIT)
            assertThat(tx.amount).isEqualTo(5000.0)
        }

    @Test
    fun `Indian debits that quote 618 or 12306 keep their transactions`() =
        runBlocking<Unit> {
            val debit =
                repository.insertIncoming(
                    "UNKBNK",
                    "Rs.618.00 Dr. from A/c XX7788 on 11-11-26 to UPI demo@okbank. Avl Bal Rs 1,000.00",
                    1_796_000_000_000L,
                )
            val credit =
                repository.insertIncoming(
                    "UNKBNK",
                    "INR 12,306.00 is Cr. to your account no. XX7788 by NEFT. Bal INR 312306.00",
                    1_796_000_060_000L,
                )
            assertThat(debit.category).isEqualTo(Category.IMPORTANT)
            assertThat(credit.category).isEqualTo(Category.IMPORTANT)
            assertThat(db.transactionDao().getAll().map { it.amount }).containsExactly(618.0, 12306.0)
        }

    @Test
    fun `an Indian OTP that contains 12306 keeps its code`() =
        runBlocking<Unit> {
            val m = repository.insertIncoming("ICICIB", "412306 is your OTP to login. Do not share.", 1_796_000_000_000L)
            assertThat(m.category).isEqualTo(Category.OTP)
            assertThat(m.extractedOtp).isEqualTo("412306")
        }
}
