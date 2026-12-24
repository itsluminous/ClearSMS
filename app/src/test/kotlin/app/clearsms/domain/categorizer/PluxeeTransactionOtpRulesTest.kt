package app.clearsms.domain.categorizer

import app.clearsms.data.rules.RuleDocument
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SenderInfo
import app.clearsms.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/**
 * A Pluxee meal-card authorisation OTP shaped "The OTP for your transaction
 * amount of Rs. X at <merchant> is NNNNNN. Pluxee" was filed as an IMPORTANT
 * service update instead of an OTP. The body-less `pluxee-info-01` sender
 * catch-all (priority 200) claimed every Pluxee message before the generic
 * OTP rules (priority <= 55) were tried, and none of those generic rules
 * reads a code that comes after "OTP for <purpose> is".
 *
 * The fix is a Pluxee-scoped OTP rule (`pluxee-otp-01`, priority 310) that
 * claims the code before the catch-all and the Pluxee money rules. It only
 * reads a code from a clause that STARTS with the OTP ("The OTP for ... is
 * N", "Your OTP is N", "OTP: N"), so a "never share your OTP" advisory can
 * never lend its anchor to a later figure, and it stands down on any
 * completed-money verb. The catch-all itself is unchanged, so a Pluxee
 * notice that merely warns about OTPs stays IMPORTANT.
 *
 * All fixtures are SYNTHETIC - codes, amounts and merchants are made up.
 */
class PluxeeTransactionOtpRulesTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun bundledRules() =
        json
            .decodeFromString(
                RuleDocument.serializer(),
                listOf(
                    File("src/main/assets/default_rules.json"),
                    File("app/src/main/assets/default_rules.json"),
                ).first { it.exists() }
                    .readText(),
            ).rules

    /**
     * Full categorizer with the bundled directory's real stance mirrored:
     * both the Pluxee and the Sodexo headers are filed as promotional.
     */
    private fun categorize(
        sender: String,
        body: String,
    ) = MessageCategorizer(
        ruleEngine = RuleEngine(),
        senderIdLookup = SenderIdLookup { SenderInfo(name = "Pluxee", category = Category.PROMOTIONAL, sub = null) },
        contactLookup = ContactLookup { false },
    ).categorize(
        sender = sender,
        body = body,
        userRules = emptyList(),
        builtinRules = bundledRules(),
    )

    private val pluxeeOtp =
        "The OTP for your transaction amount of Rs. 71 at COMPASS IN is 731905. Pluxee"

    @Test
    fun `pluxee transaction otp categorizes as OTP with the code extracted`() {
        val result = categorize("VM-PLUXEE-S", pluxeeOtp)
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.matchedRuleId).isEqualTo("pluxee-otp-01")
        assertThat(result.subCategory).isNotEqualTo(SubCategory.TRANSACTION)
        assertThat(result.extracted["otp_code"]).isEqualTo("731905")
        assertThat(result.extracted).doesNotContainKey("amount")
        assertThat(result.extracted).doesNotContainKey("type")
    }

    @Test
    fun `the same otp from the legacy sodexo header is an OTP too`() {
        val result = categorize("AD-SODEXO", pluxeeOtp)
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("731905")
    }

    @Test
    fun `plain pluxee otp shapes are claimed by the pluxee rule`() {
        for ((body, code) in listOf(
            "Your OTP is 482913 to reset your Pluxee card PIN. Do not share it." to "482913",
            "OTP: 4821 to verify your Pluxee app login." to "4821",
            "Dear user, your Pluxee OTP is 5307. Do not share it." to "5307",
            "For successful registration, your OTP is 654459. Pluxee" to "654459",
            // Authorisations whose wording the bill / claim rules also read.
            "Your OTP for reimbursement bill for Rs. 71 is 654459. Pluxee" to "654459",
            "Your OTP for reimbursement claim of Rs. 71 is 654459. Pluxee" to "654459",
            "The OTP for your transaction amount of Rs. 1,250.50 at COMPASS IN is 731905. Pluxee" to "731905",
            // Future-tense money words describe what the OTP authorises.
            "The OTP for your transaction amount of Rs. 71 to be debited from your Meal Wallet is 654459. Pluxee" to "654459",
            "The OTP for Rs. 71 that will be credited to your Meal Wallet is 654459. Pluxee" to "654459",
            "The OTP for your transaction amount of Rs. 71 will get debited from your Meal Wallet is 654459. Pluxee" to "654459",
            "The OTP for your transaction amount of Rs. 71 will be auto-debited from your Meal Wallet is 654459. Pluxee" to "654459",
            "The OTP for Rs. 71 that will be automatically credited to your Meal Wallet is 654459. Pluxee" to "654459",
            "The OTP for Rs. 71 that will get fully refunded is 654459. Pluxee" to "654459",
        )) {
            val result = categorize("VM-PLUXEE-S", body)
            assertThat(result.category).isEqualTo(Category.OTP)
            assertThat(result.extracted["otp_code"]).isEqualTo(code)
        }
    }

    @Test
    fun `a pluxee notice that only warns about OTPs stays IMPORTANT`() {
        // No code: the catch-all still claims it, for either header, so a
        // wallet security notice never falls to Unknown or the directory's
        // promotional entry.
        for (sender in listOf("VM-PLUXEE-S", "AD-SODEXO")) {
            val result =
                categorize(
                    sender,
                    "Your Meal Wallet balance is currently unavailable. Never share your OTP with anyone.",
                )
            assertThat(result.category).isEqualTo(Category.IMPORTANT)
            assertThat(result.matchedRuleId).isEqualTo("pluxee-info-01")
            assertThat(result.extracted).doesNotContainKey("otp_code")
        }
    }

    @Test
    fun `an otp advisory beside a figure is never read as a code`() {
        for (body in listOf(
            // Advisory and a bare balance in the same sentence.
            "Never share your OTP for any reason, your Meal Wallet bal is 4500. Pluxee",
            "Do not share OTP for any request, available limit is 45000. Pluxee",
            // Advisory, then a figure in the next sentence.
            "Never share your OTP for any transaction. Your Meal A/c bal is 482913 points. Pluxee",
            // A validity line, then a reference.
            "Your OTP for login is valid for 10 minutes. Ref 482913. Pluxee",
            // Advisory, then another numbered field after a clause break.
            "Never share your OTP for security; your Pluxee Card dispatch reference is 654459.",
            "Never share your OTP for security your Pluxee Card dispatch reference is 654459.",
            "Never share OTP for card dispatch, your tracking is 654459. Pluxee",
            "Do not share your OTP for card 5919 rewards your points total is 4500. Pluxee",
        )) {
            val result = categorize("VM-PLUXEE-S", body)
            assertThat(result.matchedRuleId).isNotEqualTo("pluxee-otp-01")
            assertThat(result.extracted).doesNotContainKey("otp_code")
        }
    }

    @Test
    fun `a completed pluxee money movement that quotes an otp is never claimed as an OTP`() {
        for (body in listOf(
            "Rs.180.00 was spent from your Meal A/c 5919 at COMPASS IND on 07-08-2026. " +
                "Meal A/c bal is Rs.2020.00. Your OTP is 482913, never share it.",
            "Your Pluxee Card has been successfully credited with Rs.1500 towards Meal Wallet. " +
                "Your OTP is 482913, never share it.",
            "Rs.500 debited from your Meal Wallet at COMPASS IN. Your OTP is 482913, never share it.",
        )) {
            val result = categorize("VD-PLUXEE-S", body)
            assertThat(result.matchedRuleId).isNotEqualTo("pluxee-otp-01")
            assertThat(result.category).isEqualTo(Category.IMPORTANT)
            assertThat(result.extracted).doesNotContainKey("otp_code")
        }
    }

    @Test
    fun `pluxee wallet credit and meal card spend keep their transaction rules`() {
        val credit =
            categorize(
                "VD-PLUXEE-S",
                "Your Pluxee Card has been successfully credited with Rs.1500 towards Meal Wallet " +
                    "on Sat Aug 08 2026 01:20:51. Your current Meal Wallet balance is Rs.1500.00.",
            )
        assertThat(credit.matchedRuleId).isEqualTo("pluxee-wallet-credit-01")
        assertThat(credit.subCategory).isEqualTo(SubCategory.TRANSACTION)

        val spend =
            categorize(
                "VD-PLUXEE-S",
                "Rs.180.00 was spent from your Meal A/c 5919 at COMPASS IND on 07-08-2026. " +
                    "Meal A/c bal is Rs.2020.00.",
            )
        assertThat(spend.matchedRuleId).isEqualTo("sodexo-meal-spend-01")
        assertThat(spend.subCategory).isEqualTo(SubCategory.TRANSACTION)
    }

    @Test
    fun `a pluxee service update without an otp still lands on the catch-all`() {
        val result =
            categorize(
                "VM-PLUXEE-S",
                "Your Pluxee Card has been dispatched and will reach you in 5 working days. Pluxee",
            )
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
        assertThat(result.matchedRuleId).isEqualTo("pluxee-info-01")
    }

    @Test
    fun `pluxee otp rule is mirrored identically in the rules directory master`() {
        val master =
            File(
                listOf("../rules", "rules").first { File(it).isDirectory },
                "india/wallets/pluxee.json",
            )
        val masterRules = json.decodeFromString(RuleDocument.serializer(), master.readText()).rules
        val bundled = bundledRules().associateBy { it.id }
        for (rule in masterRules) {
            assertThat(bundled[rule.id]).isEqualTo(rule)
        }
        assertThat(masterRules.map { it.id }).contains("pluxee-otp-01")
    }
}
