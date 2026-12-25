package app.clearsms.data.rules

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.clearsms.data.db.RuleDao
import app.clearsms.diagnostics.Diag
import app.clearsms.diagnostics.DiagField.Companion.count
import app.clearsms.diagnostics.DiagField.Companion.flag
import app.clearsms.diagnostics.DiagField.Companion.ruleId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/**
 * Loads the bundled rules asset (`default_rules.json`) into the rules table.
 *
 * Runs on first launch and whenever the bundled document changes (i.e. after
 * an app update shipping newer community rules). Builtin rows are replaced
 * wholesale; user rules are never touched.
 *
 * "Changes" is judged on the document's `version` AND a fingerprint of the
 * asset text: 0.20.0 added a rule without bumping the version, so the reseed
 * was skipped for every updating user and the new rule never reached their
 * table until they wiped app data (issue #43's missed transactions). The
 * fingerprint makes forgetting the bump harmless.
 */
class BundledRuleLoader(
    private val context: Context,
    private val ruleDao: RuleDao,
    private val json: Json,
    private val dataStore: DataStore<Preferences>,
    /**
     * The UI preferences store, read only for the legacy `disabled_rules`
     * set: versions up to 0.20.0 disabled a rule by deleting its row and
     * parking `source|definitionJson` there. A builtin parked that way must
     * come back from the reseed DISABLED, or the update that first runs this
     * code silently switches every rule the user had turned off back on.
     * Null (tests) means no legacy store.
     */
    private val uiDataStore: DataStore<Preferences>? = null,
    /**
     * The process-wide rules-changed signal, bumped after every [reseed].
     * Shared (via injection) with every other writer of the rules table and
     * with the classifier's snapshot cache; see [RulesRevision].
     */
    val rulesRevision: RulesRevision = RulesRevision(),
) {
    /**
     * Version and fingerprint of the bundled asset as read in THIS process.
     *
     * The asset is immutable for the life of a process (it ships inside the
     * APK), so once it has been read, parsed and hashed the result holds
     * until the process dies. [ensureLoaded] used to redo that work - a
     * 316 KB read, a JSON decode and a SHA-256 - on every single message
     * (issue #153); now it costs a DataStore read and two string compares.
     * Only the ASSET's identity is memoised, never the decision: the
     * DataStore is still consulted on every call, so the behaviour on a
     * stale marker (reseed) is exactly what it was.
     */
    @Volatile
    private var assetIdentity: AssetIdentity? = null

    /** Serialises the check-and-reseed so two concurrent callers never both reseed. */
    private val reseedMutex = Mutex()

    private data class AssetIdentity(
        val version: String,
        val fingerprint: String,
    )

    /** Version string of the currently loaded bundled document, if any. */
    suspend fun loadedVersion(): String? = dataStore.data.first()[LOADED_VERSION_KEY]

    /** Observable form of [loadedVersion]. */
    val loadedVersionFlow: Flow<String?> =
        dataStore.data.map { it[LOADED_VERSION_KEY] }

    /**
     * Ensures builtin rules in Room match the bundled asset; returns the
     * version. Cheap after the first call in a process (see [assetIdentity]):
     * the asset is re-read only when the recorded marker disagrees with it.
     */
    suspend fun ensureLoaded(): String? {
        assetIdentity?.let { known ->
            if (isRecorded(known.version, known.fingerprint)) return known.version
        }
        val text =
            try {
                context.assets
                    .open(ASSET_NAME)
                    .bufferedReader()
                    .use { it.readText() }
            } catch (e: Exception) {
                Diag.w(TAG, "could not load bundled rules", e)
                return loadedVersion()
            }
        val document = parse(text) ?: return loadedVersion()
        val fingerprint = fingerprint(text)
        val version = ensureLoaded(document, fingerprint)
        assetIdentity = AssetIdentity(document.version, fingerprint)
        return version
    }

    /** [ensureLoaded] over an already-read document text (asset access factored out for tests). */
    suspend fun ensureLoaded(text: String): String? {
        val document = parse(text) ?: return loadedVersion()
        return ensureLoaded(document, fingerprint(text))
    }

    private fun parse(text: String): RuleDocument? =
        try {
            json.decodeFromString(RuleDocument.serializer(), text)
        } catch (e: Exception) {
            Diag.w(TAG, "could not parse bundled rules", e)
            null
        }

    /** Whether the DataStore marker says [version]/[fingerprint] is what the table holds. */
    private suspend fun isRecorded(
        version: String,
        fingerprint: String,
    ): Boolean {
        val prefs = dataStore.data.first()
        return prefs[LOADED_VERSION_KEY] == version && prefs[LOADED_FINGERPRINT_KEY] == fingerprint
    }

    /**
     * The check-and-reseed, under one mutex: a receive and a bulk worker
     * calling in at the same moment must not both delete and re-insert the
     * builtin rows (between the two steps a classifier would see NO builtin
     * rules at all). The second caller finds the marker already written and
     * returns.
     */
    private suspend fun ensureLoaded(
        document: RuleDocument,
        fingerprint: String,
    ): String =
        reseedMutex.withLock {
            if (isRecorded(document.version, fingerprint)) return@withLock document.version
            // The reseed itself; the loaded document version is part of the
            // diagnostic report's header rather than repeated here.
            Diag.i(TAG, "bundled rules reseeded", count("rules", document.rules.size), flag("firstLoad", loadedVersion() == null))
            reseed(document)
            dataStore.edit {
                it[LOADED_VERSION_KEY] = document.version
                it[LOADED_FINGERPRINT_KEY] = fingerprint
            }
            document.version
        }

    /**
     * Replaces the builtin rows with [document]'s rules.
     *
     * Two things survive the replacement:
     * - **User rules, always.** The insert uses REPLACE-on-id, so a bundled
     *   rule whose id a USER row already holds would silently overwrite -
     *   destroy - that user rule. Such a bundled rule is skipped instead: the
     *   user's copy is the one they can see and edit, and a reseed must never
     *   be the thing that loses a rule the user still wants.
     * - **The disabled state of builtin rules.** `enabled` lives on the row,
     *   so deleting and re-inserting the builtin set would silently switch
     *   every disabled builtin back on; the flag is carried across. A builtin
     *   a pre-0.21 version parked in preferences (its row deleted) counts as
     *   disabled too - see [legacyParkedBuiltinIds]. A rule split out of an
     *   older one ([INHERITS_DISABLED_FROM]) arrives disabled when the user
     *   had turned the older rule off, so the split never switches back on
     *   what they switched off.
     *
     * Bumps [rulesRevision] afterwards: a cached classifier snapshot built
     * from the previous bundled rules must not outlive them.
     */
    suspend fun reseed(document: RuleDocument) {
        val userIds = ruleDao.getBySource(RuleSources.USER).map { it.id }.toSet()
        val builtins = ruleDao.getBySource(RuleSources.BUILTIN)
        val builtinIds = builtins.map { it.id }.toSet()
        val disabledBuiltins =
            builtins
                .filterNot { it.enabled }
                .map { it.id }
                .toSet() + legacyParkedBuiltinIds()

        // Only a rule arriving for the first time inherits: once it has a row,
        // its own enabled flag (which the user may have changed) is the one kept.
        fun inheritsDisabled(id: String): Boolean = id !in builtinIds && INHERITS_DISABLED_FROM[id]?.let { it in disabledBuiltins } == true
        ruleDao.deleteBySource(RuleSources.BUILTIN)
        val rows =
            document.rules
                .filter { rule ->
                    val shadowed = rule.id in userIds
                    if (shadowed) Diag.w(TAG, "bundled rule skipped: a user rule owns that id", null, ruleId(rule.id))
                    !shadowed
                }.map { rule ->
                    val inherited = inheritsDisabled(rule.id)
                    if (inherited) Diag.i(TAG, "bundled rule seeded disabled: the rule it was split from is off", ruleId(rule.id))
                    rule.toEntity(json, RuleSources.BUILTIN).copy(enabled = rule.id !in disabledBuiltins && !inherited)
                }
        ruleDao.insertAll(rows)
        rulesRevision.bump()
    }

    /** Ids of builtin rules a pre-0.21 version disabled by parking them in the UI preferences. */
    private suspend fun legacyParkedBuiltinIds(): Set<String> {
        val parked = uiDataStore?.data?.first()?.get(LEGACY_DISABLED_RULES_KEY) ?: return emptySet()
        return parked
            .filter { it.startsWith(RuleSources.BUILTIN + "|") }
            .mapNotNull { entry ->
                try {
                    json.decodeFromString(RuleDefinition.serializer(), entry.substringAfter('|')).id
                } catch (_: Exception) {
                    null
                }
            }.toSet()
    }

    companion object {
        private const val TAG = "BundledRuleLoader"
        private const val ASSET_NAME = "default_rules.json"
        private val LOADED_VERSION_KEY = stringPreferencesKey("bundled_rules_version")
        private val LOADED_FINGERPRINT_KEY = stringPreferencesKey("bundled_rules_fingerprint")

        /**
         * New bundled rule id -> the older bundled rule it was split out of.
         * The first reseed that ships the new rule inserts it disabled when
         * the older one is disabled. `generic-otp-06` carries the English
         * wording `vn-generic-otp-01` used to read for every country; a user
         * who had switched that rule off must not get its English half back.
         */
        internal val INHERITS_DISABLED_FROM = mapOf("generic-otp-06" to "vn-generic-otp-01")

        /** Mirrors `UiPrefs.KEY_DISABLED_RULES`; the legacy parked-rule set in the UI store. */
        private val LEGACY_DISABLED_RULES_KEY = stringSetPreferencesKey("disabled_rules")

        /** SHA-256 of the document text, hex; what "the asset changed" is judged on. */
        fun fingerprint(text: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(text.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}
