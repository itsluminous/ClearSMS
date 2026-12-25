package app.clearsms.data.prefs

import app.clearsms.ui.finance.FinanceAccountGroup
import app.clearsms.ui.finance.FinanceAccountKey
import app.clearsms.ui.finance.FinanceAccountScope
import app.clearsms.ui.finance.FinanceAccountSelection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Stores account groups, nicknames and the scope as one JSON value, keyed
 * by (bank, last-4) and never by database row IDs.
 *
 * The reader is lenient, like the settings-backup reader. Each entry is
 * read on its own: one it does not understand (a group or scope from a
 * newer app version, a blank account, a wrong field type) is skipped and
 * the rest is kept. A value unreadable as a whole falls back to the
 * default - ALL, nothing grouped - which is exactly the Finance screen of
 * a user who never used groups. It never falls back to an empty view that
 * would show ₹0.
 */
internal object FinanceAccountSelectionCodec {
    @Serializable
    private data class StoredAccount(
        val bankName: String,
        val accountNumber: String,
    )

    @Serializable
    private data class StoredGroup(
        val account: StoredAccount,
        val group: String,
    )

    @Serializable
    private data class StoredNickname(
        val account: StoredAccount,
        val nickname: String,
    )

    @Serializable
    private data class StoredSelection(
        val version: Int,
        val scope: String,
        val groups: List<StoredGroup>,
        val nicknames: List<StoredNickname>,
    )

    private const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    private val keyOrder = compareBy<FinanceAccountKey> { it.bankName }.thenBy { it.accountNumber }

    private fun stored(key: FinanceAccountKey) = StoredAccount(key.bankName, key.accountNumber)

    fun encode(selection: FinanceAccountSelection): String =
        json.encodeToString(
            StoredSelection.serializer(),
            StoredSelection(
                version = VERSION,
                scope = selection.scope.name,
                groups =
                    selection.groups.keys.sortedWith(keyOrder).map { key ->
                        StoredGroup(stored(key), selection.groups.getValue(key).name)
                    },
                nicknames =
                    selection.accountLabels.keys.sortedWith(keyOrder).map { key ->
                        StoredNickname(stored(key), selection.accountLabels.getValue(key))
                    },
            ),
        )

    fun decode(value: String?): FinanceAccountSelection {
        if (value.isNullOrBlank()) return FinanceAccountSelection()
        val root = runCatching { json.parseToJsonElement(value) }.getOrNull() as? JsonObject ?: return FinanceAccountSelection()
        val groups = mutableMapOf<FinanceAccountKey, FinanceAccountGroup>()
        for (entry in root.array("groups")) {
            val key = entry.accountKey() ?: continue
            val group = FinanceAccountGroup.entries.firstOrNull { it.name == entry.string("group") } ?: continue
            if (key !in groups) groups[key] = group
        }
        val labels = mutableMapOf<FinanceAccountKey, String>()
        // "accountLabels" / "subtitle" is the field name the feature's first
        // version wrote; it is still read so those nicknames survive.
        for (entry in root.array("nicknames") + root.array("accountLabels")) {
            val key = entry.accountKey() ?: continue
            val label = (entry.string("nickname") ?: entry.string("subtitle")).orEmpty().trim()
            if (label.isNotEmpty() && key !in labels) labels[key] = label.take(FinanceAccountSelection.MAX_LABEL_LENGTH)
        }
        val scope = FinanceAccountScope.entries.firstOrNull { it.name == root.string("scope") } ?: FinanceAccountScope.ALL
        return FinanceAccountSelection(scope = scope, groups = groups, accountLabels = labels).normalized()
    }

    private fun JsonObject.array(name: String): List<JsonElement> = (this[name] as? JsonArray).orEmpty()

    private fun JsonElement.string(name: String): String? =
        ((this as? JsonObject)?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonElement.accountKey(): FinanceAccountKey? {
        val account = (this as? JsonObject)?.get("account") as? JsonObject ?: return null
        val bank = account.string("bankName") ?: return null
        val number = account.string("accountNumber") ?: return null
        return FinanceAccountKey.from(bank, number)
    }
}
