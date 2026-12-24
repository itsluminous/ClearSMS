package app.clearsms.testing

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.repository.CashRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** A cash repository for Finance tests; [entries] can be set to give the wallet rows. */
class EmptyCashRepository : CashRepository {
    val entries = MutableStateFlow<List<CashEntryEntity>>(emptyList())

    override fun observeEntries(): Flow<List<CashEntryEntity>> = entries

    override suspend fun insert(entry: CashEntryEntity): Long = 0L

    override suspend fun update(entry: CashEntryEntity) = Unit

    override suspend fun delete(entry: CashEntryEntity) = Unit
}
