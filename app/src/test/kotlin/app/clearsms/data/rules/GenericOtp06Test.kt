package app.clearsms.data.rules

import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.parser.RuleGuards
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/**
 * `generic-otp-06` carries the English wording that `vn-generic-otp-01`
 * used to read for every country ("Your OTP for login: 4821"). Once the
 * Vietnamese rules are scoped to `VN`, an Indian DLT sender no longer
 * reaches that rule, and without `generic-otp-06` such an OTP loses its
 * code. The new rule sits just below the Vietnamese OTP rules and is
 * narrower than the English branch it replaces, so a sender that still
 * reaches the Vietnamese rule (a Vietnamese one, or any sender that shows
 * no country) gets exactly the answer it got before.
 *
 * Every message and number here is synthetic.
 */
class GenericOtp06Test {
    private val json = Json { ignoreUnknownKeys = true }

    private fun bundledRules(): List<RuleDefinition> =
        json
            .decodeFromString(
                RuleDocument.serializer(),
                listOf(File("src/main/assets/default_rules.json"), File("app/src/main/assets/default_rules.json"))
                    .first { it.exists() }
                    .readText(),
            ).rules

    private val categorizer =
        MessageCategorizer(
            ruleEngine = RuleEngine(),
            senderIdLookup = SenderIdLookup { null },
            contactLookup = ContactLookup { false },
        )

    private fun categorize(
        sender: String,
        body: String,
        rules: List<RuleDefinition> = bundledRules(),
    ) = categorizer.categorize(sender, body, emptyList(), rules)

    private fun rule(id: String) = bundledRules().single { it.id == id }

    @Test
    fun `an Indian English OTP is read by generic-otp-06 once the Vietnamese rule is scoped`() {
        val result = categorize("AX-UNKBNK-S", "Your OTP for login: 4821. Do not share.")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("4821")
        assertThat(result.matchedRuleId).isEqualTo("generic-otp-06")
    }

    @Test
    fun `without generic-otp-06 that OTP loses its code`() {
        val result =
            categorize("AX-UNKBNK-S", "Your OTP for login: 4821. Do not share.", bundledRules().filter { it.id != "generic-otp-06" })
        assertThat(result.extracted["otp_code"]).isNull()
        assertThat(result.category).isNotEqualTo(Category.OTP)
    }

    @Test
    fun `a Vietnamese sender still gets the Vietnamese rule first`() {
        for (sender in listOf("BIDV", "TPBank", "+84901234567")) {
            val result = categorize(sender, "Your OTP for login: 4821. Do not share.")
            assertThat(result.matchedRuleId).isEqualTo("vn-generic-otp-01")
            assertThat(result.extracted["otp_code"]).isEqualTo("4821")
        }
    }

    @Test
    fun `it sits below every Vietnamese OTP rule and shares its priority with no rule`() {
        val rules = bundledRules()
        val otp06 = rules.single { it.id == "generic-otp-06" }
        val vietnameseOtp = rules.filter { it.id.startsWith("vn-generic-otp-") }
        assertThat(vietnameseOtp.map { it.priority }).containsExactly(50, 49, 48)
        assertThat(vietnameseOtp.all { it.priority > otp06.priority }).isTrue()
        // A tie would leave the winner to the asset's list order.
        assertThat(rules.filter { it.priority == otp06.priority }.map { it.id }).containsExactly("generic-otp-06")
        // Above the generic transaction rules it must not displace: nothing lives between it and the Vietnamese rules.
        assertThat(rules.filter { it.priority in (otp06.priority + 1)..49 && !it.id.startsWith("vn-generic-otp-") }).isEmpty()
    }

    @Test
    fun `it runs for everyone and stands down on a completed money movement`() {
        val otp06 = rule("generic-otp-06")
        assertThat(otp06.match.regions).isEmpty()
        assertThat(otp06.match.senderPattern).isNull()
        assertThat(otp06.match.guardsNone).containsExactly("completed_money_movement")
        assertThat(otp06.match.guardsNone.all(RuleGuards::isKnown)).isTrue()
        assertThat(otp06.action.category).isEqualTo("otp")
        assertThat(otp06.action.extract).containsExactly("otp_code", "$1")
    }

