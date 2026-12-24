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
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * GitHub #166, end to end: a Bank of Baroda UPI alert in the abbreviated
 * "Rs.X Dr. from A/C ... and Cr. to <vpa>" form must land in Finance as a
 * DEBIT on the Bank of Baroda account - the same row the details card
 * describes - instead of only refreshing the account's balance.
 *
 * The sender directory is mirrored as the community one files BOB: IMPORTANT
 * with no sub-category. That is exactly the verdict that hid the bug: with the
 * rules reverted, the message is IMPORTANT, its details show the balance and
 * account (the heuristic balance-statement parser reads "AvlBal:Rs..."), the
 * account's balance is upserted, and NO transaction row exists.
 *
 * Every value is SYNTHETIC: the VPA, tail, reference and balance are invented.
 */
@RunWith(RobolectricTestRunner::class)
class BobUpiDrCrIngestionTest {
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
                        senderIdLookup =
                            SenderIdLookup { sender ->
                                if (sender.uppercase().contains("BOBSMS")) SenderInfo("BOBSMS", Category.IMPORTANT, null) else null
                            },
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

    private val bobUpiDebit =
        "Rs.78.00 Dr. from A/C XXXXXX4421 and Cr. to shopkeeper.demo@ptys. Ref:512345678901. " +
            "AvlBal:Rs1234.56(2026:11:11 10:28:46). Not you? Call 18005700/5000-BOB"

    private val bobUpiCredit =
        "Rs.250.00 Cr. to A/C XXXXXX4421 and Dr. from friend.demo@okaxis. Ref:512345678902. " +
            "AvlBal:Rs1484.56(2026:11:12 09:01:02). Not you? Call 18005700/5000-BOB"

    private fun details(raw: String?): Map<String, String> =
        json.parseToJsonElement(checkNotNull(raw)).jsonObject.mapValues { it.value.jsonPrimitive.content }

    @Test
    fun `bob upi debit lands in finance as a debit on the bank of baroda account`() =
        runBlocking {
            val entity = repository.insertIncoming("VK-BOBSMS-S", bobUpiDebit, 1_000L)
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)

            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(78.0)
            assertThat(tx.accountNumber).isEqualTo("4421")
            assertThat(tx.bankName).isEqualTo("Bank of Baroda")
            assertThat(tx.merchantName).isEqualTo("shopkeeper.demo@ptys")
            assertThat(tx.balance).isEqualTo(1234.56)
            assertThat(tx.rawSmsId).isEqualTo(entity.id)

            val account = db.accountDao().getAll().single()
            assertThat(account.bankName).isEqualTo("Bank of Baroda")
            assertThat(account.accountNumber).isEqualTo("4421")
            assertThat(tx.accountId).isEqualTo(account.id)
            assertThat(account.lastKnownBalance).isEqualTo(1234.56)

