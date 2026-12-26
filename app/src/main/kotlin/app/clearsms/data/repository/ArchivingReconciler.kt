package app.clearsms.data.repository

import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps one rule true: with archiving off (Settings -> Messages -> Archived
 * messages) no conversation stays archived, because nothing in the inbox
 * would show it. The Settings switch keeps it by unarchiving before it
 * stores off; this covers what can bypass the switch - a restore, a restore
 * cut short by leaving Settings or by process death, a crash between the
 * two writes of turning off. Only the archived flag ever changes; no
 * message is deleted.
 */
@Singleton
class ArchivingReconciler
    @Inject
    constructor(
        private val settings: SettingsRepository,
        private val repository: MessageRepository,
        @ApplicationScope private val scope: CoroutineScope,
    ) {
        /** Every process start: heals anything a cut-short write left behind. */
        fun onAppStart() {
            scope.launch { reconcile() }
        }

        /**
         * With archiving off, unarchives everything; returns how many
         * conversations went back to the inbox (0 when archiving is on, and
         * then nothing is written).
         */
        suspend fun reconcile(): Int = if (settings.archivingEnabled.first()) 0 else unarchiveEverything()

        /**
         * THE one way to unarchive everything (turning archiving off, and
         * [reconcile]). Clears every archived flag unconditionally - also on
         * older or binned messages of a thread whose newest message is not
         * archived, which the conversation count does not see but which
         * would hide the thread again once that newest message is deleted.
         * Returns the conversations that went back to the inbox, for the
         * notice. Deletes nothing.
         */
        suspend fun unarchiveEverything(): Int {
            // Read-only checks first: with nothing flagged (the usual cold
            // start with archiving off) no write transaction is taken.
            if (!repository.anyArchivedFlag()) return 0
            val conversations = repository.observeArchivedCount().first()
            repository.unarchiveAll()
            return conversations
        }
    }
