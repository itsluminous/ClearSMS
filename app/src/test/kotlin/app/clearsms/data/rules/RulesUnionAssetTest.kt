package app.clearsms.data.rules

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import java.io.File

/**
 * The bundled asset `app/src/main/assets/default_rules.json` must be exactly
 * the union of every rule document under the `rules/` tree (docs/adding-rules.md,
 * step 7): no rule missing, none extra, none edited in only one place.
 */
class RulesUnionAssetTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun asset(): File =
        listOf(
            File("src/main/assets/default_rules.json"),
            File("app/src/main/assets/default_rules.json"),
        ).first { it.exists() }

    private fun rulesRoot(): File = listOf(File("../rules"), File("rules")).first { it.isDirectory }

    @Test
    fun `bundled asset is exactly the union of the rules directory`() {
        val masterRules =
            rulesRoot()
                .walkTopDown()
                .filter { it.isFile && it.extension == "json" }
                .filter { json.parseToJsonElement(it.readText()).jsonObject.containsKey("rules") }
                .flatMap { json.decodeFromString(RuleDocument.serializer(), it.readText()).rules }
                .toList()
        assertThat(masterRules.map { it.id }).containsNoDuplicates()

        val bundled = json.decodeFromString(RuleDocument.serializer(), asset().readText()).rules
        assertThat(bundled.map { it.id }).containsNoDuplicates()

        assertThat(bundled.associateBy { it.id }).isEqualTo(masterRules.associateBy { it.id })
    }
}
