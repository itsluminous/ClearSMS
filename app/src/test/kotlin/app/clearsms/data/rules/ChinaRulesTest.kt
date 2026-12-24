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

    @Test
    fun `the spend amount wins over the balance quoted after it`() {
        val result = categorize("95588", "您尾号1234卡12月03日支出人民币128.00元，余额人民币1,000.00元。")
        assertThat(result.extracted["amount"]).isEqualTo("128.00")
        assertThat(result.extracted["type"]).isEqualTo("debit")
    }

    @Test
    fun `a statement keeps the full amount due, not the minimum`() {
        val currencyFirst = categorize("95555", "您的信用卡12月账单人民币1,280.00元，最低还款额人民币128.00元，到期还款日12月25日。")
        assertThat(currencyFirst.extracted["total_due"]).isEqualTo("1,280.00")
        val minimumFirst = categorize("95555", "您12月账单最低还款128.00元，全额应还1,280.00元")
        assertThat(minimumFirst.extracted["total_due"]).isEqualTo("1,280.00")
    }

    @Test
    fun `a statement with an opt-out footer is still a bill`() {
        val result = categorize("95555", "【某银行】您的信用卡本期账单金额￥1,280.00，最低还款￥128.00。回复TD退订")
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
        assertThat(result.subCategory).isEqualTo(SubCategory.BILL)
    }

    @Test
    fun `refunds and wallet transfers in are credits`() {
        for (body in listOf(
            "您尾号1234卡12月03日消费退款人民币128.00元。",
            "您尾号1234卡12月03日收入(支付宝转账)500.00元，余额1,500.00元。",
            "【支付宝】您有一笔付款已退款128.00元",
        )) {
            assertThat(categorize("95588", body).extracted["type"]).isEqualTo("credit")
        }
    }

    @Test
    fun `failed, future and offered amounts are not transactions`() {
        for (body in listOf(
            "您尾号1234账户12月20日自动扣款人民币3,000.00元失败，原因：余额不足。",
            "微信支付扣款失败，金额128.00元",
            "【某银行】您尾号1234信用卡本月消费满3000元可领50元红包，退订回TD",
            "您的房贷本期应扣人民币3,000.00元，请于12月20日前存入",
            "【支付宝】您的退款128.00元将在1-3个工作日到账",
            "【某金融】您的备用金已转入人民币50,000.00元，点击 http://t.example/abc 领取",
        )) {
            val result = categorize("95588", body)
            assertThat(result.subCategory).isNotEqualTo(SubCategory.TRANSACTION)
            assertThat(result.extracted).doesNotContainKey("type")
        }
    }

    @Test
    fun `a card tail is never a year or a masked card prefix`() {
        val masked = categorize("95588", "您账号6222****1234于12月3日支出人民币500.00元。")
        assertThat(masked.extracted["account_last4"]).isEqualTo("1234")
        val dated = categorize("95588", "您的账户于2026年12月3日支出人民币500.00元。")
        assertThat(dated.extracted["account_last4"]).isNull()
        assertThat(dated.extracted["type"]).isEqualTo("debit")
    }

    @Test
    fun `a spend with a hotline after the code keyword stays a transaction`() {
        val result = categorize("95588", "您尾号1234卡12月03日消费人民币500.00元。如非本人操作，请勿泄露验证码并致电95588")
        assertThat(result.category).isNotEqualTo(Category.OTP)
        assertThat(result.extracted["type"]).isEqualTo("debit")
    }

    @Test
    fun `an OTP keeps its code, not the hotline or a card tail`() {
        assertThat(categorize("95588", "482913是您的验证码，如非本人操作请致电95588").extracted["otp_code"]).isEqualTo("482913")
        assertThat(categorize("1069000013", "短信验证码支付，金额1280.00元，验证码482913").extracted["otp_code"]).isEqualTo("482913")
        assertThat(categorize("95588", "【某银行】您尾号1234的验证码已通过语音电话发送，请注意接听。").category)
            .isNotEqualTo(Category.OTP)
    }

    @Test
    fun `an English code from a Chinese bank number stays an OTP`() {
        val result = categorize("95555", "Your verification code is 482913. Do not share it.")
        assertThat(result.category).isEqualTo(Category.OTP)
        assertThat(result.extracted["otp_code"]).isEqualTo("482913")
    }

    @Test
    fun `a carrier top-up confirmation is not promotional`() {
        val result = categorize("10086", "您已成功充值50.00元，当前话费余额58.00元。更多优惠请登录APP")
        assertThat(result.category).isEqualTo(Category.IMPORTANT)
    }

    @Test
    fun `an emergency alert is a government notice, not a promotion`() {
        val result = categorize("1069000014", "【应急管理局】暴雨红色预警：全市限时停工停课")
        assertThat(result.subCategory).isEqualTo(SubCategory.GOVERNMENT)
    }

    @Test
    fun `a spend at a red-packet merchant or with an opt-out footer stays a transaction`() {
        for (body in listOf(
            "您尾号1234卡12月3日支出(财付通-微信红包)200.00元，余额1,000.00元。",
            "【某银行】您尾号1234信用卡12月3日消费人民币500.00元，该笔可分期，回复TD退订",
        )) {
            val result = categorize("95588", body)
            assertThat(result.category).isEqualTo(Category.IMPORTANT)
            assertThat(result.extracted["type"]).isEqualTo("debit")
        }
    }

    @Test
    fun `a balance or limit in another clause is never the amount`() {
        for (body in listOf(
            "您尾号1234卡12月03日支出128.00元，余额人民币1,000.00元",
            "您尾号1234卡12月03日消费128.00元，可用额度人民币8,872.00元。",
        )) {
            assertThat(categorize("95588", body).extracted["amount"]).isEqualTo("128.00")
        }
    }

    @Test
    fun `a minimum due written first is not the total due`() {
        val wordy = categorize("95555", "您信用卡12月账单已出，最低应还额￥128.00，本期应还总额￥1,280.00")
        assertThat(wordy.extracted["total_due"]).isEqualTo("1,280.00")
        val short = categorize("95555", "本期最低应还128.00元，全额应还1,280.00元")
        assertThat(short.extracted["total_due"]).isEqualTo("1,280.00")
    }

    @Test
    fun `the verb nearest the card decides the sign`() {
        assertThat(categorize("95588", "您尾号1234卡12月3日支出(余额宝转入)1,000.00元").extracted["type"]).isEqualTo("debit")
        assertThat(categorize("1069000015", "【微信支付】付款成功，收款方某商店，付款金额￥128.00").extracted["type"]).isEqualTo("debit")
        assertThat(categorize("95588", "您尾号1234卡12月3日消费撤销人民币128.00元").extracted["type"]).isEqualTo("credit")
    }

    @Test
    fun `a card tail after the amount skips a masked prefix and a date`() {
        assertThat(categorize("95588", "消费人民币500.00元，卡号6222****1234").extracted["account_last4"]).isEqualTo("1234")
        assertThat(categorize("95588", "您的账户于2026-12-03支出人民币500.00元").extracted["account_last4"]).isNull()
    }

    @Test
    fun `hotlines, card tails and durations are not read as codes`() {
        for (body in listOf(
            "动态密码用于尾号1234卡支付，密码482913",
            "验证码已发送至手机尾号1234，请查收",
            "请勿泄露验证码（客服95588）",
            "请勿泄露验证码并拨打95588",
            "95588提醒您验证码切勿告知他人",
            "登录验证24小时内有效",
        )) {
            val code = categorize("1069000016", body).extracted["otp_code"]
            assertThat(code).isNotIn(listOf("1234", "95588", "24"))
        }
    }

    @Test
    fun `an anti-fraud warning that says do not click links is still a warning`() {
        val result = categorize("1069000017", "【全民反诈】警方提示：不要点击陌生链接，谨防电信网络诈骗。")
        assertThat(result.matchedRuleId).isEqualTo("cn-gov-02")
    }

    @Test
    fun `a carrier low-balance notice is not promotional, carrier marketing is`() {
        assertThat(categorize("10086", "您话费余额不足10元，请及时充值。充值享优惠").category).isEqualTo(Category.IMPORTANT)
        assertThat(categorize("10086", "话费充值优惠！充100送20，退订回T").category).isEqualTo(Category.PROMOTIONAL)
    }

    @Test
    fun `the verb next to the amount decides the sign, whatever the descriptor says`() {
        for (body in listOf(
            "您尾号1234的储蓄卡12月3日10时5分支付机构提现收入人民币500.00元，活期余额1,500.00元。",
            "您尾号1234卡12月3日扣款冲正人民币128.00元",
            "您尾号1234卡12月3日快捷支付退款人民币128.00元",
        )) {
            assertThat(categorize("95588", body).extracted["type"]).isEqualTo("credit")
        }
        assertThat(categorize("95588", "您尾号1234卡12月3日扣款(微信支付-某商户)128.00元").extracted["type"]).isEqualTo("debit")
        assertThat(categorize("95588", "您尾号1234卡12月3日支出金额：人民币128.00元").extracted["amount"]).isEqualTo("128.00")
    }

    @Test
    fun `a money message from a bank number with an opt-out footer is never promotional`() {
        for (body in listOf(
            "【某银行】您尾号1234信用卡12月3日消费人民币500.00元，详情点击手机银行查看，回复TD退订",
            "【某银行】您尾号1234卡消费人民币500.00元，本笔可领积分，回复TD退订",
            "您尾号1234卡12月3日工资5,000.00元已入账，回复TD退订",
            "您尾号1234账户12月20日自动扣款人民币3,000.00元失败，原因：余额不足。回复TD退订",
        )) {
            assertThat(categorize("95588", body).category).isEqualTo(Category.IMPORTANT)
        }
    }

    @Test
    fun `a code followed by a full stop is still a code`() {
        assertThat(categorize("1069000018", "【某应用】验证码：482913. 请勿泄露").extracted["otp_code"]).isEqualTo("482913")
    }

    @Test
    fun `a posted amount label, a later reversal or an advert never make a wrong transaction`() {
        assertThat(categorize("95588", "您尾号1234信用卡12月3日消费入账金额人民币128.00元").extracted["type"]).isEqualTo("debit")
        for ((sender, body) in listOf(
            "95588" to "您尾号1234卡12月3日消费人民币128.00元已撤销。",
            "1069000019" to "【某商场】会员日消费￥100返￥20券，退订回T",
            "1069000020" to "【某兼职】在家日收入￥300起，名额有限，退订回T",
            "1069000021" to "【支付宝】你向某人转账成功，对方已到账100.00元",
        )) {
            assertThat(categorize(sender, body).extracted).doesNotContainKey("type")
        }
    }

    @Test
    fun `a reversal check never shortens the amount or reaches past its clause`() {
        val later = categorize("95588", "您尾号1234卡12月3日消费人民币128.50元，商户某超市，如需退货请联系商户。")
        assertThat(later.extracted["amount"]).isEqualTo("128.50")
        assertThat(later.extracted["type"]).isEqualTo("debit")
        val bracket = categorize("95588", "您尾号1234卡12月3日消费人民币0.50元（支付宝-退货运费险）")
        assertThat(bracket.extracted["amount"]).isEqualTo("0.50")
        val reversed = categorize("95588", "您尾号1234卡12月3日消费人民币12,800.00元，该笔交易已撤销。")
        assertThat(reversed.extracted).doesNotContainKey("type")
    }

    @Test
    fun `a posted salary credit from a bank number stays a credit`() {
        for (body in listOf(
            "您尾号1234卡12月3日工资入账金额人民币5,000.00元",
            "您尾号1234卡12月3日工资入账金额人民币5,000.00元，回复TD退订",
        )) {
            val result = categorize("95588", body)
            assertThat(result.category).isEqualTo(Category.IMPORTANT)
            assertThat(result.extracted["type"]).isEqualTo("credit")
        }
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
