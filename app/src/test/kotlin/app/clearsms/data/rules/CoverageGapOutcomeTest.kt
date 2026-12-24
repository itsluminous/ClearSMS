package app.clearsms.data.rules

import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.CategorizationResult
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SenderInfo
import app.clearsms.domain.model.SubCategory
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Outcome checks for the coverage-audit rules, run through the whole
 * [MessageCategorizer] (rules, sender directory and invariants), not just
 * [RuleEngine]. Each case pins what the user sees - the category, the
 * sub-category and the OTP code - rather than which rule fired.
 *
 * Every body is SYNTHETIC: amounts, card tails, references and names are
 * invented. The fake directory mirrors the bundled directory's verdicts
 * for these senders (CREDIN, CSHKRO, OTIPYY and UHBVNL are filed as
 * promotional), because that is what the invariants have to overrule.
 */
class CoverageGapOutcomeTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val anchor = LocalDate.of(2026, 12, 15)

    private val rules: List<RuleDefinition> by lazy {
        val file =
            listOf(
                File("src/main/assets/default_rules.json"),
                File("app/src/main/assets/default_rules.json"),
            ).first { it.exists() }
        json.decodeFromString(RuleDocument.serializer(), file.readText()).rules
    }

    private val directory =
        mapOf(
            "AMEXIN" to Category.IMPORTANT,
            "MYAMEX" to Category.IMPORTANT,
            "HDFCBK" to Category.IMPORTANT,
            "SBICRD" to Category.PROMOTIONAL,
            "MYSBIC" to Category.PROMOTIONAL,
            "SBIMF" to Category.PROMOTIONAL,
            "CREDIN" to Category.PROMOTIONAL,
            "PAYTMM" to Category.PROMOTIONAL,
            "CSHKRO" to Category.PROMOTIONAL,
            "OTIPYY" to Category.PROMOTIONAL,
            "UHBVNL" to Category.PROMOTIONAL,
        )

    private val categorizer =
        MessageCategorizer(
            ruleEngine = RuleEngine(),
            senderIdLookup =
                SenderIdLookup { id ->
                    val core = id.uppercase().replace(Regex("^[A-Z]{2}-"), "").removeSuffix("-S")
                    directory[core]?.let { SenderInfo(core, it, null) }
                },
            contactLookup = ContactLookup { false },
        )

    private fun categorize(
        sender: String,
        body: String,
    ): CategorizationResult = categorizer.categorize(sender, body, emptyList(), rules, anchor)

    @Test
    fun `otp messages from the new senders keep their code`() {
        val otps =
            listOf(
                Triple(
                    "AD-AMEXIN-S",
                    "482913 is your One Time Password for your American Express Card ending 1005 for INR 2,500.00 " +
                        "at DEMO STORE. AMEX never asks for your OTP. Do not share it.",
                    "482913",
                ),
                Triple(
                    "AD-AMEXIN-S",
                    "Your limit settings have been updated on your Amex Card ending 1005. Use OTP 654321 to confirm.",
                    "654321",
                ),
                Triple("VM-IPAYTM-S", "Paytm login detected from a new device. If this was you, enter OTP 246810 to continue.", "246810"),
                Triple("VM-PAYTMM-S", "Paytm login detected from a new device. Your OTP is 778899.", "778899"),
                Triple(
                    "AX-CHEQIT-S",
                    "135790 is your OTP for the payment attempt of Rs 300.00 at DEMO SHOP. If the attempt failed, retry in the app.",
                    "135790",
                ),
                Triple(
                    "AD-CREDIN-S",
                    "Payment attempt of INR 500 for DEMO credit card 1234 failed. Retry using OTP 445566 on CRED app.",
                    "445566",
                ),
                Triple("VM-HDFCBK-S", "UPI-Mandate Created for Rs 500.00 To DEMO OTT. OTP 998877 to authorise.", "998877"),
                Triple(
                    "VM-HDFCBK-S",
                    "Reward Points credited to your HDFC Bank Credit Card ending 4321. Redeem using OTP 112244",
                    "112244",
                ),
            )
        for ((sender, body, code) in otps) {
            val result = categorize(sender, body)
            assertWithMessage(body).that(result.category).isEqualTo(Category.OTP)
            assertWithMessage(body).that(result.extracted["otp_code"]).isEqualTo(code)
        }
    }

    @Test
    fun `promotions near the new shapes stay promotional`() {
        val promos =
            listOf(
                "VM-CSHKRO-S" to "Get Rs 500 Cashback/Rewards for your first DEMO order via CashKaro! Shop now https://example.invalid/s",
                "VM-OTIPYY-S" to "Added Rs20 in your Otipy Wallet, expiring at 11PM today! Order Now- https://example.invalid/o",
            )
        for ((sender, body) in promos) {
            assertWithMessage(body).that(categorize(sender, body).category).isEqualTo(Category.PROMOTIONAL)
        }
        val bait = "You won a mystery reward! Claim now to see if we will deposit up to Rs 1000 into your credit card. Offer ends tonight."
        assertWithMessage(bait).that(categorize("JD-CREDIN-S", bait).category).isNotEqualTo(Category.IMPORTANT)
    }

    @Test
    fun `an sbi mutual fund payment is never booked to the sbi card account`() {
        val body = "Dear Investor, we have received the payment of Rs.6,000.00 for SIP. Your available limit for top-up is Rs 0"
        assertWithMessage(body).that(categorize("VM-SBIMF-S", body).extracted["bank"]).isNotEqualTo("SBI")
    }

    @Test
    fun `a paytm money login notice is not filed as a paytm wallet security alert`() {
        val body = "Paytm detected a login to your account from a new device. If this was not you, call the number in the app."
        assertWithMessage(body).that(categorize("VM-PAYTMM-S", body).subCategory).isNotEqualTo(SubCategory.BANK_ALERT)
    }

    @Test
    fun `rules without a fixture in the shape test land where intended`() {
        data class Shape(
            val sender: String,
            val body: String,
            val category: Category,
            val sub: SubCategory,
            val type: String? = null,
        )
        val shapes =
            listOf(
                Shape(
                    "AD-AMEXIN-S",
                    "Thank you for making a payment of INR 4,980.00 towards your Amex Card ending 1005. It will reflect in 24 hours.",
                    Category.IMPORTANT,
                    SubCategory.TRANSACTION,
                    "credit",
                ),
                Shape(
                    "AD-AMEXIN-S",
                    "Your limit settings have been updated on your Amex Card ending 1005. Call the number on your card if this was not you.",
                    Category.IMPORTANT,
                    SubCategory.BANK_ALERT,
                ),
                Shape(
                    "VM-IPAYTM-S",
                    "Rs 500 transferred to 9000000000 from your Paytm Wallet. Updated Balance: Rs 1500. TxnId 000000000000",
                    Category.IMPORTANT,
                    SubCategory.TRANSACTION,
                    "debit",
                ),
                Shape(
                    "VM-IPAYTM-S",
                    "Paytm detected a login to your account from a new device. If this was not you, call the number in the app.",
                    Category.IMPORTANT,
                    SubCategory.BANK_ALERT,
                ),
                Shape(
                    "VM-HDFCBK-S",
                    "Reward Points Credited: 250 To HDFC Bank Credit Card XX4321 on 01-12-26.",
                    Category.IMPORTANT,
                    SubCategory.GENERAL,
                ),
                Shape(
                    "VM-HDFCBK-S",
                    "HDFC Bank: UPI-Mandate Created for Rs 149.00 To DEMO OTT Frequency: Monthly UMN demo@ybl",
                    Category.IMPORTANT,
                    SubCategory.BANK_ALERT,
                ),
                Shape(
                    "VM-HDFCBK-S",
                    "SmartPay reminder: Maintain balance for bill payment of Rs. 900.00 for DEMO000000 from Account on 10-Jan-27.",
                    Category.IMPORTANT,
                    SubCategory.BILL,
                ),
                Shape(
                    "VM-SBICRD-S",
                    "You have successfully logged in to your SBI Credit Card online account on 01-12-26. Not you? Call the number on your card.",
                    Category.IMPORTANT,
                    SubCategory.BANK_ALERT,
                ),
                Shape(
                    "VM-OTIPYY-S",
                    "Your order #123456 from Demo Farm (powered by OTIPY) of total value Rs 345 is confirmed. Delivery tomorrow 7-9 AM.",
                    Category.IMPORTANT,
                    SubCategory.DELIVERY,
                ),
                Shape(
                    "VM-UHBVNL-S",
                    "Dear Consumer, Power Supply is currently affected in your area due to a fault. Restoration expected by 6 PM. -UHBVNL",
                    Category.IMPORTANT,
                    SubCategory.GENERAL,
                ),
            )
        for (shape in shapes) {
            val result = categorize(shape.sender, shape.body)
            assertWithMessage(shape.body).that(result.category).isEqualTo(shape.category)
            assertWithMessage(shape.body).that(result.subCategory).isEqualTo(shape.sub)
            shape.type?.let { assertWithMessage(shape.body).that(result.extracted["type"]).isEqualTo(it) }
        }
    }
}