    /**
     * The new rule must never fire where the Vietnamese rule would not: then
     * any sender that still reaches the Vietnamese rule (which outranks it)
     * gets the old answer, and only senders the region gate turns away from
     * Vietnam can see a difference.
     */
    @Test
    fun `wherever generic-otp-06 matches, the Vietnamese rule matches too`() {
        val otp06 = Regex(rule("generic-otp-06").match.bodyPattern!!)
        val vietnamese = Regex(rule("vn-generic-otp-01").match.bodyPattern!!)
        val bodies =
            listOf(
                "Your OTP for login: 4821. Do not share.",
                "OTP to verify your mobile: 4821",
                "Your OTP (valid 5 min): 4821",
                "OTP for your order 12345: 4821",
                "Your OTP for login on 03-12-26 is: 4821",
                "Your OTP for txn of Rs.618.00 at SHOPCO: 4821",
                "Your OTP for txn of Rs. 618.00 at SHOPCO: 4821",
                "OTP for a/c no. 1234: 4821",
                "OTP for A/c No.XX1234: 4821",
                "OTP for Ref. 12345: 4821",
                "OTP for Ref. No. 12345: 4821",
                "Dear customer, OTP for e-mandate registration: 482913",
                "Your one-time OTP for net banking: 48291378. Do not share.",
                "OTP: 4821",
                "otp:4821",
                "Ma OTP la 482913",
                "OTP cua quy khach la 482913",
            )
        val matched = bodies.filter { otp06.containsMatchIn(it) }
        // Every body but the two Vietnamese wordings without a colon, so a pattern edit that drops one shows here.
        assertThat(matched).containsExactlyElementsIn(bodies.dropLast(2))
        for (body in bodies) assertThat(vietnamese.containsMatchIn(body)).isTrue()
    }

    /**
     * The shapes the Vietnamese rule's English branch misread for an Indian
     * sender, which the narrower rule does not repeat: the sentence ends
     * between "OTP" and the colon, the code runs past eight digits, or the
     * message is a completed debit that only warns about OTPs.
     */
    @Test
    fun `it does not read a helpline, a balance or a long reference as a code`() {
        val bodies =
            listOf(
                "Your Debit Card XX1234 is blocked as requested. Never share your OTP with anyone. Helpline: 18002586",
                "Never share OTP.Call: 18002586",
                "Never share OTP with anyone. Avl bal in A/c XX1234: 5000.00 on 03-12-26",
                "Bhai OTP aaya kya? Call me at: 1830",
                "Your OTP for login: 482913456",
                "Rs.500 debited from a/c XX1234 OTP not needed. Avl Bal: 12000",
                // An abbreviation's period lets the gap through only before a number or a masked account.
                "Bhai OTP aaya ya no. Call me at: 1830",
                "Your Debit Card XX1234 is blocked as requested, never share your OTP, Helpline No.: 18002586",
                "Never share OTP, Txn Ref. No: 48291345",
                "Bhai OTP aaya ya no. Xerox shop se call: 1830",
                // A word that merely ends in "no" or "rs" is no abbreviation, even before a number.
                "OTP at techno. 24x7 Call: 1830",
                "Never share OTP with others. 1800 Helpline: 18002586",
            )
        val otp06 = listOf(rule("generic-otp-06"))
        for (body in bodies) {
            assertThat(RuleEngine().evaluate(otp06, "AX-UNKBNK-S", body)).isNull()
        }
    }

    /** No sentence end between "OTP" and the colon: only the guard keeps this debit's balance from becoming a code. */
    @Test
    fun `the completed money movement guard alone stands it down`() {
        val otp06 = rule("generic-otp-06")
        val body = "A/c XX1234 Rs.500 debited on 03-12-26, never share OTP, Avl Bal: 12000"
        assertThat(RuleEngine().evaluate(listOf(otp06), "AX-UNKBNK-S", body)).isNull()
        val unguarded = otp06.copy(match = otp06.match.copy(guardsNone = emptyList()))
        assertThat(RuleEngine().evaluate(listOf(unguarded), "AX-UNKBNK-S", body)?.extracted?.get("otp_code")).isEqualTo("12000")
        val result = categorize("AX-UNKBNK-S", body)
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result.extracted["otp_code"]).isNull()
    }

    @Test
    fun `an Indian OTP with an abbreviation before the colon keeps its code`() {
        for (body in listOf(
            "Your OTP for txn of Rs. 618.00 at SHOPCO: 4821",
            "OTP for a/c no. 1234: 4821",
            "OTP for Ref. 12345: 4821",
            "OTP for Ref. No. 12345: 4821",
        )) {
            val result = categorize("AX-UNKBNK-S", body)
            assertThat(result.matchedRuleId).isEqualTo("generic-otp-06")
            assertThat(result.extracted["otp_code"]).isEqualTo("4821")
        }
    }

    /**
     * Accepted trade: any other period between "OTP" and the colon ends the
     * sentence, so a short code behind a domain name or an unlisted
     * abbreviation is not read for an Indian sender any more (the Vietnamese
     * rule read it before it was scoped). Pinned so the trade is visible.
     */
    @Test
    fun `an unlisted period before the colon stops the rule`() {
        for (body in listOf(
            "Your OTP for shopco.com login: 4821",
            "OTP for ShopCo Pvt. Ltd. login: 4821",
            "OTP for A/c No. ending 1234: 4821",
        )) {
            val result = categorize("AX-UNKBNK-S", body)
            assertThat(result.matchedRuleId).isNull()
            assertThat(result.extracted["otp_code"]).isNull()
        }
    }

    @Test
    fun `an Indian debit that warns about OTPs stays a transaction`() {
        val result = categorize("AX-UNKBNK-S", "Rs.500.00 debited from A/c XX1234 on 03-12-26. Never share OTP/PIN. Avl Bal: 12000.00")
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result.extracted["otp_code"]).isNull()
    }
}
