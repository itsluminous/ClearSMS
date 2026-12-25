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
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.model.TransactionType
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
 * Vi messages from its numeric 6111xx short codes, ingested over the REAL
 * bundled rules. The Vi rules read these senders, but the Vi promo rule must
 * not: its body fires on "unlimited calls" alone, which Vi's own payment and
 * refund confirmations quote, and it would file them as Promotional (or tag a
 * debit "Offer", which drops its transaction notification). The Vi expiry and
 * data-balance rules stand down when the body carries an actual code, but
 * keep matching their own notices that only warn about OTPs. Message text
 * is SYNTHETIC.
 */
@RunWith(RobolectricTestRunner::class)
class ViShortCodeIngestionTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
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
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore),
                json = json,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a recharge confirmation from a 6111xx shortcode is a Vi recharge debit`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "611123",
                    "Recharge of Rs 299 is successful for 98XXXXXX12. Enjoy 1.5GB/day and Unlimited calls.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.RECHARGE)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(299.0)
            assertThat(tx.merchantName).isEqualTo("Vi")
        }

    @Test
    fun `a failed recharge refund notice from a 6111xx shortcode is never promotional`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "611123",
                    "Your recharge of Rs 299 failed. Amount of Rs 299 will be refunded in 5-7 days. " +
                        "Unlimited calls not activated.",
                    1_000L,
                )
            assertThat(entity.category).isNotEqualTo(Category.PROMOTIONAL)
            assertThat(entity.category).isNotEqualTo(Category.SPAM)
            assertThat(entity.subCategory).isNotEqualTo(SubCategory.OFFER)
            // A refund that is only promised has not moved any money yet.
            assertThat(db.transactionDao().getAll()).isEmpty()
        }

    @Test
    fun `a debit quoting unlimited calls from a 6111xx shortcode keeps its transaction tag and row`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "611123",
                    "Rs 299 debited from your account for Vi recharge of 98XXXXXX12. Unlimited calls activated. " +
                        "Ref 123456789012.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(299.0)
        }

    @Test
    fun `an OTP inside a plan expiry notice from a 6111xx shortcode is still an OTP`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "611123",
                    "Your plan is expiring today. Use OTP 482913 to login to Vi App and recharge.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.OTP)
            assertThat(entity.extractedOtp).isEqualTo("482913")
        }

    @Test
    fun `an OTP inside a data balance notice from a 6111xx shortcode is still an OTP`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "611123",
                    "Data balance 500MB left today. Use OTP 482913 to login to Vi App and add a data pack.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.OTP)
            assertThat(entity.extractedOtp).isEqualTo("482913")
        }

    @Test
    fun `codes in any anchored shape inside Vi expiry or data notices stay OTPs`() =
        runBlocking {
            val bodies =
                listOf(
                    "482913 is your One Time Password (OTP) for Vi App login. Your plan is expiring today, recharge now.",
                    "OTP for Vi App login is 482913. Data balance 500MB left today.",
                    "Your OTP for Vi login: 482913. Validity expires in 10 minutes.",
                    "Use 482913 as OTP to login to Vi App. Your plan is expiring today.",
                    "Your plan is expiring today. Your Vi App login code is 482913.",
                    "482913 is your one-time password for Vi App. Your pack has expired.",
                    "Enter 482913 to login to Vi App. Your plan expires today.",
                )
            for (sender in listOf("611123", "VM-VICARE-S")) {
                for (body in bodies) {
                    val entity = repository.insertIncoming(sender, body, 1_000L)
                    assertThat(entity.category).isEqualTo(Category.OTP)
                    assertThat(entity.extractedOtp).isEqualTo("482913")
                }
            }
        }

    @Test
    fun `a 6111xx plan expiry notice that only warns about OTPs stays a recharge reminder`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "611123",
                    "Your Vi plan has expired. Recharge now to continue services. Vi never asks for your OTP.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.RECHARGE)
        }

    @Test
    fun `a VICARE plan expiry notice with a code is an OTP`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "VM-VICARE-S",
                    "Your plan is expiring today. Use OTP 482913 to login to Vi App and recharge.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.OTP)
            assertThat(entity.extractedOtp).isEqualTo("482913")
        }

    @Test
    fun `a VICARE plan expiry notice that only warns about OTPs stays a recharge reminder`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "VM-VICARE-S",
                    "Your Vi plan has expired. Recharge now to continue services. Vi never asks for your OTP.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.RECHARGE)
        }

    @Test
    fun `a VICARE data balance notice that only warns about OTPs stays a recharge alert`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "VM-VICARE-S",
                    "Data left: 150 MB of your daily quota. Recharge now & get unlimited data. " +
                        "Do not share OTP with anyone.",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.RECHARGE)
        }
}
