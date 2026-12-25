package app.clearsms.data.prefs

import app.clearsms.testing.InMemoryPreferencesDataStore
import app.clearsms.ui.finance.FinanceAccountGroup
import app.clearsms.ui.finance.FinanceAccountKey
import app.clearsms.ui.finance.FinanceAccountScope
import app.clearsms.ui.finance.FinanceAccountSelection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test

class FinanceAccountSelectionCodecTest {
    private val personal = FinanceAccountKey("Bank A", "1234")
    private val business = FinanceAccountKey("Bank A", "5678")
    private val selection =
        FinanceAccountSelection(
            scope = FinanceAccountScope.PERSONAL,
            groups = mapOf(personal to FinanceAccountGroup.PERSONAL, business to FinanceAccountGroup.BUSINESS),
            accountLabels = mapOf(personal to "Self"),
        )

    private fun roundTrip(value: FinanceAccountSelection) = FinanceAccountSelectionCodec.decode(FinanceAccountSelectionCodec.encode(value))

    @Test
    fun `a missing preference is the default all-accounts view`() {
        assertThat(FinanceAccountSelectionCodec.decode(null)).isEqualTo(FinanceAccountSelection())
        assertThat(FinanceAccountSelectionCodec.decode("")).isEqualTo(FinanceAccountSelection())
    }

    @Test
    fun `every scope, group and nickname round trips`() {
        val withOther = selection.withGroup(FinanceAccountKey("Bank B", "9999"), FinanceAccountGroup.OTHER)
        FinanceAccountScope.entries.forEach { scope ->
            val value = withOther.copy(scope = scope)
            assertThat(roundTrip(value)).isEqualTo(value)
        }
    }

    @Test
    fun `the stored value carries its version and names the nickname field`() {
        val encoded = FinanceAccountSelectionCodec.encode(selection)
        assertThat(encoded).contains("\"version\":1")
        assertThat(encoded).contains("\"nickname\":\"Self\"")
    }

    @Test
    fun `one malformed entry is skipped and the others are kept`() {
        val mixed =
            """
            {"scope":"PERSONAL","groups":[
              {"account":{"bankName":"Bank A","accountNumber":"1234"},"group":"PERSONAL"},
              {"account":{"bankName":"Bank A","accountNumber":5678},"group":"BUSINESS"},
              {"group":"OTHER"},
              "nonsense",
              {"account":{"bankName":"","accountNumber":"4444"},"group":"OTHER"}
            ],"nicknames":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"nickname":7}]}
            """.trimIndent()
        val decoded = FinanceAccountSelectionCodec.decode(mixed)
        assertThat(decoded.scope).isEqualTo(FinanceAccountScope.PERSONAL)
        assertThat(decoded.groups).containsExactly(personal, FinanceAccountGroup.PERSONAL)
        assertThat(decoded.accountLabels).isEmpty()
    }

    @Test
    fun `unreadable data falls back to all accounts, never an empty view`() {
        assertThat(FinanceAccountSelectionCodec.decode("broken")).isEqualTo(FinanceAccountSelection())
        assertThat(FinanceAccountSelectionCodec.decode("[1,2]")).isEqualTo(FinanceAccountSelection())
    }

    @Test
    fun `values from a newer version are skipped and the rest is kept`() {
        val newer =
            """
            {"version":2,"scope":"FAMILY","groups":[
              {"account":{"bankName":"Bank A","accountNumber":"1234"},"group":"PERSONAL"},
              {"account":{"bankName":"Bank A","accountNumber":"5678"},"group":"FAMILY"},
              {"account":{"bankName":"Bank A","accountNumber":""},"group":"BUSINESS"}
            ],"accountLabels":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"subtitle":"Self"}],"future":true}
            """.trimIndent()
        val decoded = FinanceAccountSelectionCodec.decode(newer)
        assertThat(decoded.scope).isEqualTo(FinanceAccountScope.ALL)
        assertThat(decoded.groups).containsExactly(personal, FinanceAccountGroup.PERSONAL)
        assertThat(decoded.accountLabels).containsExactly(personal, "Self")
    }

