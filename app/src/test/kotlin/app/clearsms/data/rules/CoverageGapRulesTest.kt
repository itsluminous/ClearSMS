package app.clearsms.data.rules

import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Rules added from a device coverage audit (scripts/audit_rule_coverage.py):
 * the highest-volume message shapes that fell through every bundled rule -
 * Amex card alerts, Paytm FASTag tolls and wallet payments, CRED card payments
 * and cashback, Cheq (Transcorp) UPI alerts, HDFC Bank card/UPI/SmartPay/
 * mandate notices, SBI Card spends and payments, CashKaro, Otipy and UHBVN.
 *
 * Every body here is SYNTHETIC: names, amounts, card tails, vehicle numbers,
 * references and VPAs were invented; only the message SHAPE is real.
 */
class CoverageGapRulesTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val engine = RuleEngine()
    private val anchor = LocalDate.of(2026, 12, 15)

    private val rules: List<RuleDefinition> by lazy {
        val file =
            listOf(
                File("src/main/assets/default_rules.json"),
                File("app/src/main/assets/default_rules.json"),
            ).firstOrNull { it.exists() }
        checkNotNull(file) { "default_rules.json not found" }
        json.decodeFromString(RuleDocument.serializer(), file.readText()).rules
    }

    private data class Case(
        val sender: String,
        val body: String,
        val ruleId: String,
        val category: Category,
        val subCategory: SubCategory,
        val extracted: Map<String, String> = emptyMap(),
        val typedKeys: Set<String> = emptySet(),
    )

    private val cases =
        listOf(
            Case(
                "AD-AMEXIN-S",
                "Alert: You've spent INR 1,234.50 on your AMEX card ** 71005 at DEMO STORE on 3 August 2026 at 09:15 PM IST. " +
                    "Call 18004190691 if this was not made by you.",
                "amex-spend-alert-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "1,234.50", "account_last4" to "1005", "merchant" to "DEMO STORE", "type" to "debit"),
            ),
            Case(
                "AD-MYAMEX",
                "A charge of INR 2,100.00 has been initiated on your American Express Card No. ***71005 at DEMO WALLET PG " +
                    "on 04/08/2026 at 10:05PM IST.",
                "amex-charge-initiated-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "2,100.00", "account_last4" to "1005", "merchant" to "DEMO WALLET PG"),
            ),
            Case(
                "QP-MYAMEX",
                "Dear Customer, your statement for AMEX Card **********71005 has been generated. " +
                    "Min payment Rs.250.00/total payment Rs.4,980.00 is due by 15/01/27.",
                "amex-stmt-02",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("account_last4" to "1005", "min_due" to "250.00", "total_due" to "4,980.00"),
                typedKeys = setOf("due_date", "total_due"),
            ),
            Case(
                "AD-MYAMEX",
                "Dear Cardmember,Your balance on American Express card ending in 71005 is 12,345.67 as of 01/08/2026. Thank you",
                "amex-balance-01",
                Category.IMPORTANT,
                SubCategory.BANK_ALERT,
                mapOf("account_last4" to "1005"),
            ),
            Case(
                "VM-IPAYTM",
                "Paid Rs 85.0 toll for HR00ZZ0000 at Demo Toll Plaza on 12 Aug 2026, 07:40 PM. " +
                    "TxnId: 000000000000000000000P.Updated Paytm Bal: Paytm Wallet- Rs 1000.00",
                "paytm-fastag-toll-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "85.0", "merchant" to "Demo Toll Plaza", "type" to "debit"),
            ),
            Case(
                "VM-IPAYTM",
                "Paid Rs.160.0 toll for MEXBPCPB1PG000000 at Demo Village. TxnId: 000000E000000000000000. " +
                    "Bal: Paytm Wallet- Rs 900. Query? http://m.p-y.tm/care",
                "paytm-fastag-toll-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "160.0", "merchant" to "Demo Village"),
            ),
            Case(
                "VM-IPAYTM",
                "Rs.120 paid to Demo Bakery by 98XXXX0000  on 7:05 PM. Paytm Transaction id: 00000000000. " +
                    "Queries? visit http://m.p-y.tm/care",
                "paytm-paid-to-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "120", "merchant" to "Demo Bakery", "type" to "debit"),
            ),
            Case(
                "JD-CREDIN",
                "Payment of INR 15000.00 was received for card number 12-3456 on 02-Dec-2026 and you have earned 15000 CRED coins. " +
                    "Payment will reflect in your credit card account in max 48 hours. ABCD123456 is your txn id.",
                "cred-cc-payment-02",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "15000.00", "account_last4" to "3456", "type" to "credit"),
            ),
            Case(
                "JD-CREDIN",
                "Congratulations! You won INR 5 cashback. We will deposit it into your credit card 1234-5678 in the next 3 days.",
                "cred-cashback-won-01",
                Category.IMPORTANT,
                SubCategory.GENERAL,
            ),
            Case(
                "AD-CREDIN",
                "Payment attempt of INR 9,999 for SBI credit card 1234-5678 on 10-Apr-2026 (order id DEMO1) failed. " +
                    "In rare cases, if any amount is debited, it will be refunded by your bank within 7 working days.",
                "cred-payment-failed-01",
                Category.IMPORTANT,
                SubCategory.BANK_ALERT,
            ),
            Case(
                "AX-CHEQIT",
                "You just paid DEMO MERCHANT of Rs 250.00 from your Cheq (Transcorp) account (UPI Ref no 000000000000 ). " +
                    "If this wasn't you, please call us on +91-0000000000 to report the transaction immediately - Team Terrafin",
                "cheq-upi-debit-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("merchant" to "DEMO MERCHANT", "amount" to "250.00", "type" to "debit"),
            ),
            Case(
                "AX-CHEQIT",
                "Your Cheq(Transcorp) account has just been credit with Rs 500.00 by Demo Sender (UPI Ref no 000000000000 ) - Team Terrafin",
                "cheq-upi-credit-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "500.00", "merchant" to "Demo Sender", "type" to "credit"),
            ),
            Case(
                "AX-CHEQIT",
                "Your payment attempt from your Cheq(Transcorp) account to DEMO SHOP for Rs 80.00 has failed due to " +
                    "TECHNICAL ISSUE (UPI Ref 000000000000 ) - Team Terrafin",
                "cheq-payment-failed-01",
                Category.IMPORTANT,
                SubCategory.BANK_ALERT,
            ),
            Case(
                "AX-CHEQIT",
                "Hey! Demo User Your Cheq bill amount of Rs 1200.00 becomes due on 2026-05-05T10:00. Pay now using Cheq App to avoid late Fee.",
                "cheq-bill-due-01",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("total_due" to "1200.00", "due_date" to "2026-05-05"),
                typedKeys = setOf("due_date"),
            ),
            Case(
                "VM-HDFCBK-S",
                "Txn Rs.349.00 On HDFC Bank Card 4321 At demo.shop@okhdfc by UPI 600000000000 On 05-12 " +
                    "Not You? Call 18002586161/SMS BLOCK CC 4321 to 7308080808",
                "hdfc-card-upi-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "349.00", "account_last4" to "4321", "type" to "debit"),
            ),
            Case(
                "VM-HDFCBK-S",
                "Spent Rs.799.00 On HDFC Bank Card 4321 At DEMO PAY INDIA On 2026-11-02:10:11:12.Not You? " +
                    "To Block+Reissue Call 18002586161/SMS BLOCK CC 4321 to 7308080808",
                "hdfc-card-spend-02",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "799.00", "account_last4" to "4321", "merchant" to "DEMO PAY INDIA"),
            ),
            Case(
                "VM-HDFCBK",
                "DEAR HDFCBANK CARDMEMBER, PAYMENT OF Rs. 25000.00 RECEIVED TOWARDS YOUR CREDIT CARD ENDING WITH 4321 ON 1-12-2026." +
                    "YOUR AVAILABLE LIMIT IS RS. 100000.00",
                "hdfc-cc-payment-02",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "25000.00", "account_last4" to "4321", "type" to "credit"),
            ),
            Case(
                "VM-HDFCBK",
                "HDFC Bank Credit Card XX4321 Statement: Total due: Rs.3,210.00 Min.due: Rs.170.00 Pay by 20-12-2026 " +
                    "View: https://example.invalid/s",
                "hdfc-cc-stmt-01",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("account_last4" to "4321", "total_due" to "3,210.00", "min_due" to "170.00", "due_date" to "20-12-2026"),
                typedKeys = setOf("due_date"),
            ),
            Case(
                "VM-HDFCBK",
                "UPDATE: Your BSE Limited bill of Rs. 5000.00 for BSE0000000000 is scheduled for payment via HDFC Bank SmartPay." +
                    "Please maintain sufficient balance.",
                "hdfc-smartpay-scheduled-01",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("total_due" to "5000.00"),
            ),
            Case(
                "VM-HDFCBK",
                "Alert: INR.199.00 will be debited on 10/01/2027 from HDFC Bank Card 4321 for Demo Subscription.. ID:abc123 " +
                    "Act:https://example.invalid/a",
                "hdfc-card-predebit-01",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("total_due" to "199.00", "due_date" to "10/01/2027", "account_last4" to "4321"),
                typedKeys = setOf("due_date"),
            ),
            Case(
                "VM-HDFCBK",
                "HDFC Bank: UPI Mandate cancelled for Rs 15000.00 towards Demo Limited Funds unblocked from A/c *4321 UMN abc@ybl",
                "hdfc-upi-mandate-cancelled-01",
                Category.IMPORTANT,
                SubCategory.BANK_ALERT,
            ),
            Case(
                "VM-HDFCLD",
                "HDFC Ltd. installment of Rs. 12345 twds Ac 00xx000 with UMRN DEMO0000000000000000 is being processed for " +
                    "ACH debit on 05-aug-26 from your bank account number 00xxx000.",
                "hdfc-ltd-ach-emi-01",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("total_due" to "12345"),
                typedKeys = setOf("due_date"),
            ),
            Case(
                "VM-SBICRD",
                "Rs.2,345.00 spent on your SBI Card ending with 8765 at DEMO ONLINE on 01/12/26. " +
                    "If this trxn. wasn't done by you, click https://example.invalid/d",
                "sbi-card-spent-02",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "2,345.00", "account_last4" to "8765", "merchant" to "DEMO ONLINE", "type" to "debit"),
            ),
            Case(
                "VM-SBICRD",
                "Dear SBI Cardholder, we have received the payment via NEFT of Rs.6,000.00 on 01-12-26 at 10:00:00." +
                    "Your available Credit Limit is Rs.150,000.00.",
                "sbi-card-payment-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "6,000.00", "type" to "credit"),
            ),
            Case(
                "VM-CSHKRO",
                "We just paid you Rs 410.5 Review us on https://example.invalid/r - CashKaro",
                "cashkaro-payout-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "410.5", "type" to "credit"),
            ),
            Case(
                "JK-CSHKRO",
                "Yay! We added Rs. 23.40 Cashback/Rewards for your Demo Store Transaction. Save More https://example.invalid/s",
                "cashkaro-earnings-01",
                Category.IMPORTANT,
                SubCategory.GENERAL,
            ),
            Case(
                "VM-OTIPYY",
                "Added Rs20 in your Otipy Wallet, expiring at 11PM today! Onion-Rs9/500gm Order Now- https://example.invalid/o",
                "otipy-wallet-promo-01",
                Category.PROMOTIONAL,
                SubCategory.OFFER,
            ),
            Case(
                "AD-UHBVNL",
                "BILL PAID AGAINST ACCOUNTNUMBER:0000000000 WITH AMOUNT:1234.00 MODE:Wallet RECEIPT NO:00000000 RECEIPT DATE:01/12/2026",
                "uhbvn-bill-paid-01",
                Category.IMPORTANT,
                SubCategory.TRANSACTION,
                mapOf("amount" to "1234.00", "type" to "debit"),
            ),
            Case(
                "VM-UHBVNL",
                "प्रिय ग्राहक, आपके बिजली कनेक्शन A/c No 0000000000 के बिल Rs 950 की देय तिथि है 20-12-2026 " +
                    "शुल्क से बचने के लिए समय पर भुगतान करें। -UHBVNL",
                "uhbvn-bill-due-hi-01",
                Category.IMPORTANT,
                SubCategory.BILL,
                mapOf("total_due" to "950", "due_date" to "20-12-2026"),
                typedKeys = setOf("due_date"),
            ),
        )

    @Test
    fun `each audited shape lands on its new rule with the expected extracts`() {
        for (case in cases) {
            val result = engine.evaluate(rules, case.sender, case.body, anchor)
            assertWithMessage(case.ruleId).that(result).isNotNull()
            assertWithMessage(case.ruleId).that(result!!.matchedRuleId).isEqualTo(case.ruleId)
            assertWithMessage(case.ruleId).that(result.category).isEqualTo(case.category)
            assertWithMessage(case.ruleId).that(result.subCategory).isEqualTo(case.subCategory)
            for ((key, value) in case.extracted) {
                assertWithMessage("${case.ruleId}.$key").that(result.extracted[key]).isEqualTo(value)
            }
            for (key in case.typedKeys) {
                assertWithMessage("${case.ruleId} typed $key").that(result.typed).containsKey(key)
            }
        }
    }

    @Test
    fun `failed payments never land on a transaction rule`() {
        val failed =
            listOf(
                "AX-CHEQIT" to
                    "Hey Demo User, your transaction attempt of Rs 300.00 at DEMO SHOP failed. Regards, Cheq",
                "AD-CREDIN" to
                    "Payment attempt of INR 12000.00 for card number 12-3456 on 20-Nov-2026 failed. " +
                    "In rare cases, if any amount is debited, it will be refunded to your bank account.",
            )
        for ((sender, body) in failed) {
            val result = engine.evaluate(rules, sender, body, anchor)
            assertWithMessage(body).that(result).isNotNull()
            assertWithMessage(body).that(result!!.subCategory).isNotEqualTo(SubCategory.TRANSACTION)
        }
    }

    @Test
    fun `an otp mentioning a card txn does not become an hdfc card transaction`() {
        val body = "OTP is 123456 for Txn Rs.349.00 On HDFC Bank Card 4321 At demo.shop@okhdfc by UPI. Do not share."
        val result = engine.evaluate(rules, "VM-HDFCBK", body, anchor)
        assertThat(result?.matchedRuleId).isNotEqualTo("hdfc-card-upi-01")
    }

    @Test
    fun `an aramex courier header never fires an amex card rule`() {
        val body = "Your SBI Card attempted via ARAMEX Reference #00000000000 Will be rescheduled delivery for next business day."
        val result = engine.evaluate(rules, "BZ-ARAMEX", body, anchor)
        assertThat(result?.matchedRuleId.orEmpty()).doesNotContain("amex-")
    }

    @Test
    fun `a paytm card due nudge is not mistaken for a toll payment`() {
        val body =
            "Payment of Rs 4500.00 is due today on your DEMO Bank Credit Card ending 1234. " +
                "Pay now at https://example.invalid on Paytm."
        val result = engine.evaluate(rules, "VM-IPAYTM", body, anchor)
        assertThat(result?.matchedRuleId).isNotEqualTo("paytm-fastag-toll-01")
    }
}
