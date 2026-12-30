package app.clearsms.data.rules

import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.parser.CurrencyContext
import app.clearsms.domain.parser.CurrencyDetector
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File

/**
 * Coverage and hygiene tests for the Bangladesh rules under `rules/bangladesh`.
 * Every message body below is synthetic.
 */
class BangladeshRulesTest {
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
            ruleEngine =
                RuleEngine(
                    currencyOf = { body -> CurrencyDetector.detect(body, CurrencyContext(deviceCurrency = "BDT")) },
                ),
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

    // ---- Prime Bank ----

    @Test
    fun `prime bank debit, credit, and ATM POS messages match with amounts and balances`() {
        val debit =
            categorize(
                "PRIMEBANK",
                "BDT1,250.00 has been debited from A/c 100200****123 on 03-Dec-26. Your current balance is BDT 15,000.50",
            )
        assertThat(debit.category).isEqualTo(Category.IMPORTANT)
        assertThat(debit.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(debit.matchedRuleId).isEqualTo("prime-bank-debit-01")
        assertThat(debit.extracted["amount"]).isEqualTo("1,250.00")
        assertThat(debit.extracted["account_last4"]).isEqualTo("123")
        assertThat(debit.extracted["balance"]).isEqualTo("15,000.50")
        assertThat(debit.extracted["type"]).isEqualTo("debit")
        assertThat(debit.extracted["bank"]).isEqualTo("Prime Bank")

        val credit =
            categorize(
                "PRIME BANK",
                "BDT80.50 has been credited in A/c 100200****123 on 03-Dec-26. Your current balance is BDT 15,081.00",
            )
        assertThat(credit.category).isEqualTo(Category.IMPORTANT)
        assertThat(credit.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(credit.matchedRuleId).isEqualTo("prime-bank-credit-01")
        assertThat(credit.extracted["amount"]).isEqualTo("80.50")
        assertThat(credit.extracted["type"]).isEqualTo("credit")

        val atm =
            categorize(
                "PRIMEBANK",
                "BDT500.00 has been debited from your A/c 100200****123 on 03-Nov-26 through ATM/POS. Your current balance is " +
                    "BDT67,000.00.",
            )
        assertThat(atm.category).isEqualTo(Category.IMPORTANT)
        assertThat(atm.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(atm.matchedRuleId).isEqualTo("prime-bank-atm-pos-debit-01")
        assertThat(atm.extracted["merchant"]).isEqualTo("ATM/POS")
        assertThat(atm.extracted["balance"]).isEqualTo("67,000.00")
    }

    // ---- Eastern Bank (EBL) ----

    @Test
    fun `ebl account debits and credits match`() {
        val debit =
            categorize(
                "EBL",
                " AC 100***456 is debited with BDT 805 as EBL Skybanking MFS Transfer-bKash on 20-DEC-26 10:55:45 AM Balance is BDT " +
                    "50000.00 Thanks. EBL Helpline 16230",
            )
        assertThat(debit.category).isEqualTo(Category.IMPORTANT)
        assertThat(debit.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(debit.matchedRuleId).isEqualTo("ebl-account-debit-01")
        assertThat(debit.extracted["amount"]).isEqualTo("805")
        assertThat(debit.extracted["account_last4"]).isEqualTo("456")
        assertThat(debit.extracted["merchant"]).isEqualTo("EBL Skybanking MFS Transfer-bKash")
        assertThat(debit.extracted["balance"]).isEqualTo("50000.00")
        assertThat(debit.extracted["type"]).isEqualTo("debit")

        val credit =
            categorize(
                "EBL.",
                " AC 100***456 is credited with BDT 2500 as BEFTN CREDIT on 27-DEC-26 05:59:48 PM Balance is BDT 52500.00 Thanks. EBL " +
                    "Helpline 16230",
            )
        assertThat(credit.matchedRuleId).isEqualTo("ebl-account-credit-01")
        assertThat(credit.extracted["amount"]).isEqualTo("2500")
        assertThat(credit.extracted["type"]).isEqualTo("credit")
    }

    @Test
    fun `ebl card purchase, atm withdrawal, and npsb transfer match`() {
        val pos =
            categorize(
                "EBL",
                "Purchase txn BDT 399 from DEMO STORE CITY-.Card 400000**1234 on 25-Dec-26 11:51:11 AM BST.Your A/C 100**1234 Balance " +
                    "BDT 49000.00. EBL Helpline 16230",
            )
        assertThat(pos.matchedRuleId).isEqualTo("ebl-card-purchase-01")
        assertThat(pos.extracted["amount"]).isEqualTo("399")
        assertThat(pos.extracted["account_last4"]).isEqualTo("1234")
        assertThat(pos.extracted["balance"]).isEqualTo("49000.00")

        val cardsPurchase =
            categorize(
                "EBL",
                "EBL CARDS: Purchase txn BDT 947 from DEMO_ 16492 BD. Card 400000**5678 on 07-Aug-26 11:01:17 PM BST. Balance: BDT " +
                    "100.75. EBL Helpline 16230",
            )
        assertThat(cardsPurchase.matchedRuleId).isEqualTo("ebl-card-purchase-01")
        assertThat(cardsPurchase.extracted["amount"]).isEqualTo("947")
        assertThat(cardsPurchase.extracted["account_last4"]).isEqualTo("5678")
        assertThat(cardsPurchase.extracted["balance"]).isEqualTo("100.75")

        val atm =
            categorize(
                "EBL",
                "Cash WD BDT20000 from EBL DEMO ATM BD. Card 400000**1234 on 28-Dec-26 02:07:03 PM BST.Your A/C 100**1234 Balance BDT " +
                    "29000.00. EBL Helpline 16230",
            )
        assertThat(atm.matchedRuleId).isEqualTo("ebl-atm-withdrawal-01")
        assertThat(atm.extracted["amount"]).isEqualTo("20000")
        assertThat(atm.extracted["account_last4"]).isEqualTo("1234")
        assertThat(atm.extracted["balance"]).isEqualTo("29000.00")

        val npsb =
            categorize(
                "EBL",
                "EBL CARDS: NPSB Fund Transfer BDT 809 using Card 400000**5678 on 07-Aug-26 10:59:43 PM. Thank You. EBL Helpline 16230",
            )
        assertThat(npsb.matchedRuleId).isEqualTo("ebl-npsb-transfer-01")
        assertThat(npsb.extracted["amount"]).isEqualTo("809")
        assertThat(npsb.extracted["account_last4"]).isEqualTo("5678")
    }

    @Test
    fun `ebl cancelled QR txn is a bank alert, not a transaction`() {
        val cancelled =
            categorize(
                "EBL",
                "QR txn BDT 400 through EBL Skybanking at BANGLA QR PAYMENT  from Card 400000**1234 on 22-Dec-26 10:03:26 AM BST has " +
                    "been cancelled. EBL Helpline 16230",
            )
        assertThat(cancelled.category).isEqualTo(Category.IMPORTANT)
        assertThat(cancelled.subCategory).isEqualTo(SubCategory.BANK_ALERT)
        assertThat(cancelled.matchedRuleId).isEqualTo("ebl-cancelled-txn-01")
    }

    @Test
    fun `ebl card and skybanking OTPs are classified as OTP`() {
        val cardOtp =
            categorize(
                "EBL",
                "The OTP request is for a transaction at demoshop. To complete your transaction BDT 1200.00 at demoshop with " +
                    "Card#400***123, use OTP: 482913 . Helpline: 16230",
            )
        assertThat(cardOtp.category).isEqualTo(Category.OTP)
        assertThat(cardOtp.extracted["otp_code"]).isEqualTo("482913")
        assertThat(cardOtp.extracted["bank"]).isEqualTo("Eastern Bank")

        val skyOtp =
            categorize(
                "EBL",
                "NEVER share your OTP/Card PIN with anyone. EBL never ask for these. Your OTP for Skybanking Other Bank Transfer- BEFTN " +
                    "is 654321. Validity 2 min. Helpline 16230",
            )
        assertThat(skyOtp.category).isEqualTo(Category.OTP)
        assertThat(skyOtp.extracted["otp_code"]).isEqualTo("654321")
    }

    @Test
    fun `unrelated senders containing EBL substring do not match EBL rules`() {
        for (sender in listOf("VM-WEBLNK-S", "CEBLIN", "PEBLES")) {
            val result =
                categorize(
                    sender,
                    "Your OTP for login is 482913. Do not share.",
                )
            assertThat(result.matchedRuleId).isNotEqualTo("ebl-otp-01")
            assertThat(result.extracted["bank"]).isNotEqualTo("Eastern Bank")
        }
    }

    // ---- bKash ----

    @Test
    fun `bkash payment, cash in, deposit, cashback, and received flows match`() {
        val payment =
            categorize(
                "bKash",
                "Payment of Tk 3,000.00 to DEMO MERCHANT-RM12345 is successful. Balance Tk 12,400.00. TrxID ABC1234567 at 17/12/2026 12:51",
            )
        assertThat(payment.matchedRuleId).isEqualTo("bkash-payment-01")
        assertThat(payment.extracted["amount"]).isEqualTo("3,000.00")
        assertThat(payment.extracted["balance"]).isEqualTo("12,400.00")
        assertThat(payment.extracted["type"]).isEqualTo("debit")

        val cashIn =
            categorize(
                "bKash",
                "Cash In Tk 3,000.00 from 01700000000 successful. Fee Tk 0.00. Balance Tk 11,400.00. TrxID ABC1234568 at 17/12/2026 16:22.",
            )
        assertThat(cashIn.matchedRuleId).isEqualTo("bkash-cash-in-01")
        assertThat(cashIn.extracted["amount"]).isEqualTo("3,000.00")
        assertThat(cashIn.extracted["type"]).isEqualTo("credit")

        val deposit =
            categorize(
                "bKash",
                "You have received deposit from iBanking of Tk 805.00 from Eastern Bank PLC. Internet Banking. Fee Tk 0.00. Balance Tk " +
                    "805.00. TrxID ABC1234569 at 20/12/2026 10:54",
            )
        assertThat(deposit.matchedRuleId).isEqualTo("bkash-deposit-01")
        assertThat(deposit.extracted["amount"]).isEqualTo("805.00")
        assertThat(deposit.extracted["merchant"]).isEqualTo("Eastern Bank PLC. Internet Banking")
        assertThat(deposit.extracted["type"]).isEqualTo("credit")

        val cashback =
            categorize(
                "bKash",
                "Congratulations! You have received Cashback Tk 15.00. Balance Tk 315.00. TrxID ABC1234570 at 15/12/2026 19:05.",
            )
        assertThat(cashback.matchedRuleId).isEqualTo("bkash-cashback-01")
        assertThat(cashback.extracted["amount"]).isEqualTo("15.00")
        assertThat(cashback.extracted["type"]).isEqualTo("credit")

        val receivedPayment =
            categorize(
                "bKash",
                "You have received payment of Tk 20.00. Fee Tk 0.00. Balance Tk 20.00. TrxID ABC1234571 at 22/12/2026 11:45",
            )
        assertThat(receivedPayment.matchedRuleId).isEqualTo("bkash-received-payment-01")
        assertThat(receivedPayment.extracted["amount"]).isEqualTo("20.00")
        assertThat(receivedPayment.extracted["type"]).isEqualTo("credit")

        val received =
            categorize(
                "bKash",
                "You have received Tk 2,011.00 from 01500000000. Ref . Fee Tk 0.00. Balance Tk 2,121.00. TrxID ABC1234572 at 17/12/2026 " +
                    "21:55",
            )
        assertThat(received.matchedRuleId).isEqualTo("bkash-received-01")
        assertThat(received.extracted["amount"]).isEqualTo("2,011.00")
        assertThat(received.extracted["balance"]).isEqualTo("2,121.00")
        assertThat(received.extracted["type"]).isEqualTo("credit")
    }

    @Test
    fun `bkash OTP and verification code are classified as OTP, never transaction`() {
        val paymentOtp =
            categorize(
                "bKash",
                "Do NOT share your OTP or PIN with anyone. Your bKash OTP for PAYMENT of Tk.3,000.00 to Demo Shop-AG RM1234 is 112233. " +
                    "Expires in 2 min.",
            )
        assertThat(paymentOtp.category).isEqualTo(Category.OTP)
        assertThat(paymentOtp.extracted["otp_code"]).isEqualTo("112233")

        val verifyCode =
            categorize(
                "bKash",
                "<#> NEVER share your Verification Code and PIN with anyone. bKash never asks for these. Verification Code: 445566. " +
                    "Expiry: 30 seconds. ABCD1234",
            )
        assertThat(verifyCode.category).isEqualTo(Category.OTP)
        assertThat(verifyCode.extracted["otp_code"]).isEqualTo("445566")
    }

    // ---- TallyPay ----

    @Test
    fun `tallypay mobile verification code is classified as OTP`() {
        val otp =
            categorize(
                "TallyPay",
                "<#> 778899 is your TallyPay mobile verification code.\n\nDemoHash123",
            )
        assertThat(otp.category).isEqualTo(Category.OTP)
        assertThat(otp.matchedRuleId).isEqualTo("tallypay-otp-01")
        assertThat(otp.extracted["otp_code"]).isEqualTo("778899")
        assertThat(otp.extracted["bank"]).isEqualTo("TallyPay")
    }

    @Test
    fun `tallypay QR payment received matches as credit transaction`() {
        val qr =
            categorize(
                "TallyPay",
                "Tk 1,859.00 received from 018***1234 via TallyPay QR payment.\n\nA/c balance: Tk 13,401.00\n\nTxn ID: DEMO12345\n\n17 " +
                    "Dec 2026 04:26 PM\n\n\nHelpline 16726",
            )
        assertThat(qr.category).isEqualTo(Category.IMPORTANT)
        assertThat(qr.subCategory).isEqualTo(SubCategory.TRANSACTION)
        assertThat(qr.matchedRuleId).isEqualTo("tallypay-qr-received-01")
        assertThat(qr.extracted["amount"]).isEqualTo("1,859.00")
        assertThat(qr.extracted["balance"]).isEqualTo("13,401.00")
        assertThat(qr.extracted["type"]).isEqualTo("credit")
        assertThat(qr.extracted["bank"]).isEqualTo("TallyPay")
    }

    // ---- Islami Bank ----

    @Test
    fun `islami bank transfer, deposit, atm credit, card withdrawal, and card deposit match`() {
        val transfer =
            categorize(
                "Islami Bank",
                "Dear Customer\n\nBDT 639.00 has been transferred to Demo Br,Dhaka A/C 100**00051234** Balance BDT 1100.76\n\nIslami " +
                    "Bank\n\nHelp:8331090,16259",
            )
        assertThat(transfer.matchedRuleId).isEqualTo("islami-bank-transfer-in-01")
        assertThat(transfer.extracted["amount"]).isEqualTo("639.00")
        assertThat(transfer.extracted["account_last4"]).isEqualTo("1234")
        assertThat(transfer.extracted["balance"]).isEqualTo("1100.76")
        assertThat(transfer.extracted["type"]).isEqualTo("credit")

        val deposit =
            categorize(
                "Islami Bank",
                "TK 7,500.00 has been deposited into your A/C **00051234 at 09/03/26 10:57 PM, Balance:7,600.76.\n\nKeep your banking " +
                    "password unique.",
            )
        assertThat(deposit.matchedRuleId).isEqualTo("islami-bank-deposit-01")
        assertThat(deposit.extracted["amount"]).isEqualTo("7,500.00")
        assertThat(deposit.extracted["account_last4"]).isEqualTo("1234")
        assertThat(deposit.extracted["balance"]).isEqualTo("7,600.76")
        assertThat(deposit.extracted["type"]).isEqualTo("credit")

        val atmCredit =
            categorize(
                "Islami Bank",
                "Dear Customer ATM Tk 419 has been credited to A/C100**00051234 Balance Tk.1000.76 Islami Bank Help:8331090,16259",
            )
        assertThat(atmCredit.matchedRuleId).isEqualTo("islami-bank-atm-credit-01")
        assertThat(atmCredit.extracted["amount"]).isEqualTo("419")
        assertThat(atmCredit.extracted["account_last4"]).isEqualTo("1234")
        assertThat(atmCredit.extracted["balance"]).isEqualTo("1000.76")
        assertThat(atmCredit.extracted["type"]).isEqualTo("credit")

        // Real ATM withdrawal includes "Never Share Card no/OTP/PIN" advisory — must still match!
        val atmWithdrawal =
            categorize(
                "Islami Bank",
                "Dear IBB PLC CH\n\nWithdrawn 1500.00 BDT\n\nATM/CRM: IBCR1234\n\nat 29.06.26 19:54\n\nCard ***5678\n\nAvl Bal: 500.76 " +
                    "BDT\n\nHelp:16259\n\n\nNever Share Card no/OTP/PIN to anyone",
            )
        assertThat(atmWithdrawal.matchedRuleId).isEqualTo("islami-bank-atm-withdrawal-01")
        assertThat(atmWithdrawal.extracted["amount"]).isEqualTo("1500.00")
        assertThat(atmWithdrawal.extracted["merchant"]).isEqualTo("IBCR1234")
        assertThat(atmWithdrawal.extracted["account_last4"]).isEqualTo("5678")
        assertThat(atmWithdrawal.extracted["balance"]).isEqualTo("500.76")
        assertThat(atmWithdrawal.extracted["type"]).isEqualTo("debit")

        val cardDeposit =
            categorize(
                "Islami Bank",
                "Dear IBB PLC Customer,\n\nDeposited 207.00 BDT\n\nfor Card ***5678\n\nat 10.07.26 21:35\n\nfrom bKashDFT\n\nHelp:16259",
            )
        assertThat(cardDeposit.matchedRuleId).isEqualTo("islami-bank-card-deposit-01")
        assertThat(cardDeposit.extracted["amount"]).isEqualTo("207.00")
        assertThat(cardDeposit.extracted["account_last4"]).isEqualTo("5678")
        assertThat(cardDeposit.extracted["merchant"]).isEqualTo("bKashDFT")
        assertThat(cardDeposit.extracted["type"]).isEqualTo("credit")
    }

    @Test
    fun `islami bank periodic balance notice is a bank alert, not a transaction`() {
        val notice =
            categorize(
                "Islami Bank",
                "Dear IBBPLC customer, Your A/C *SMSA-123* at Demo Br,Dhaka, as on 30/06/2026 at 11:59 PM Balance is 100.76, " +
                    "Helpline-16259",
            )
        assertThat(notice.category).isEqualTo(Category.IMPORTANT)
        assertThat(notice.subCategory).isEqualTo(SubCategory.BANK_ALERT)
        assertThat(notice.matchedRuleId).isEqualTo("islami-bank-balance-alert-01")
        assertThat(notice.extracted["balance"]).isEqualTo("100.76")
    }

    // ---- Nagad ----

    @Test
    fun `nagad payment, money received, add money, reversal, and zakat match`() {
        val payment =
            categorize(
                "NAGAD",
                "Payment to 'Demo Railway' is Successful.\n\nAmount: Tk  2946\n\nTxnID: DEMO1234\n\nBalance: Tk 104.27\n\n19/09/2025 08:15",
            )
        assertThat(payment.matchedRuleId).isEqualTo("nagad-payment-01")
        assertThat(payment.extracted["merchant"]).isEqualTo("Demo Railway")
        assertThat(payment.extracted["amount"]).isEqualTo("2946")
        assertThat(payment.extracted["balance"]).isEqualTo("104.27")
        assertThat(payment.extracted["type"]).isEqualTo("debit")

        val received =
            categorize(
                "NAGAD",
                "Money Received.\n\nAmount: Tk 2845.00\n\nSender: 01800000000\n\nRef: N/A\n\nTxnID: DEMO1235\n\nBalance: Tk " +
                    "2845.31\n\n08/09/2025 18:32",
            )
        assertThat(received.matchedRuleId).isEqualTo("nagad-money-received-01")
        assertThat(received.extracted["amount"]).isEqualTo("2845.00")
        assertThat(received.extracted["balance"]).isEqualTo("2845.31")
        assertThat(received.extracted["type"]).isEqualTo("credit")

        val addMoney =
            categorize(
                "NAGAD",
                "Add Money Successful.\n\nFrom: MASTER-DEMO BANK/MASTERCARD\n\nAmount: Tk 50.3\n\nSender: 01800000000\n\nTxnID: " +
                    "DEMO1236\n\nBalance: Tk 50.52\n\n21/11/2026 17:25",
            )
        assertThat(addMoney.matchedRuleId).isEqualTo("nagad-add-money-01")
        assertThat(addMoney.extracted["merchant"]).isEqualTo("MASTER-DEMO BANK/MASTERCARD")
        assertThat(addMoney.extracted["amount"]).isEqualTo("50.3")
        assertThat(addMoney.extracted["balance"]).isEqualTo("50.52")
        assertThat(addMoney.extracted["type"]).isEqualTo("credit")

        val reversed =
            categorize(
                "NAGAD",
                "Payment Reversed - Bangla QR.\n\nMerchant: DEMO PRINT\n\nAmount: Tk 20.00\n\nTxn ID: DEMO1237\n\n20/11/2026 08:40",
            )
        assertThat(reversed.matchedRuleId).isEqualTo("nagad-reversal-01")
        assertThat(reversed.extracted["merchant"]).isEqualTo("DEMO PRINT")
        assertThat(reversed.extracted["amount"]).isEqualTo("20.00")
        assertThat(reversed.extracted["type"]).isEqualTo("credit")

        val zakat =
            categorize(
                "NAGAD",
                "Zakat sent.\n\nTo: Demo Foundation-\n\nAmount: Tk 20.30\n\nTxnID: DEMO1238\n\nBalance: Tk 0.00\n\n17/12/2026 14:44",
            )
        assertThat(zakat.matchedRuleId).isEqualTo("nagad-zakat-sent-01")
        assertThat(zakat.extracted["merchant"]).isEqualTo("Demo Foundation-")
        assertThat(zakat.extracted["amount"]).isEqualTo("20.30")
        assertThat(zakat.extracted["balance"]).isEqualTo("0.00")
        assertThat(zakat.extracted["type"]).isEqualTo("debit")
    }

    @Test
    fun `nagad ecom and device registration OTPs are classified as OTP`() {
        val ecom1 =
            categorize(
                "NAGAD",
                "Your One Time Password (OTP) for Nagad ECOM is 123456. Validity for OTP is 10 minutes. Helpline 16167.",
            )
        assertThat(ecom1.category).isEqualTo(Category.OTP)
        assertThat(ecom1.matchedRuleId).isEqualTo("nagad-otp-01")
        assertThat(ecom1.extracted["otp_code"]).isEqualTo("123456")

        val reg =
            categorize(
                "NAGAD",
                "Never Share Any Code.\n\nDevice registration request.\n\nUsername:01800000000\n\nOTP/Code: 234567\n\nExpiry time:15:12:26",
            )
        assertThat(reg.category).isEqualTo(Category.OTP)
        assertThat(reg.matchedRuleId).isEqualTo("nagad-otp-01")
        assertThat(reg.extracted["otp_code"]).isEqualTo("234567")

        val ecom2 =
            categorize(
                "NAGAD",
                "NEVER share your OTP or PIN with anyone. Nagad will never ask for these.\n\nYour OTP for Nagad ECOM payment is " +
                    "345678.\n\nValidity: 2 minutes.\n\nHelpline: 16167",
            )
        assertThat(ecom2.category).isEqualTo(Category.OTP)
        assertThat(ecom2.matchedRuleId).isEqualTo("nagad-otp-01")
        assertThat(ecom2.extracted["otp_code"]).isEqualTo("345678")
    }

    // ---- Trust Bank ----

    @Test
    fun `trust bank debit, credit, and OTP messages match`() {
        val debit =
            categorize(
                "TrustBank",
                "TRUST MONEY Txn\n\nTK 1000.00 DEBIT\n\nAC No 100***123\n\n23/07/2026 06:11 PM\n\nBalance TK 20876.00",
            )
        assertThat(debit.matchedRuleId).isEqualTo("trust-bank-debit-01")
        assertThat(debit.extracted["merchant"]).isEqualTo("TRUST MONEY")
        assertThat(debit.extracted["amount"]).isEqualTo("1000.00")
        assertThat(debit.extracted["account_last4"]).isEqualTo("123")
        assertThat(debit.extracted["balance"]).isEqualTo("20876.00")
        assertThat(debit.extracted["type"]).isEqualTo("debit")

        val credit =
            categorize(
                "TrustBank",
                "INTEREST / PROFIT Txn\n\nTK 121.00 CREDIT\n\nAC No 100***123\n\n01/10/2026 03:43 AM\n\nBalance TK 104.00",
            )
        assertThat(credit.matchedRuleId).isEqualTo("trust-bank-credit-01")
        assertThat(credit.extracted["merchant"]).isEqualTo("INTEREST / PROFIT")
        assertThat(credit.extracted["amount"]).isEqualTo("121.00")
        assertThat(credit.extracted["type"]).isEqualTo("credit")

        val otp =
            categorize(
                "TrustBank",
                "Your OTP is 456789. It will be valid for 3 minutes. Never share OTP, PIN, CVV, Expiry Date and Password with anyone. " +
                    "TBL-Digital Banking.",
            )
        assertThat(otp.category).isEqualTo(Category.OTP)
        assertThat(otp.matchedRuleId).isEqualTo("trust-bank-otp-01")
        assertThat(otp.extracted["otp_code"]).isEqualTo("456789")
    }

    // ---- UCB ----

    @Test
    fun `ucb account, ATM, recycler, and OTP messages match`() {
        val credit =
            categorize(
                "UCB.",
                "Your A/C (***1234) has been credited BDT 2,000.00 for Beftn Inward Credit. Avl Bal: BDT 2,000.18 @ 10:43 AM. For query: " +
                    "16419",
            )
        assertThat(credit.matchedRuleId).isEqualTo("ucb-account-credit-01")
        assertThat(credit.extracted["amount"]).isEqualTo("2,000.00")
        assertThat(credit.extracted["account_last4"]).isEqualTo("1234")
        assertThat(credit.extracted["balance"]).isEqualTo("2,000.18")
        assertThat(credit.extracted["type"]).isEqualTo("credit")

        val debit =
            categorize(
                "UCB.",
                "Your A/C (***1234) has been debited BDT 2,000.00. Avl Bal: BDT 0.18 @ 06:14 PM. For query: 16419",
            )
        assertThat(debit.matchedRuleId).isEqualTo("ucb-account-debit-01")
        assertThat(debit.extracted["amount"]).isEqualTo("2,000.00")
        assertThat(debit.extracted["type"]).isEqualTo("debit")

        val deducted =
            categorize(
                "UCB.",
                "BDT 125.00 has been deducted from your UCB A/C ***1234 for SMS Banking Charge. Avl Bal BDT 5,856.43 at 11:33 PM. For " +
                    "query 16419",
            )
        assertThat(deducted.matchedRuleId).isEqualTo("ucb-deducted-01")
        assertThat(deducted.extracted["merchant"]).isEqualTo("SMS Banking Charge")
        assertThat(deducted.extracted["type"]).isEqualTo("debit")

        val added =
            categorize(
                "UCB.",
                "BDT 2,000.00 has been added to your UCB A/C ***1234 for Beftn Inward Credit. Avl Bal BDT 6,000.18 at 11:03 AM. For " +
                    "query 16419",
            )
        assertThat(added.matchedRuleId).isEqualTo("ucb-added-01")
        assertThat(added.extracted["type"]).isEqualTo("credit")

        val atm =
            categorize(
                "UCB.",
                "BDT500.00 withdrawn fm Card#5678 (CL ID:1000001) on 06/05/26 17:09 at UCBL ATM. Avl Bal:.18. Use UCB Cash Recycler to " +
                    "deposit 24/7. For query: 16419",
            )
        assertThat(atm.matchedRuleId).isEqualTo("ucb-atm-withdrawal-01")
        assertThat(atm.extracted["amount"]).isEqualTo("500.00")
        assertThat(atm.extracted["account_last4"]).isEqualTo("5678")
        assertThat(atm.extracted["balance"]).isEqualTo(".18")

        val deposit =
            categorize(
                "UCB.",
                "Deposit BDT5,000.00 by Card#5678 (CL ID:1000001) on 27/11/26 15:13 at UCB Recycler. For Query: 16419",
            )
        assertThat(deposit.matchedRuleId).isEqualTo("ucb-card-deposit-01")
        assertThat(deposit.extracted["type"]).isEqualTo("credit")

        val otp =
            categorize(
                "UCB.",
                "Your One-Time Password (OTP) is 4321 for Account Deposit Transaction. This OTP will be valid for next 3 minutes.",
            )
        assertThat(otp.category).isEqualTo(Category.OTP)
        assertThat(otp.matchedRuleId).isEqualTo("ucb-otp-01")
        assertThat(otp.extracted["otp_code"]).isEqualTo("4321")
    }

    // ---- BRAC Bank ----

    @Test
    fun `brac bank transfer, credits, ATM withdrawal, card txn, reversal, and OTP match`() {
        val transfer =
            categorize(
                "BRAC BANK",
                "Tk 1,600.00 has been transferred from your BBL A/C: 1**0001 to BKASH wallet: 01800000000. Available balance is Tk " +
                    "420.28. Queries: call 16221.",
            )
        assertThat(transfer.matchedRuleId).isEqualTo("brac-bank-transfer-out-01")
        assertThat(transfer.extracted["amount"]).isEqualTo("1,600.00")
        assertThat(transfer.extracted["account_last4"]).isEqualTo("0001")
        assertThat(transfer.extracted["balance"]).isEqualTo("420.28")
        assertThat(transfer.extracted["type"]).isEqualTo("debit")

        val eft =
            categorize(
                "BRAC BANK",
                "Your BRAC Bank A/C#10000**0001 has been credited by TK 15,400.00 by EFT from other bank. A/C balance is TK 15,400.79. " +
                    "Query:16221.",
            )
        assertThat(eft.matchedRuleId).isEqualTo("brac-bank-eft-credit-01")
        assertThat(eft.extracted["amount"]).isEqualTo("15,400.00")
        assertThat(eft.extracted["type"]).isEqualTo("credit")

        val credit =
            categorize(
                "BRAC BANK",
                "TK 610.00 has been credited to your A/C# 10000**0001 on 23-08-26. Your A/C balance is TK 1,392.13. For Enquiry call: " +
                    "16221",
            )
        assertThat(credit.matchedRuleId).isEqualTo("brac-bank-credit-01")
        assertThat(credit.extracted["amount"]).isEqualTo("610.00")
        assertThat(credit.extracted["type"]).isEqualTo("credit")

        val atm =
            categorize(
                "BRAC BANK",
                "TK 500.00 withdrawn from A/C#10000**0001 on 08-10-26 @06:13 PM from DEMO BRANCH CRM DHAKA. Balance TK 0.34. BRAC Bank.",
            )
        assertThat(atm.matchedRuleId).isEqualTo("brac-bank-atm-withdrawal-01")
        assertThat(atm.extracted["amount"]).isEqualTo("500.00")
        assertThat(atm.extracted["type"]).isEqualTo("debit")

        val cardUsd =
            categorize(
                "BRAC BANK",
                "$ 1.10 transacted at DEMO CLOUD SINGAPORE SG on 14-11-26 @09:19 PM using card#***4321. Balance TK 361.96. BRAC Bank.",
            )
        assertThat(cardUsd.matchedRuleId).isEqualTo("brac-bank-card-txn-01")
        assertThat(cardUsd.extracted["amount"]).isEqualTo("1.10")
        assertThat(cardUsd.extracted["account_last4"]).isEqualTo("4321")
        assertThat(cardUsd.extracted["type"]).isEqualTo("debit")

        val debitCard =
            categorize(
                "BRAC BANK",
                "BDT 500.00 transacted at DEMO PRINT on 14-Nov-2026 10:18:40 PM using Debit Card: 4000-00XX-XXXX-4321. Available " +
                    "balance: BDT 0.00 .Queries: 16221.",
            )
        assertThat(debitCard.matchedRuleId).isEqualTo("brac-bank-card-txn-01")
        assertThat(debitCard.extracted["amount"]).isEqualTo("500.00")
        assertThat(debitCard.extracted["account_last4"]).isEqualTo("4321")

        val reversal =
            categorize(
                "BRAC BANK",
                "Trxn failed at DEMO CLOUD SINGAPORE SG. $ 1.10 returned to A/C#10000**0001 on 14-11-26 @09:19 PM. Balance TK 500.00. " +
                    "BRAC Bank.",
            )
        assertThat(reversal.matchedRuleId).isEqualTo("brac-bank-reversal-01")
        assertThat(reversal.extracted["amount"]).isEqualTo("1.10")
        assertThat(reversal.extracted["type"]).isEqualTo("credit")

        val otp =
            categorize(
                "BRAC BANK",
                "Use OTP: 567890 to proceed with bKash-Beneficiary. This OTP will be valid for 3 minutes. Please do not share it with " +
                    "anyone.",
            )
        assertThat(otp.category).isEqualTo(Category.OTP)
        assertThat(otp.matchedRuleId).isEqualTo("brac-bank-otp-01")
        assertThat(otp.extracted["otp_code"]).isEqualTo("567890")
    }

    // ---- Pattern hygiene ----

    @Test
    fun `bangladesh patterns have no ambiguous lazy run between whitespace gaps`() {
        val ambiguous = Regex("""\\s\+\(?\[\^\\n]\{1,\d+}\?\\s\+""")
        val offenders =
            bundledRules()
                .filter { it.match.regions == listOf("BD") }
                .filter { rule -> rule.match.bodyPattern?.let { ambiguous.containsMatchIn(it) } == true }
                .map { it.id }
        assertThat(offenders).isEmpty()
    }

    @Test
    fun `a whitespace padded body does not stall bangladesh patterns`() {
        val hostile =
            "Payment of Tk 100.00 to " + " ".repeat(500) +
                "is successful. Balance Tk " + "1".repeat(200)
        val startNs = System.nanoTime()
        categorize("bKash", hostile)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000
        assertThat(elapsedMs).isLessThan(1_000)
    }
}
