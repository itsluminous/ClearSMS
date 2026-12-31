package app.clearsms.data.rules

import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/**
 * Coverage for a batch of reported SBI UPI and Delhivery shapes that fell
 * through the rule set: a Delhivery "share OTP" delivery code swallowed by
 * the tracking rule, SBI UPI "debited by ... trf to" alerts (bare amount,
 * no currency marker), UPI LITE top-ups, NEFT credits that name the
 * remitter, NACH mandate debits, debit-card spends worded "transaction
 * number N ... done at <terminal>" (only the balance was read before), and
 * account holds (a lien created/removed, which must stay a bank alert and
 * never a transaction). Every message here is SYNTHETIC - shapes only, with
 * placeholder account tails, amounts, references, names and UPI handles.
 */
class SbiUpiAndDeliveryOtpDefectsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val engine = RuleEngine()

    private val rules: List<RuleDefinition> by lazy {
        val file =
            listOf(
                File("src/main/assets/default_rules.json"),
                File("app/src/main/assets/default_rules.json"),
            ).firstOrNull { it.exists() }
        checkNotNull(file) { "default_rules.json not found" }
        json.decodeFromString(RuleDocument.serializer(), file.readText()).rules
    }

    private fun evaluate(
        sender: String,
        body: String,
    ) = engine.evaluate(rules, sender, body)

    @Test
    fun `delhivery share-otp is surfaced as an otp, not a tracking update`() {
        val result =
            evaluate(
                "VK-DLHVRY-S",
                "To DELIVER SAMPLE ITEM from SAMPLE SHIPPER (AWB 10000000000001), " +
                    "share OTP 4821. Track@ https://www.delhivery.com -Delhivery",
            )
        assertThat(result?.matchedRuleId).isEqualTo("delhivery-otp-01")
        assertThat(result?.category).isEqualTo(Category.OTP)
        assertThat(result?.subCategory).isEqualTo(SubCategory.OTP)
        assertThat(result?.extracted?.get("otp_code")).isEqualTo("4821")
    }

    @Test
    fun `sbi upi debit to a vpa is a debit with the handle as merchant`() {
        val result =
            evaluate(
                "JD-SBIUPI-S",
                "Dear UPI user A/C X1234 debited by 100.00 on date 01Jan27 trf to 9000000000@ybl " +
                    "Refno 100000000001 If not u? call-1800111109 for other services-18001234-SBI",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-upi-debit-01")
        assertThat(result?.category).isEqualTo(Category.IMPORTANT)
        assertThat(result?.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result?.extracted?.get("account_last4")).isEqualTo("1234")
        assertThat(result?.extracted?.get("amount")).isEqualTo("100.00")
        assertThat(result?.extracted?.get("merchant")).isEqualTo("9000000000@ybl")
        assertThat(result?.extracted?.get("reference")).isEqualTo("100000000001")
        assertThat(result?.extracted?.get("type")).isEqualTo("debit")
    }

    @Test
    fun `sbi upi debit to a named payee is a debit with the name as merchant`() {
        val result =
            evaluate(
                "JD-SBIUPI-S",
                "Dear UPI user A/C X1234 debited by 50.00 on date 01Jan27 trf to SAMPLE PAYEE " +
                    "Refno 100000000003 If not u? call-1800111109 for other services-18001234-SBI",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-upi-debit-01")
        assertThat(result?.extracted?.get("amount")).isEqualTo("50.00")
        assertThat(result?.extracted?.get("merchant")).isEqualTo("SAMPLE PAYEE")
        assertThat(result?.extracted?.get("type")).isEqualTo("debit")
    }

    @Test
    fun `sbi upi lite top-up is a debit labelled upi lite top-up`() {
        val result =
            evaluate(
                "JD-SBIUPI-S",
                "Dear User UPI LITE Top-up on SBI Rs.500.00 is successful. Ref No 100000000002. " +
                    "If not done by u, call 18001234 -SBI",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-upi-lite-topup-01")
        assertThat(result?.category).isEqualTo(Category.IMPORTANT)
        assertThat(result?.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result?.extracted?.get("amount")).isEqualTo("500.00")
        assertThat(result?.extracted?.get("reference")).isEqualTo("100000000002")
        assertThat(result?.extracted?.get("merchant")).isEqualTo("UPI LITE Top-up")
        assertThat(result?.extracted?.get("type")).isEqualTo("debit")
    }

    @Test
    fun `sbi neft credit names the remitter as merchant`() {
        val result =
            evaluate(
                "VM-SBIINB-S",
                "Dear Customer, INR 1,000.00 credited to your A/c No XX1234 on 01/01/2027 through NEFT " +
                    "with UTR SAMPLEUTR000001 by SAMPLE REMITTER, INFO: BATCHID:0001-SBI",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-neft-credit-01")
        assertThat(result?.category).isEqualTo(Category.IMPORTANT)
        assertThat(result?.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result?.extracted?.get("amount")).isEqualTo("1,000.00")
        assertThat(result?.extracted?.get("account_last4")).isEqualTo("1234")
        assertThat(result?.extracted?.get("merchant")).isEqualTo("SAMPLE REMITTER")
        assertThat(result?.extracted?.get("type")).isEqualTo("credit")
    }

    @Test
    fun `a plain sbi credit without neft wording still falls to the generic credit rule`() {
        val result =
            evaluate(
                "VM-SBIINB-S",
                "INR 1,200.00 credited to your a/c no XX4321 on 01-01-27",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-credit-01")
        assertThat(result?.extracted?.get("amount")).isEqualTo("1,200.00")
    }

    @Test
    fun `sbi debit card spend is a debit with amount card tail and balance`() {
        val result =
            evaluate(
                "SBIPSG",
                "Dear Customer, transaction number 100000000001 for Rs.1,499.00 by SBI Debit Card X4321 " +
                    "done at 10000001 on 01Jan27 at 10:00:00. Your updated available balance is Rs.5,000.00. " +
                    "If not done by you, call to block card.",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-debit-card-spend-01")
        assertThat(result?.category).isEqualTo(Category.IMPORTANT)
        assertThat(result?.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result?.extracted?.get("amount")).isEqualTo("1,499.00")
        assertThat(result?.extracted?.get("account_last4")).isEqualTo("4321")
        assertThat(result?.extracted?.get("balance")).isEqualTo("5,000.00")
        assertThat(result?.extracted?.get("reference")).isEqualTo("100000000001")
        assertThat(result?.extracted?.get("type")).isEqualTo("debit")
    }

    @Test
    fun `sbi hold created is a bank alert and never a transaction`() {
        val result =
            evaluate(
                "VM-SBIINB-S",
                "Dear Customer, hold for INR 1,000.00 created in deposit Ac XXXXX271234 on 01/01/27. " +
                    "If not consented, pl contact branch-SBI",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-hold-01")
        assertThat(result?.category).isEqualTo(Category.IMPORTANT)
        assertThat(result?.subCategory).isEqualTo(SubCategory.BANK_ALERT)
        assertThat(result?.extracted?.get("amount")).isEqualTo("1,000.00")
        assertThat(result?.extracted?.get("account_last4")).isEqualTo("1234")
        // A lien is not a money movement: no transaction type is extracted.
        assertThat(result?.extracted?.get("type")).isNull()
    }

    @Test
    fun `sbi hold removed is a bank alert`() {
        val result =
            evaluate(
                "VM-SBIINB-S",
                "Dear customer, hold for Rs. 1,000.00 has been removed from account no. XXXXX271234. " +
                    "If not requested, please contact your branch-SBI",
            )
        assertThat(result?.matchedRuleId).isEqualTo("sbi-hold-01")
        assertThat(result?.subCategory).isEqualTo(SubCategory.BANK_ALERT)
        assertThat(result?.extracted?.get("amount")).isEqualTo("1,000.00")
        assertThat(result?.extracted?.get("account_last4")).isEqualTo("1234")
        assertThat(result?.extracted?.get("type")).isNull()
    }
}