    @Test
    fun `the PR's first stored format still decodes`() {
        // Written by the first version of this feature, with a CUSTOM scope
        // and group titles that no longer exist.
        val old =
            """
            {"version":1,"scope":"CUSTOM","groups":[{"account":{"bankName":"Bank A","accountNumber":"5678"},"group":"BUSINESS"}],
             "customAccounts":[{"bankName":"Bank A","accountNumber":"1234"}],"labels":[{"scope":"PERSONAL","title":"Family"}]}
            """.trimIndent()
        val decoded = FinanceAccountSelectionCodec.decode(old)
        assertThat(decoded.scope).isEqualTo(FinanceAccountScope.ALL)
        assertThat(decoded.groups).containsExactly(business, FinanceAccountGroup.BUSINESS)
    }

    @Test
    fun `a scope whose group has no entry is read as all accounts`() {
        val dangling =
            """{"scope":"BUSINESS","groups":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"group":"PERSONAL"}]}"""
        assertThat(FinanceAccountSelectionCodec.decode(dangling).scope).isEqualTo(FinanceAccountScope.ALL)
        // Its only Business entry has a blank bank, which is dropped: same result.
        val blankOnly = """{"scope":"BUSINESS","groups":[{"account":{"bankName":"","accountNumber":"1"},"group":"BUSINESS"}]}"""
        assertThat(FinanceAccountSelectionCodec.decode(blankOnly).scope).isEqualTo(FinanceAccountScope.ALL)
    }

    @Test
    fun `duplicate entries resolve to the first one, for groups and nicknames alike`() {
        val dupes =
            """
            {"groups":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"group":"PERSONAL"},
                       {"account":{"bankName":"Bank A","accountNumber":"1234"},"group":"BUSINESS"}],
             "nicknames":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"nickname":"New"}],
             "accountLabels":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"subtitle":"Old"}]}
            """.trimIndent()
        val decoded = FinanceAccountSelectionCodec.decode(dupes)
        assertThat(decoded.groups).containsExactly(personal, FinanceAccountGroup.PERSONAL)
        assertThat(decoded.accountLabels).containsExactly(personal, "New")
    }

    @Test
    fun `an unrelated settings write does not re-emit the selection`() =
        runBlocking<Unit> {
            val store = InMemoryPreferencesDataStore()
            val repository = SettingsRepositoryImpl(store)
            repository.setFinanceAccountSelection(selection)
            val emissions = mutableListOf<FinanceAccountSelection>()
            val job = launch(Dispatchers.Unconfined) { repository.financeAccountSelection.collect { emissions += it } }
            repository.setShowBalance(false)
            repository.setShowBalance(true)
            job.cancel()
            assertThat(emissions).containsExactly(selection)
        }

    @Test
    fun `nicknames written under the first version's field names still decode`() {
        val old =
            """
            {"version":1,"scope":"ALL","groups":[],
             "accountLabels":[{"account":{"bankName":"Bank A","accountNumber":"1234"},"subtitle":" Self "}]}
            """.trimIndent()
        assertThat(FinanceAccountSelectionCodec.decode(old).accountLabels).containsExactly(personal, "Self")
    }

    @Test
    fun `repository update is a read-modify-write over the stored value`() =
        runBlocking {
            val store = InMemoryPreferencesDataStore()
            val repository = SettingsRepositoryImpl(store)
            assertThat(repository.financeAccountSelection.first()).isEqualTo(FinanceAccountSelection())
            repository.setFinanceAccountSelection(selection)
            repository.updateFinanceAccountSelection { it.copy(scope = FinanceAccountScope.BUSINESS) }
            assertThat(SettingsRepositoryImpl(store).financeAccountSelection.first())
                .isEqualTo(selection.copy(scope = FinanceAccountScope.BUSINESS))
        }
}
