package app.clearsms.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Adds only the user-owned cash tables; SMS-derived tables are untouched. */
val CASH_ON_HAND_MIGRATION: Migration =
    object : Migration(24, 25) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS cash_entries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    amount REAL NOT NULL,
                    kind TEXT NOT NULL,
                    currency TEXT NOT NULL,
                    category TEXT NOT NULL,
                    note TEXT,
                    timestamp INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    sourceTransactionId INTEGER
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS index_cash_entries_timestamp ON cash_entries(timestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_cash_entries_currency ON cash_entries(currency)")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_cash_entries_sourceTransactionId ON cash_entries(sourceTransactionId)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS cash_atm_dismissed (
                    transactionId INTEGER NOT NULL PRIMARY KEY,
                    dismissedAt INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }
    }
