package app.clearsms.data.rules

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Top-level rules document: `{"version": "1.0", "rules": [...]}`. */
@Serializable
data class RuleDocument(
    val version: String,
    val rules: List<RuleDefinition> = emptyList(),
)

/** A single categorization rule as found in bundled or user rules JSON. */
@Serializable
data class RuleDefinition(
    val id: String,
    val name: String? = null,
    val priority: Int = 0,
    val match: RuleMatch = RuleMatch(),
    val action: RuleAction,
    @SerialName("contributed_by") val contributedBy: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

/** Matching conditions; all present conditions must hold for the rule to fire. */
@Serializable
data class RuleMatch(
    @SerialName("sender_pattern") val senderPattern: String? = null,
    @SerialName("body_pattern") val bodyPattern: String? = null,
    @SerialName("body_must_contain") val bodyMustContain: List<String> = emptyList(),
    @SerialName("body_must_not_contain") val bodyMustNotContain: List<String> = emptyList(),
    /**
     * Ids of named guards (guard library or rule-guard extensions) that must
     * ALL be absent from the body: the rule does not apply if any listed
     * guard matches. A rule referencing an unknown guard id is skipped and
     * logged at evaluation - applying it without its veto would be worse.
     */
    @SerialName("guards_none") val guardsNone: List<String> = emptyList(),
    /**
     * ISO 3166-1 alpha-2 codes of the countries the rule is written for
     * (`["PK"]`). Empty - the default, and what every rule without the
     * field gets - means the rule runs for everyone, exactly as before the
     * field existed. A non-empty list scopes the rule: it is skipped for a
     * message whose SENDER shows it comes from another country (an Indian
     * `XX-ABCDEF` header, or an international `+`/`00` number) - see
     * [SenderCountry]. A sender that shows no country runs every rule, and
     * a rule that files Spam or flags a scam is never skipped.
     */
    val regions: List<String> = emptyList(),
)

/** Effect of a matching rule: target category and values to extract. */
@Serializable
data class RuleAction(
    val category: String,
    @SerialName("sub_category") val subCategory: String? = null,
    /** Values to extract; `$N` placeholders refer to `body_pattern` capture groups. */
    val extract: Map<String, String> = emptyMap(),
    /**
     * Explicit extract types, overriding the type inferred from the extract
     * key (see [RuleEngine]'s inference table). Values are one of `amount`,
     * `date`, `merchant`, `transaction_type`, `text`. Only needed where
     * inference is wrong or ambiguous - well-known keys such as `amount` or
     * `due_date` type themselves.
     */
    @SerialName("extract_types") val extractTypes: Map<String, String> = emptyMap(),
    val notification: String? = null,
)
