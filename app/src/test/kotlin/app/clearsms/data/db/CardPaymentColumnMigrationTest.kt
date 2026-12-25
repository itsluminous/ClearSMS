package app.clearsms.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * v24 → v25 adds `transactions.cardPayment`. Every stored row reads false
 * (never paired by the month total until the re-sort re-derives it) and no
 * other column changes - amounts, notes and links stay exactly as they were.
 */
@RunWith(RobolectricTestRunner::class)
class CardPaymentColumnMigrationTest {
    @get:Rule
    val helper =
        MigrationTestHelper(
            InstrumentationRegistry.getInstrumentation(),
            ClearSmsDatabase::class.java,
        )

    @Test
    fun `migrate 24 to 25 adds cardPayment as false and leaves every row intact`() {
        helper.createDatabase(TEST_DB, 24).apply {
            execSQL(
                """
                INSERT INTO accounts (id, accountNumber, bankName, type, lastKnownBalance, creditLimit, availableLimit, lastUpdated, currency)
                VALUES (7, '1234', 'Example Bank', 'CREDIT_CARD', NULL, 50000.0, NULL, 1000, 'INR')
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO transactions (id, amount, currency, type, merchantName, accountNumber, bankName, accountId, timestamp, balance, referenceNumber, category, rawSmsId, note)
                VALUES (1, 2500.0, 'INR', 'DEBIT', 'Sample Biller', '', '', NULL, 5000, NULL, NULL, 'OTHER', 11, 'receipt note')
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO transactions (id, amount, currency, type, merchantName, accountNumber, bankName, accountId, timestamp, balance, referenceNumber, category, rawSmsId, note)
                VALUES (2, 2500.0, 'INR', 'DEBIT', 'SAMPLEPAY', '1234', 'Example Bank', 7, 6000, 900.5, 'REF12345678', 'OTHER', 12, 'alert note')
                """.trimIndent(),
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 25, true)

        db
            .query(
                "SELECT id, amount, merchantName, balance, referenceNumber, note, cardPayment, accountId FROM transactions ORDER BY id",
            ).use { c ->
                assertThat(c.moveToFirst()).isTrue()
                assertThat(c.getDouble(1)).isEqualTo(2500.0)
                assertThat(c.getString(2)).isEqualTo("Sample Biller")
                assertThat(c.getString(5)).isEqualTo("receipt note")
                assertThat(c.getInt(6)).isEqualTo(0)
                assertThat(c.moveToNext()).isTrue()
                assertThat(c.getDouble(3)).isEqualTo(900.5)
                assertThat(c.getString(4)).isEqualTo("REF12345678")
                assertThat(c.getString(5)).isEqualTo("alert note")
                assertThat(c.getInt(6)).isEqualTo(0)
                assertThat(c.getLong(7)).isEqualTo(7)
                assertThat(c.moveToNext()).isFalse()
            }
    }

    private companion object {
        const val TEST_DB = "card-payment-column-migration-test.db"
    }
}
