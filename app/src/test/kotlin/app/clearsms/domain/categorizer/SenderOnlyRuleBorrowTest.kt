package app.clearsms.domain.categorizer

import app.clearsms.data.rules.RuleAction
import app.clearsms.data.rules.RuleDefinition
import app.clearsms.data.rules.RuleEngine
import app.clearsms.data.rules.RuleMatch
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.rules.SenderRule
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The phone-number gate on a sender-only user rule, with hand-built rules:
 * a bundled rule that names the number is borrowed, a generic one is not.
 * All values synthetic.
 */
class SenderOnlyRuleBorrowTest {
    private val categorizer = MessageCategorizer(RuleEngine(), { null }, { false })
    private val number = "+15550001111"
    private val userRule = SenderRule.definition(number, "personal", id = "user_num")
    private val body = "Payment of Rs 40.00 noted for the demo club."

    private val namedRule =
        RuleDefinition(
            id = "demo-club-01",
            name = "demo club",
            priority = 200,
            match = RuleMatch(senderPattern = "15550001111", bodyPattern = "(?i)Rs\\s*([\\d.]+)"),
            action = RuleAction(category = "important", subCategory = "transaction", extract = mapOf("amount" to "$1", "type" to "debit")),
        )

    private val genericRule =
        RuleDefinition(
            id = "generic-demo-01",
            name = "generic demo",
            priority = 100,
            match = RuleMatch(bodyPattern = "(?i)Rs\\s*([\\d.]+)"),
            action = RuleAction(category = "important", subCategory = "recharge", extract = mapOf("amount" to "$1", "type" to "debit")),
        )

    @Test
    fun `a rule that names the number is borrowed`() {
        val result = categorizer.categorize(number, body, listOf(userRule), listOf(namedRule, genericRule))
        assertThat(result.category).isEqualTo(Category.PERSONAL)
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result.detailRuleId).isEqualTo("demo-club-01")
        assertThat(result.extracted["amount"]).isEqualTo("40.00")
    }

    @Test
    fun `a generic rule is not borrowed for a trusted number`() {
        val result = categorizer.categorize(number, body, listOf(userRule), listOf(genericRule))
        assertThat(result.category).isEqualTo(Category.PERSONAL)
        assertThat(result.subCategory).isNull()
        assertThat(result.detailRuleId).isNull()
        assertThat(result.extracted).isEmpty()
    }
}