            // The details card and Finance describe the SAME movement.
            val shown = details(entity.extractedDataJson)
            // Rule captures win over parser output for shared keys, as matched.
            assertThat(shown["amount"]).isEqualTo("78.00")
            assertThat(shown["type"]).isEqualTo("debit")
            assertThat(shown["account_last4"]).isEqualTo("4421")
            assertThat(shown["bank"]).isEqualTo("Bank of Baroda")
            assertThat(shown["merchant"]).isEqualTo("shopkeeper.demo@ptys")
        }

    @Test
    fun `bob upi credit lands as a credit from the payer vpa`() =
        runBlocking {
            repository.insertIncoming("VK-BOBSMS-S", bobUpiCredit, 2_000L)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.CREDIT)
            assertThat(tx.amount).isEqualTo(250.0)
            assertThat(tx.merchantName).isEqualTo("friend.demo@okaxis")
            assertThat(
                db
                    .accountDao()
                    .getAll()
                    .single()
                    .lastKnownBalance,
            ).isEqualTo(1484.56)
        }

    /**
     * The same Dr./Cr. shape paying a UPI handle whose name carries a digit
     * run or starts with a digit - a phone-number VPA, a "gpay-<digits>"
     * merchant QR, a Razorpay "<shop><digits>.rzp-<id>" handle. These are
     * the payees most BOB alerts name, and the payee must survive.
     */
    private val digitHandlePayees =
        listOf(
            "9123456789@ybl",
            "gpay-11223344556@okbizaxis",
            "shopdemo123456.rzp-AbCdEf123GhIjK@rxairtel",
        )

    @Test
    fun `bob upi debit keeps a payee handle that carries digits`() =
        runBlocking {
            val shownPayees =
                digitHandlePayees.mapIndexed { index, payee ->
                    val body =
                        "Rs.47.00 Dr. from A/C XXXXXX4421 and Cr. to $payee. Ref:51234567891$index. " +
                            "AvlBal:Rs 41$index.23(2026:11:08 09:59:31). Not you? Call 18005700/5000-BOB"
                    val entity = repository.insertIncoming("VK-BOBSMS-S", body, 10_000_000L * (index + 1))
                    assertThat(entity.category).isEqualTo(Category.IMPORTANT)
                    assertThat(entity.subCategory).isEqualTo(SubCategory.TRANSACTION)
                    details(entity.extractedDataJson)["merchant"]
                }
            // Every case is collected first, so a failure names all of them.
            assertThat(shownPayees).containsExactlyElementsIn(digitHandlePayees).inOrder()
            val rows = db.transactionDao().getAll().sortedBy { it.timestamp }
            assertThat(rows.map { it.merchantName }).containsExactlyElementsIn(digitHandlePayees).inOrder()
            rows.forEachIndexed { index, tx ->
                assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
                assertThat(tx.amount).isEqualTo(47.0)
                assertThat(tx.accountNumber).isEqualTo("4421")
                assertThat(tx.bankName).isEqualTo("Bank of Baroda")
                assertThat(tx.balance).isEqualTo(410.23 + index)
            }
        }

    @Test
    fun `bob upi debit without spaces after the periods keeps only the handle`() =
        runBlocking {
            val body =
                "Rs.310.00 Dr. from A/C XXXXXX4421 and Cr. to 9123456789@ybl.Ref:512345678905." +
                    "AvlBal:Rs4191.23(2026:11:08 09:47:06). Not you? Call 18005700/5000-BOB"
            repository.insertIncoming("VK-BOBSMS-S", body, 4_000L)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.merchantName).isEqualTo("9123456789@ybl")
            assertThat(tx.amount).isEqualTo(310.0)
            assertThat(tx.balance).isEqualTo(4191.23)
        }

    /**
     * BOB's IMPS credit alert states the balance as "Avlbl:<figure>" with no
     * currency marker, which no balance phrase recognised.
     */
    @Test
    fun `bob imps credit records the avlbl balance`() =
        runBlocking {
            val body =
                "Rs.1 credited to A/C xxxx4421 on 08-11-26 02:14:50 from A/C xxxx9030. " +
                    "IMPS Ref 512345678903. Avlbl:4501.23.-BOB"
            val entity = repository.insertIncoming("VK-BOBSMS-S", body, 3_000L)
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.CREDIT)
            assertThat(tx.amount).isEqualTo(1.0)
            assertThat(tx.accountNumber).isEqualTo("4421")
            assertThat(tx.merchantName).isEqualTo("A/c xxxx9030")
            assertThat(tx.balance).isEqualTo(4501.23)
            assertThat(details(entity.extractedDataJson)["balance"]).isEqualTo("4501.23")
            assertThat(
                db
                    .accountDao()
                    .getAll()
                    .single()
                    .lastKnownBalance,
            ).isEqualTo(4501.23)
        }

    @Test
    fun `bob credit reads avlbl bal and still parses without any balance`() =
        runBlocking {
            repository.insertIncoming(
                "VK-BOBSMS-S",
                "Rs.25.00 credited to A/C xxxx4421 on 09-11-26 10:00:00 from A/C xxxx9030. " +
                    "IMPS Ref 512345678920. Avlbl Bal:Rs.12,345.67.-BOB",
                5_000L,
            )
            repository.insertIncoming(
                "VK-BOBSMS-S",
                "Rs.30.00 credited to A/C xxxx4421 on 10-11-26 10:00:00 from A/C xxxx9030. IMPS Ref 512345678921.-BOB",
                200_000_000L,
            )
            val rows = db.transactionDao().getAll().sortedBy { it.timestamp }
            assertThat(rows.map { it.amount }).containsExactly(25.0, 30.0).inOrder()
            assertThat(rows.map { it.type }).containsExactly(TransactionType.CREDIT, TransactionType.CREDIT)
            assertThat(rows[0].balance).isEqualTo(12345.67)
            assertThat(rows[1].balance).isNull()
        }

    @Test
    fun `bob upi credit without spaces after the periods keeps only the payer handle`() =
        runBlocking {
            repository.insertIncoming(
                "VK-BOBSMS-S",
                "Rs.250.00 Cr. to A/C XXXXXX4421 and Dr. from 9876543210@ybl.Ref:512345678902." +
                    "AvlBal:Rs1484.56(2026:11:12 09:01:02). Not you? Call 18005700/5000-BOB",
                6_000L,
            )
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.CREDIT)
            assertThat(tx.merchantName).isEqualTo("9876543210@ybl")
            assertThat(tx.balance).isEqualTo(1484.56)
        }

    @Test
    fun `bob credit reads avlbl amt and never takes a date as the balance`() =
        runBlocking {
            repository.insertIncoming(
                "VK-BOBSMS-S",
                "Rs.40.00 credited to A/C xxxx4421 on 11-11-26 10:00:00 from A/C xxxx9030. " +
                    "IMPS Ref 512345678930. Avlbl Amt: Rs 500.00.-BOB",
                7_000L,
            )
            repository.insertIncoming(
                "VK-BOBSMS-S",
                "Rs.45.00 credited to A/C xxxx4421 on 12-11-26 10:00:00 from A/C xxxx9030. " +
                    "IMPS Ref 512345678931. Avlbl Bal as on 12-11-26 Rs 600.-BOB",
                300_000_000L,
            )
            val rows = db.transactionDao().getAll().sortedBy { it.timestamp }
            assertThat(rows.map { it.amount }).containsExactly(40.0, 45.0).inOrder()
            assertThat(rows[0].balance).isEqualTo(500.0)
            // Neither the rule's Avlbl clause nor a parser balance phrase reads
            // "Avlbl Bal as on <date> Rs 600", so no balance is recorded - and
            // never the date.
            assertThat(rows[1].balance).isNull()
        }

    @Test
    fun `bob upi rule stops the payee at glued narration without a colon`() =
        runBlocking {
            listOf(
                "Rs.310.00 Dr. from A/C XXXXXX4421 and Cr. to 9123456789@ybl.Ref512345678905.AvlBal:Rs4191.23",
                "Rs.320.00 Dr. from A/C XXXXXX4421 and Cr. to 9123456789@ybl.RRN:512345678906. AvlBal:Rs3871.23",
            ).forEachIndexed { index, body ->
                repository.insertIncoming(
                    "VK-BOBSMS-S",
                    "$body(2026:11:08 09:47:06). Not you? Call 18005700/5000-BOB",
                    400_000_000L * (index + 1),
                )
            }
            val rows = db.transactionDao().getAll().sortedBy { it.timestamp }
            assertThat(rows.map { it.merchantName }).containsExactly("9123456789@ybl", "9123456789@ybl")
            assertThat(rows.map { it.balance }).containsExactly(4191.23, 3871.23).inOrder()
        }
}
