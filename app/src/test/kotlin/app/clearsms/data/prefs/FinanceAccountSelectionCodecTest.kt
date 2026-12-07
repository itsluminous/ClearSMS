package app.clearsms.data.prefs

import app.clearsms.testing.InMemoryPreferencesDataStore
import app.clearsms.ui.finance.FinanceAccountGroup
import app.clearsms.ui.finance.FinanceAccountKey
import app.clearsms.ui.finance.FinanceAccountScope
import app.clearsms.ui.finance.FinanceAccountSelection
import app.clearsms.ui.finance.FinanceScopeLabel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test

class FinanceAccountSelectionCodecTest {
    private val personal = FinanceAccountKey("Bank A", "1234")
    private val business = FinanceAccountKey("Bank A", "5678")
    private val selection =
        FinanceAccountSelection(
            scope = FinanceAccountScope.PERSONAL,
            groups = mapOf(personal to FinanceAccountGroup.PERSONAL, business to FinanceAccountGroup.BUSINESS),
            customAccounts = setOf(personal),
        )

    @Test
    fun `missing preference preserves original all accounts view`() {
        assertThat(FinanceAccountSelectionCodec.decode(null)).isEqualTo(FinanceAccountSelection())
    }

    @Test
    fun `all scopes and classifications round trip`() {
        FinanceAccountScope.entries.forEach { scope ->
            val value = selection.copy(scope = scope)
            assertThat(FinanceAccountSelectionCodec.decode(FinanceAccountSelectionCodec.encode(value))).isEqualTo(value)
        }
    }

    @Test
    fun `empty custom selection round trips without becoming all`() {
        val empty = FinanceAccountSelection(scope = FinanceAccountScope.CUSTOM)
        assertThat(FinanceAccountSelectionCodec.decode(FinanceAccountSelectionCodec.encode(empty))).isEqualTo(empty)
    }

    @Test
    fun `malformed and unsupported settings fail closed`() {
        val empty = FinanceAccountSelection(scope = FinanceAccountScope.CUSTOM)
        assertThat(FinanceAccountSelectionCodec.decode("broken")).isEqualTo(empty)
        assertThat(
            FinanceAccountSelectionCodec.decode("""{"version":2,"scope":"ALL","groups":[],"customAccounts":[]}"""),
        ).isEqualTo(empty)
    }

    @Test
    fun `same account digits at different banks remain separate`() {
        val other = FinanceAccountKey("Bank B", "1234")
        val value = selection.copy(groups = selection.groups + (other to FinanceAccountGroup.OTHER))
        assertThat(FinanceAccountSelectionCodec.decode(FinanceAccountSelectionCodec.encode(value))).isEqualTo(value)
    }

    @Test
    fun `old saved selections without labels remain readable`() {
        val old = """{"version":1,"scope":"PERSONAL","groups":[],"customAccounts":[]}"""
        assertThat(FinanceAccountSelectionCodec.decode(old))
            .isEqualTo(FinanceAccountSelection(scope = FinanceAccountScope.PERSONAL))
    }

    @Test
    fun `display names and subtitles round trip without changing classification`() {
        val value =
            selection.copy(
                labels = mapOf(FinanceAccountScope.PERSONAL to FinanceScopeLabel("Personal", "Papa")),
            )
        val restored = FinanceAccountSelectionCodec.decode(FinanceAccountSelectionCodec.encode(value))
        assertThat(restored).isEqualTo(value)
        assertThat(restored.includes(personal)).isTrue()
        assertThat(restored.includes(business)).isFalse()
    }

    @Test
    fun `account subtitles are distinct and preserve scope and group labels`() {
        val other = FinanceAccountKey("Bank B", "1234")
        val value =
            selection.copy(
                labels = mapOf(FinanceAccountScope.PERSONAL to FinanceScopeLabel("Family", "Home")),
                accountLabels = mapOf(personal to "Self", business to "Mom", other to "Other"),
            )
        val restored = FinanceAccountSelectionCodec.decode(FinanceAccountSelectionCodec.encode(value))
        assertThat(restored).isEqualTo(value)
        assertThat(restored.includes(personal)).isTrue()
        assertThat(restored.includes(business)).isFalse()
        assertThat(restored.copy(scope = FinanceAccountScope.ALL).accountLabels).isEqualTo(value.accountLabels)
    }

    @Test
    fun `version one preferences with group labels still decode without account subtitles`() {
        val old =
            """{"version":1,"scope":"PERSONAL","groups":[],"customAccounts":[],"labels":[{"scope":"PERSONAL","title":"Family"}]}"""
        val restored = FinanceAccountSelectionCodec.decode(old)
        assertThat(restored.scope).isEqualTo(FinanceAccountScope.PERSONAL)
        assertThat(restored.labels).containsEntry(FinanceAccountScope.PERSONAL, FinanceScopeLabel("Family"))
        assertThat(restored.accountLabels).isEmpty()
    }

    @Test
    fun `repository instances over the same store retain selection`() =
        runBlocking {
            val store = InMemoryPreferencesDataStore()
            val repository = SettingsRepositoryImpl(store)
            assertThat(repository.financeAccountSelection.first()).isEqualTo(FinanceAccountSelection())
            val value = selection.copy(accountLabels = mapOf(personal to "Self", business to "Mom"))
            repository.setFinanceAccountSelection(value)
            assertThat(SettingsRepositoryImpl(store).financeAccountSelection.first()).isEqualTo(value)
        }
}
