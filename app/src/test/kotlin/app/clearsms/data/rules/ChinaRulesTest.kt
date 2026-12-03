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
 * The fixtures are shaped after real service messages from a Chinese inbox
 * (bank, carrier, parcel locker, public-security warning, marketplace), with
 * the account numbers and codes replaced by neutral ones. Each test pins the
 * rule that must win, because most of these patterns overlap on purpose:
 *
 * - `cn-bank-bill-*` (523/524) is broader than `cn-bank-txn-*` (516/519/520),
 *   and the bill rules must claim statements before the transaction rules do.
 * - `cn-otp-*` (640-650) sits above everything else so a verification code is
 *   never swallowed by a bank alert or a marketing rule.
 * - `cn-scam-*` (574-600) sits above the civic notices (554-560): a phishing
 *   message that name-drops a government agency must stay Spam, while a real
 *   anti-fraud warning from the same vocabulary must stay Important.
 *
 * A rule that silently drops below a neighbouring rule changes the user's
 * inbox without breaking any other test, so these assertions are the only
 * thing that will notice.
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
    ) = categorizer().categorize(
        sender = sender,
        body = body,
        userRules = emptyList(),
        builtinRules = bundledRules(),
    )

    // ---- Verification codes: the keyword rules must beat everything ----

    @Test
    fun `keyword before code is filed as OTP with the code extracted`() {
        val result = categorize("106817540051", "【高德地图】验证码：9404，5分钟内有效。")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-01")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("9404")
    }

    @Test
    fun `code before keyword is filed as OTP with the code extracted`() {
        val result = categorize("10655955", "844701 是您的验证码，请勿泄露给他人。")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-02")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("844701")
    }

    @Test
    fun `english verification code is filed as OTP`() {
        val result = categorize("106860363991906", "Your verification code is 690095.")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-03")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("690095")
    }

    @Test
    fun `wechat security verification keeps a two digit code`() {
        val result = categorize("10690700367", "微信安全验证94，请勿转发给他人。")
        assertThat(result.matchedRuleId).isEqualTo("cn-otp-06")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("94")
    }

    // ---- Banks: statement, transaction and failure stay distinct ----

    @Test
    fun `credit card statement is a bill and keeps the amount due`() {
        val result = categorize("95555", "【招商银行】您个人消费卡10月账单￥47.70，还款日11月02日。")
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-bill-01")
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
        assertThat(result.subCategory).isEqualTo(SubCategory.BILL)
        assertThat(result.extracted["total_due"]).isEqualTo("47.70")
    }

    @Test
    fun `card deduction is a transaction with card last four and amount`() {
        val result = categorize("95555", "您账户3825关联个人信用卡扣款，应扣人民币47.70，实扣47.70。")
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-txn-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(result.extracted["account_last4"]).isEqualTo("3825")
        assertThat(result.extracted["amount"]).isEqualTo("47.70")
    }

    @Test
    fun `blocked foreign card payment is a bank alert not a transaction`() {
        val result =
            categorize(
                "95566",
                "【中国银行】您尾号3269的信用卡由于启用了境外无卡交易锁功能，交易失败。",
            )
        assertThat(result.matchedRuleId).isEqualTo("cn-bank-fail-01")
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
        assertThat(result.subCategory).isEqualTo(SubCategory.BANK_ALERT)
    }

    // ---- Parcel lockers and couriers ----

    @Test
    fun `pickup code at a parcel station is a delivery`() {
        val result =
            categorize("106817540040", "【菜鸟驿站】您的包裹已到站，取件码4-2-6206，请到店取件。")
        assertThat(result.matchedRuleId).isEqualTo("cn-delivery-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.DELIVERY)
    }

    @Test
    fun `parcel waiting too long is a delivery reminder`() {
        val result =
            categorize("02120343386", "【菜鸟驿站】您有2个包裹已超6小时未取，请尽快取件。")
        assertThat(result.matchedRuleId).isEqualTo("cn-delivery-03")
        assertThat(result.subCategory).isEqualTo(SubCategory.DELIVERY)
    }

    // ---- Public security: warning versus phishing ----

    @Test
    fun `anti fraud warning stays an important government notice`() {
        val result =
            categorize(
                "10655955",
                "【反诈中心】提醒：凡是要求转账到安全账户的均为诈骗，请勿轻信。",
            )
        assertThat(result.matchedRuleId).isEqualTo("cn-gov-02")
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
        assertThat(result.subCategory).isEqualTo(SubCategory.GOVERNMENT)
    }

    @Test
    fun `points expiry phishing is spam not a government notice`() {
        val result =
            categorize(
                "10690999999",
                "【某某银行】积分清零提醒：您的积分将于12月31日过期，点击兑换礼品。",
            )
        assertThat(result.matchedRuleId).isEqualTo("cn-scam-10")
        assertThat(result.category).isEqualTo(Category.SPAM)
        assertThat(result.subCategory).isEqualTo(SubCategory.SCAM)
    }

    // ---- Day to day ----

    @Test
    fun `travel notice from 12306 is travel`() {
        val result = categorize("12306", "【铁路12306】您购买的G1234次列车已出票，请提前到站候车。")
        assertThat(result.matchedRuleId).isEqualTo("cn-travel-01")
        assertThat(result.subCategory).isEqualTo(SubCategory.TRAVEL)
    }

    @Test
    fun `e commerce red packet is promotional`() {
        val result = categorize("106980095566", "【京东】最高26888元红包等你领，点击领取，拒收请回复R。")
        assertThat(result.matchedRuleId).isEqualTo("cn-promo-01")
        assertThat(result.category).isEqualTo(Category.PROMOTIONAL)
        assertThat(result.subCategory).isEqualTo(SubCategory.OFFER)
    }

    @Test
    fun `plain mobile number conversation is personal`() {
        val result = categorize("13812345678", "晚上一起吃饭吗？")
        assertThat(result.matchedRuleId).isEqualTo("cn-personal-01")
        assertThat(result.category).isEqualTo(Category.PERSONAL)
    }
}
