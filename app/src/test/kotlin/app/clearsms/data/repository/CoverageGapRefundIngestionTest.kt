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
import app.clearsms.domain.model.TransactionType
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
 * Refunds and reversals from the coverage-audit senders, stored through
 * [MessageRepositoryImpl.insertIncoming]: whatever rule fires, a refund must
 * never be stored as a new debit, and a refund that names its amount must
 * keep its credit row in Finance.
 *
 * Every body is SYNTHETIC: amounts, card tails, references and names are
 * invented.
 */
@RunWith(RobolectricTestRunner::class)
class CoverageGapRefundIngestionTest {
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

    private val refunds =
        listOf(
            "VM-HDFCBK-S" to
                "Reversal of Txn Rs.349.00 On HDFC Bank Card 4321 At demo.shop@okhdfc by UPI 600000000000 On 06-12. " +
                "Amount credited back to your card.",
            "AD-AMEXIN-S" to
                "A refund of INR 500.00 from DEMO STORE has been credited to your American Express Card ending 1005. " +
                "American Express never asks for your PIN.",
            "AX-CHEQIT-S" to
                "Rs 80.00 has been credited back to your Cheq(Transcorp) account for your payment attempt to DEMO SHOP " +
                "that failed on 2026-05-05 (UPI Ref 000000000000 ) - Team Demo",
            "VM-OTIPYY-S" to "Rs 250 added in your Otipy wallet, valid till 31 Dec, as refund for order #12345",
            "VM-SBICRD-S" to "Rs.2,345.00 refund from DEMO ONLINE credited on your SBI Card ending with 8765 on 03/12/26.",
        )

    @Test
    fun `a refund is stored as a credit and never as a debit`() =
        runBlocking {
            var ts = 1_000L
            for ((sender, body) in refunds) {
                val message = repository.insertIncoming(sender, body, ts)
                ts += 3_600_000L
                val rows = db.transactionDao().getAll().filter { it.rawSmsId == message.id }
                assertWithMessage(body).that(rows.map { it.type }).doesNotContain(TransactionType.DEBIT)
                assertWithMessage(body).that(rows.map { it.type }).contains(TransactionType.CREDIT)
            }
        }
}
