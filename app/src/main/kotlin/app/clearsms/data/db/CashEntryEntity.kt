package app.clearsms.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.MerchantCategory

/** A user-recorded cash movement, independent of SMS-derived finance rows. */
@Entity(
    tableName = "cash_entries",
    indices = [
        Index("timestamp"),
        Index("currency"),
        Index(value = ["sourceTransactionId"], unique = true),
    ],
)
data class CashEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Always positive; [kind] supplies the direction. */
    val amount: Double,
    val kind: CashEntryKind,
    val currency: String = CurrencyCatalog.INR_CODE,
    val category: MerchantCategory = MerchantCategory.OTHER,
    val note: String? = null,
    val timestamp: Long,
    val createdAt: Long = System.currentTimeMillis(),
    /** The SMS transaction that suggested this entry, when applicable. */
    val sourceTransactionId: Long? = null,
)

enum class CashEntryKind {
    IN,
    OUT,
    ADJUSTMENT_IN,
    ADJUSTMENT_OUT,
}

@Entity(tableName = "cash_atm_dismissed")
data class CashAtmDismissedEntity(
    @PrimaryKey val transactionId: Long,
    val dismissedAt: Long = System.currentTimeMillis(),
)
