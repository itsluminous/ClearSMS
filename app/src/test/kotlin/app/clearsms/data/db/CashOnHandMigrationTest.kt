package app.clearsms.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The 25 -> 26 AutoMigration only adds the cash table; existing rows are untouched. */
@RunWith(RobolectricTestRunner::class)
class CashOnHandMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), ClearSmsDatabase::class.java)

    @Test
    fun `migrate 25 to 26 adds an empty cash table and keeps existing rows`() {
        helper.createDatabase(TEST_DB, 25).apply {
            execSQL("INSERT INTO thread_pins (normalizedSender, pinnedAt) VALUES ('BANK', 1)")
            close()
        }

        val db = helper.runMigrationsAndValidate(TEST_DB, 26, true)

        db.query("SELECT COUNT(*) FROM thread_pins").use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getInt(0)).isEqualTo(1)
        }
        db.query("SELECT COUNT(*) FROM cash_entries").use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getInt(0)).isEqualTo(0)
        }
        db.execSQL(
            "INSERT INTO cash_entries (amount, kind, currency, category, note, timestamp, createdAt) " +
                "VALUES (100.0, 'IN', 'INR', 'OTHER', 'test', 1, 1)",
        )
    }

    private companion object {
        const val TEST_DB = "cash-on-hand-migration-test.db"
    }
}
