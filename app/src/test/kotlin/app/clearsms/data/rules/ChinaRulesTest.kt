package app.clearsms.data.rules

import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/**
 * Guards for the China rules under `rules/china`.
 *
 * Every sender, code, card tail and amount here is invented. Each test pins
 * the rule that must win, because several patterns overlap on purpose:
 *
 * - `cn-otp-*` (496-500) sits above every other China rule so a code is
 *   never swallowed by a bank alert or a marketing rule;
 * - `cn-bank-bill-*` (479/480) claims statements before the transaction
 *   rules (459-470), which also veto statement wording;
 * - the transaction rules are split into debit and credit, so Finance gets a
 *   typed transaction;
 * - the government rules (306-311) sit below the bank rules, so a bank
 *   message that quotes the housing fund or an anti-fraud footer stays a
 *   transaction.
 *
 * The cross-region checks at the end run the whole bundled set: the China
 * rules must leave other countries' messages exactly where they were.
 */
class ChinaRulesTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun bundledRules(): List<RuleDefinition> {
        val file =
            listOf(
                File("src/main/assets/default_rules.json"),
                File("app/src/main/assets/default_rules.json"),
            ).firstOrNull { it.exists() }
        checkNotNull(file) { "default_rules.json asset not found" }
        return json.decodeFromString(RuleDocument.serializer(), file.readText()).rules
    }

    private fun categorizer() =
        MessageCategorizer(
            ruleEngine = RuleEngine(),
            senderIdLookup = SenderIdLookup { null },
            contactLookup = ContactLookup { false },
        )

    private fun categorize(
        sender: String,
        body: String,
        rules: List<RuleDefinition> = bundledRules(),
    ) = categorizer().categorize(
        sender = sender,
        body = body,
        userRules = emptyList(),
        builtinRules = rules,
    )

    // ---- Verification codes ----

    @Test
    fun `keyword before code is filed as OTP with the code extracted`() {
        val result = categorize("1069000001", "【某地图】验证码：4821，5分钟内有效。")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-01")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("4821")
    }

    @Test
    fun `code before keyword is filed as OTP with the code extracted`() {
        val result = categorize("1069000002", "123456 是您的验证码，请勿泄露给他人。")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-02")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("123456")
    }

    @Test
    fun `wechat security verification keeps a two digit code`() {
        val result = categorize("1069000003", "微信安全验证12，请勿转发给他人。")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-06")
        assertThat(result.extracted["otp_code"]).isEqualTo("12")
    }

    @Test
    fun `a bank's own number in a warning is not read as a code`() {
        val result = categorize("95533", "【某银行】95533提醒您：任何人索要验证码都是诈骗。")
        assertThat(result.category).isNotEqualTo(Category.OTP)
    }

    @Test
    fun `a year after the code keyword is not read as a code`() {
        val result = categorize("1069000004", "验证码登录异常提醒：您的账号于2026年12月1日在新设备登录。")
        assertThat(result.extracted["otp_code"]).isNotEqualTo("2026")
    }

    // ---- Banks ----

    @Test
    fun `credit card statement is a bill and keeps the amount due`() {
        val result = categorize("95555", "【某银行】您的信用卡12月账单￥1,280.00，到期还款日12月25日。")
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-bill-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.BILL)
        assertThat(result.extracted["total_due"]).isEqualTo("1,280.00")
    }

    @Test
    fun `card spend is a typed debit with card tail and amount`() {
        val result = categorize("95588", "您尾号1234卡12月03日支出(消费)128.00元，余额1,000.00元。")
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-txn-01b")
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result.extracted["account_last4"]).isEqualTo("1234")
        assertThat(result.extracted["amount"]).isEqualTo("128.00")
        assertThat(result.extracted["type"]).isEqualTo("debit")
    }

    @Test
    fun `account credit is a typed credit`() {
        val result = categorize("95555", "您尾号1234的账户12月03日入账人民币5,000.00元。")
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-txn-04")
        assertThat(result.extracted["type"]).isEqualTo("credit")
        assertThat(result.extracted["amount"]).isEqualTo("5,000.00")
    }

    @Test
    fun `a housing fund debit stays a transaction, not a government notice`() {
        val result = categorize("95533", "您尾号1234账户12月03日公积金贷款还款扣款人民币3,000.00元。")
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result.extracted["type"]).isEqualTo("debit")
    }

    @Test
    fun `a card spend with an anti-fraud footer stays a transaction`() {
        val result = categorize("95588", "您尾号1234卡12月5日支出人民币500.00元。国家反诈中心提醒：谨防诈骗")
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
    }

    @Test
    fun `wallet receipt is a typed credit`() {
        val result = categorize("1069000005", "微信支付收款到账128.00元")
        assertThat(result.matchedRuleId).isEqualTo("cn-pay-02b")
        assertThat(result.extracted["type"]).isEqualTo("credit")
    }

    @Test
    fun `a refund promise without an amount is not a wallet transaction`() {
        val result = categorize("1069000006", "【某支付】您的退款将在3个工作日内到账")
        assertThat(result.subCategory).isNotEqualTo(SubCategory.TRANSACTION)
    }

    @Test
    fun `blocked foreign card payment is a bank alert not a transaction`() {
        val result = categorize("95566", "【某银行】您尾号1234的信用卡由于启用了境外无卡交易锁功能，交易失败。")
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-fail-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.BANK_ALERT)
    }

    // ---- Parcels, carriers, travel, civic ----

    @Test
    fun `pickup code at a parcel station is a delivery`() {
        val result = categorize("1069000007", "【某驿站】您的包裹已到站，取件码1-2-3456，请到店取件。")
        assertThat(result.matchedRuleId).isEqualTo("cn-delivery-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.DELIVERY)
    }

    @Test
    fun `parcel waiting too long is a delivery reminder`() {
        val result = categorize("1069000008", "【某驿站】您有2个包裹已超6小时未取，请尽快取件。")
        assertThat(result.matchedRuleId).isEqualTo("cn-delivery-03")
    }

    @Test
    fun `carrier marketing from the carrier number is promotional`() {
        val result = categorize("10086", "【某运营商】流量特惠！10元享5GB，回复1办理，退订回T")
        assertThat(result.matchedRuleId).isEqualTo("cn-promo-telco-01")
        assertThat(result.category).isEqualTo(Category.PROMOTIONAL)
    }

    @Test
    fun `railway notice is travel`() {
        val result = categorize("12306", "【铁路12306】您购买的G1234次列车已出票，请提前到站候车。")
        assertThat(result.matchedRuleId).isEqualTo("cn-travel-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.TRAVEL)
    }

    @Test
    fun `anti fraud warning is an important government notice`() {
        val result = categorize("1069000009", "【反诈中心】提醒：凡是要求转账到安全账户的均为诈骗，请勿轻信。")
        assertThat(result.matchedRuleId).isEqualTo("cn-gov-02")
        assertThat(result.subCategory).isEqualTo(SubCategory.GOVERNMENT)
    }

    @Test
    fun `a message naming the anti-fraud centre without a warning is not a government notice`() {
        val result = categorize("1069000010", "【国家反诈中心】您的银行卡涉嫌洗钱，请立即转账至安全账户配合调查。")
        assertThat(result.matchedRuleId).isNotEqualTo("cn-gov-02")
        assertThat(result.category).isNotEqualTo(Category.IMPORTANT)
    }

    @Test
    fun `a promo mentioning a typhoon stays promotional`() {
        val result = categorize("1069000011", "【某外卖】台风天外卖红包，最高立减20元，退订回T")
        assertThat(result.category).isEqualTo(Category.PROMOTIONAL)
    }

    @Test
    fun `e commerce red packet is promotional`() {
        val result = categorize("1069000012", "【某商城】最高888元红包等你领，点击领取，拒收请回复R。")
        assertThat(result.matchedRuleId).isEqualTo("cn-promo-01")
        assertThat(result.category).isEqualTo(Category.PROMOTIONAL)
    }

    @Test
    fun `a stranger's mobile number is not filed as Personal`() {
        val result = categorize("13800000000", "晚上一起吃饭吗？")
        assertThat(result.category).isNotEqualTo(Category.PERSONAL)
    }

    // ---- Other countries' messages are untouched ----

    /**
     * Synthetic messages from other countries, from senders that show no
     * country (so the region gate cannot help) and from senders that do.
     * Each must classify exactly as it does without the China rules.
     */
    @Test
    fun `other countries' messages classify as they do without the China rules`() {
        val all = bundledRules()
        val withoutChina = all.filterNot { it.id.startsWith("cn-") }
        val samples =
            listOf(
                "HDFCBK" to "Rs.618.00 debited from HDFC Bank A/c **1234 on 03-12-26 to VPA shop@okaxis (UPI Ref No 512345678901).",
                "UNKBNK" to "Rs.618.00 Dr. from A/c XX7788 on 11-11-26 to UPI demo@okbank. Avl Bal Rs 1,000.00",
                "AX-UNKBNK-S" to "INR 12,306.00 is Cr. to your account no. XX7788 by NEFT. Bal INR 312306.00",
                "SBIINB" to "Your A/c XX1234 credited with Rs.500.00 by NEFT UTR 409559812345 on 03-12-26. -SBI",
                "ICICIT" to "INR 2,499.00 spent using ICICI Bank Card XX1234 on 03-Dec-26 on Apple Pay. Avl Limit: INR 50,000.00.",
                "ICICIB" to "412306 is your OTP to login. Do not share.",
                "ANSHBL" to "Your OTP is 955981. Do not share it.",
                "RANDOM" to "Your verification code is 482913. Your bank account is blocked due to KYC, click http://bit.ly/kyc to verify",
                "XCOURR" to "Your shipment 4061877 is out for delivery today",
                "18885550100" to "Use 482913 to sign in",
                "18005550100" to "ShopCo: your order 4521 has shipped. Track at shopco.example/t/4521",
                "95123" to "FreeMsg ShopCo: 20% off this weekend. Reply STOP to opt out.",
                "MCB" to "Rs.618 debited from your MCB A/c *1234 via IBFT on 03-Dec-26.",
                "Vietcombank" to "SD TK 0123456789 -618,000VND luc 03-12-2026 10:11:12. SD 1,000,000VND. Ref MBVCB.123456",
                "Monzo" to "You paid £12.50 to TESCO using Apple Pay.",
            )
        for ((sender, body) in samples) {
            val with = categorize(sender, body, all)
            val without = categorize(sender, body, withoutChina)
            assertThat(with.matchedRuleId ?: "").doesNotContain("cn-")
            assertThat(with.category).isEqualTo(without.category)
            assertThat(with.subCategory).isEqualTo(without.subCategory)
            assertThat(with.extracted).isEqualTo(without.extracted)
        }
    }
}
