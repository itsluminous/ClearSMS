package app.clearsms.testing

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.repository.CashRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

class EmptyCashRepository : CashRepository {
    private val entries = MutableStateFlow<List<CashEntryEntity>>(emptyList())
    private val dismissed = MutableStateFlow<Set<Long>>(emptySet())

    override fun observeEntries(): Flow<List<CashEntryEntity>> = entries

    override fun observeEntriesBetween(
        from: Long,
        to: Long,
    ): Flow<List<CashEntryEntity>> = entries

    override fun observeDismissedTransactionIds(): Flow<Set<Long>> = dismissed

    override suspend fun insert(entry: CashEntryEntity): Long = 0L

    override suspend fun update(entry: CashEntryEntity) = Unit

    override suspend fun delete(entry: CashEntryEntity) = Unit

    override suspend fun findBySourceTransactionId(transactionId: Long): CashEntryEntity? = null

    override suspend fun dismissAtm(transactionId: Long) = Unit

    override suspend fun replaceAll(
        entries: List<CashEntryEntity>,
        dismissedTransactionIds: List<Long>,
    ) = Unit
}
