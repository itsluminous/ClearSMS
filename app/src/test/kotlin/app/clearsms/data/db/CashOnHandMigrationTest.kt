package app.clearsms.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CashOnHandMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ClearSmsDatabase::class.java)

    @Test
    fun `migrate 24 to 25 creates additive cash tables`() {
        helper.createDatabase(TEST_DB, 24).apply { close() }

        val db = helper.runMigrationsAndValidate(TEST_DB, 25, true, CASH_ON_HAND_MIGRATION)

        db.execSQL(
            "INSERT INTO cash_entries (amount, kind, currency, category, note, timestamp, createdAt, sourceTransactionId) " +
                "VALUES (100.0, 'IN', 'INR', 'OTHER', 'test', 1, 1, 9)",
        )
        db.execSQL("INSERT INTO cash_atm_dismissed (transactionId, dismissedAt) VALUES (10, 1)")
        db.query("SELECT COUNT(*) FROM cash_entries").use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getInt(0)).isEqualTo(1)
        }
        db.query("SELECT COUNT(*) FROM cash_atm_dismissed").use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getInt(0)).isEqualTo(1)
        }
    }

    private companion object {
        const val TEST_DB = "cash-on-hand-migration-test.db"
    }
}
