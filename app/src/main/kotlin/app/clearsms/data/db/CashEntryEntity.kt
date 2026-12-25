package app.clearsms.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.MerchantCategory

/**
 * A user-recorded cash movement (Settings > Finance > Track cash). Kept apart
 * from the SMS-derived tables: no parser, re-sort or orphan sweep reads or
 * writes it, so Finance's SMS figures never include cash.
 */
@Entity(
    tableName = "cash_entries",
    indices = [Index("timestamp")],
)
data class CashEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Always positive; [kind] supplies the direction. */
    val amount: Double,
    val kind: CashEntryKind,
    /** ISO 4217 code, fixed when the entry is created; an edit never changes it. */
    val currency: String = CurrencyCatalog.INR_CODE,
    val category: MerchantCategory = MerchantCategory.OTHER,
    val note: String? = null,
    val timestamp: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

enum class CashEntryKind {
    IN,
    OUT,

    /** Written by Count cash: a correction, never income or spending. */
    ADJUSTMENT_IN,
    ADJUSTMENT_OUT,
    ;

    val isIn: Boolean get() = this == IN || this == ADJUSTMENT_IN

    val isAdjustment: Boolean get() = this == ADJUSTMENT_IN || this == ADJUSTMENT_OUT
}
