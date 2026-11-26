package app.clearsms.domain.parser

import app.clearsms.domain.model.AccountType
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.TransactionType
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class TransactionParserTest {
    private val parser = TransactionParser()

    @Test
    fun `a receipt's card funding clause is detected, a card mention is not`() {
        assertThat(
            parser.namesCardFunding(
                "Your payment of Rs.2500.00 to Sample Biller from visa credit card has been made successfully.",
            ),
        ).isTrue()
        assertThat(parser.namesCardFunding("Rs.499 paid using your Example Bank Credit Card at Sample Store.")).isTrue()
        assertThat(parser.namesCardFunding("Payment of Rs.120 via Mastercard was successful.")).isTrue()
        assertThat(parser.namesCardFunding("Your wallet payment of Rs.2500.00 to Sample Merchant was successful.")).isFalse()
        assertThat(parser.namesCardFunding("Apply for a credit card today and get Rs.500 cashback.")).isFalse()
        assertThat(parser.namesCardFunding("Rs.500 debited from A/c XX1234 for your credit card bill.")).isFalse()
        // A card named outside the payment's own sentence, a card as the
        // destination, and network badges are not funding clauses.
        assertThat(
            parser.namesCardFunding(
                "Your payment of Rs.500.00 to Sample Biller was successful. Next time pay with your credit card for 5% off.",
            ),
        ).isFalse()
        assertThat(parser.namesCardFunding("Payment of Rs.5000 from your bank account to credit card is successful.")).isFalse()
        assertThat(parser.namesCardFunding("Payment of Rs.5000 made with your credit card bill payment option.")).isFalse()
        assertThat(parser.namesCardFunding("Payment of Rs.300 to Sample Store successful, secured by Visa.")).isFalse()
        assertThat(parser.namesCardFunding("Verified by Visa: payment of Rs.300 to Sample Store successful.")).isFalse()
        assertThat(parser.namesCardFunding("Thank you for paying by credit card.")).isFalse()
        // The first REAL amount anchors the clause; a card named before it,
        // after a missing space, or as another source or destination is not
        // a funding clause.
        assertThat(
            parser.namesCardFunding(
                "Earn 5 pts on every Rs.100 spent using your credit card. Your wallet payment of Rs.2500.00 was successful.",
                amount = 2500.0,
            ),
        ).isFalse()
        assertThat(parser.namesCardFunding("Payment of Rs.500.00 was successful.Next time pay with your credit card.")).isFalse()
        assertThat(parser.namesCardFunding("Payment of Rs.500.00 done; pay with your credit card next time.")).isFalse()
        assertThat(parser.namesCardFunding("Rs.500 moved from your wallet towards credit card dues.")).isFalse()
        assertThat(parser.namesCardFunding("Rs.500 paid from savings into your credit card.")).isFalse()
        assertThat(parser.namesCardFunding("Rs.500 paid with your credit card bills option.")).isFalse()
        assertThat(parser.namesCardFunding("Payment of Rs.300 successful, protected  by Visa.")).isFalse()
        assertThat(parser.namesCardFunding("Rs.500 paid to Sample Traders Pvt Ltd. Next time pay using your credit card.")).isFalse()
        assertThat(
            parser.namesCardFunding(
                "Earn 5 pts on every Rs.100 spent using your credit card. Your wallet payment of Rs.100.00 was successful.",
                amount = 100.0,
            ),
        ).isFalse()
    }

    @Test
    fun `card funding is found after other currency markers, abbreviations and a spurious rs`() {
        assertThat(
            parser.namesCardFunding("Your payment of LKR 2,500.00 to Sample Biller from visa credit card has been made successfully."),
        ).isTrue()
        assertThat(parser.namesCardFunding("Rs.2500.00 to Sample Biller (Pvt) Ltd. from visa credit card was successful.")).isTrue()
        assertThat(parser.namesCardFunding("Rs.2500.00 (fee Rs. 25) to Sample Biller paid using your credit card.")).isTrue()
        assertThat(parser.namesCardFunding("Rs.499 paid using your Bank of Sample Credit Card at Sample Store.")).isTrue()
        assertThat(
            parser.namesCardFunding("Your payment of Rs.499.00 to sample.example.com from visa credit card has been made successfully."),
        ).isTrue()
        assertThat(parser.namesCardFunding("Rs.2500.00 paid to Sample Ref No. 12345 using your credit card.")).isTrue()
        assertThat(
            parser.namesCardFunding("Dear Customers, your payment of Rs.2500.00 to Sample Biller from visa credit card is done."),
        ).isTrue()
    }

    @Test
    fun `a card alert with a last-4 records a card payment, a savings debit does not`() {
        val card = "Rs.2500.00 spent on Example Bank Credit Card XX1234 at SAMPLEPAY on 02-08-26."
        assertThat(parser.recordsCardPayment(parser.parse("EXAMPLEBANK", card)!!, card)).isTrue()
        val savings = "Sent Rs.500.00 From HDFC Bank A/C x1234 To SWIGGY On 12/07/26 Ref 519912345678"
        assertThat(parser.recordsCardPayment(parser.parse("VM-HDFCBK-S", savings)!!, savings)).isFalse()
    }

    @Test
    fun `hdfc sent from account debit`() {
        val result =
            parser.parse(
                "VM-HDFCBK-S",
                "Sent Rs.500.00 From HDFC Bank A/C x1234 To SWIGGY On 12/07/26 Ref 519912345678 Not You? Call 18002586161",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(500.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.accountLast4).isEqualTo("1234")
        assertThat(result.merchantName).isEqualTo("SWIGGY")
        assertThat(result.bankName).isEqualTo("HDFC Bank")
        assertThat(result.referenceNumber).isEqualTo("519912345678")
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.FOOD)
    }

    @Test
    fun `icici upi debit`() {
        val result =
            parser.parse(
                "AD-ICICIB",
                "ICICI Bank Acct XX823 debited for Rs 4,500.00 on 15-Jul-26; PRIYA SHARMA credited. UPI:521912345678. Call 18002662 for dispute.",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(4500.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.accountLast4).isEqualTo("823")
        assertThat(result.bankName).isEqualTo("ICICI Bank")
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.TRANSFER)
    }

    @Test
    fun `sbi neft credit with balance`() {
        val result =
            parser.parse(
                "SBIINB",
                "Dear Customer, INR 25,000.00 credited to your A/c No XX4321 on 01/07/26 by NEFT Ref no CMS123456789. Avl Bal INR 45,230.50-SBI",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(25000.0)
        assertThat(result.type).isEqualTo(TransactionType.CREDIT)
        assertThat(result.accountLast4).isEqualTo("4321")
        assertThat(result.balance).isEqualTo(45230.50)
        assertThat(result.referenceNumber).isEqualTo("CMS123456789")
        // "SBI" resolves to the canonical institution name so it can never
        // split into a second account card next to "State Bank of India".
        assertThat(result.bankName).isEqualTo("State Bank of India")
    }

    @Test
    fun `axis card spend`() {
        val result =
            parser.parse(
                "AX-AXISBK",
                "Spent Card no. XX5678 INR 1,299.00 12-07-26 19:20:11 AMAZON Avl Lmt INR 98,701.00 SMS BLOCK 5678 to 919951860002 - Axis Bank",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(1299.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.accountLast4).isEqualTo("5678")
        assertThat(result.accountType).isEqualTo(AccountType.CREDIT_CARD)
        assertThat(result.bankName).isEqualTo("Axis Bank")
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.SHOPPING)
    }

    @Test
    fun `upi debit to vpa`() {
        val result =
            parser.parse(
                "VK-ICICIT",
                "Rs.250.00 debited from A/c XX9805 to VPA merchant@okicici on 20-07-26. Ref No 020520123456. Avl Bal Rs.5,000.25 - ICICI Bank.",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(250.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.merchantName).isEqualTo("merchant@okicici")
        assertThat(result.accountLast4).isEqualTo("9805")
        assertThat(result.balance).isEqualTo(5000.25)
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.TRANSFER)
    }

    @Test
    fun `credit card payment received`() {
        val result =
            parser.parse(
                "KOTAKB",
                "Payment of Rs.10,000.00 received on your Kotak Credit Card xx4400 on 18-07-26. Available limit Rs.90,000.00.",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(10000.0)
        assertThat(result.type).isEqualTo(TransactionType.CREDIT)
        assertThat(result.accountLast4).isEqualTo("4400")
        assertThat(result.accountType).isEqualTo(AccountType.CREDIT_CARD)
        assertThat(result.bankName).isEqualTo("Kotak Mahindra Bank")
    }

    @Test
    fun `atm withdrawal`() {
        val result =
            parser.parse(
                "HDFCBK",
                "Rs.5000 withdrawn from HDFC Bank ATM from A/c XX1234 on 22-07-26. Avl Bal Rs.32,450.75",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(5000.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.balance).isEqualTo(32450.75)
    }

    @Test
    fun `atm withdrawal with ellipsis masked tail and Avlbal Amt balance`() {
        // BOB ATM shape: the tail is masked with dots ("...2871", not
        // "XX2871") and the balance is written "Avlbal Amt:Rs.X". The
        // trailing dispensing-failure advisory ("will be automatically
        // reversed") must neither veto the debit nor flip it to a credit.
        val result =
            parser.parse(
                "BOBTXN",
                "Rs.4500.00 withdrawn from A/c ...2871 at ATM TID 9QYyyyk47 Ref.3186 " +
                    "Avlbal Amt:Rs.6120.55(12-09-2026 14:05:09).In case your a/c is debited but cash is " +
                    "not dispensed from the ATM, the transaction will be automatically reversed within " +
                    "48 hours. TC apply. If not used by you, call 18005701-BOB",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(4500.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.accountLast4).isEqualTo("2871")
        assertThat(result.balance).isEqualTo(6120.55)
        assertThat(result.accountType).isEqualTo(AccountType.SAVINGS)
        assertThat(result.bankName).isEqualTo("Bank of Baroda")
    }

    @Test
    fun `atm withdrawal with hyphen separated Avlbal Amt balance`() {
        // Same BOB ATM shape but the balance separator is a hyphen
        // ("Avlbal Amt-Rs.X"), another template in the wild. The balance
        // must still be read, not silently dropped.
        val result =
            parser.parse(
                "BOBSMS",
                "Rs.4500.00 withdrawn from A/c ...2871 at ATM TID 9QYyyyk47 Ref.3186 " +
                    "Avlbal Amt-Rs.9234.31",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(4500.0)
        assertThat(result.type).isEqualTo(TransactionType.DEBIT)
        assertThat(result.accountLast4).isEqualTo("2871")
        assertThat(result.balance).isEqualTo(9234.31)
    }

    @Test
    fun `single period before digits is never an ellipsis mask`() {
        // Only 2-3 dots read as an ellipsis mask. A single dot stays
        // punctuation, so a sentence period can never start a tail.
        val result =
            parser.parse(
                "BOBTXN",
                "Rs.900.00 debited from a/c .9021 today. Avl Bal Rs.100.00",
            )
        assertThat(result?.accountLast4).isNull()
    }

    @Test
    fun `salary credit with indian comma grouping`() {
        val result =
            parser.parse(
                "SBIBNK",
                "Your A/c XX0987 is credited with Rs.85,000.00 on 01-07-26 (Salary for Jun). Avl Bal: Rs.1,02,340.00",
            )
        assertThat(result).isNotNull()
        assertThat(result!!.amount).isEqualTo(85000.0)
        assertThat(result.type).isEqualTo(TransactionType.CREDIT)
        assertThat(result.balance).isEqualTo(102340.0)
    }

    @Test
    fun `uber maps to transportation`() {
        val result = parser.parse("HDFCBK", "Rs.230.00 paid to UBER India via UPI from A/c XX1111 on 12-07-26")
        assertThat(result).isNotNull()
        assertThat(result!!.merchantName).isEqualTo("UBER India")
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.TRANSPORTATION)
    }

    @Test
    fun `netflix maps to entertainment`() {
        val result = parser.parse("ICICIB", "Rs.649.00 debited from A/c XX2222 towards NETFLIX subscription on 01-07-26")
        assertThat(result).isNotNull()
        assertThat(result!!.merchantName).isEqualTo("NETFLIX subscription")
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.ENTERTAINMENT)
    }

    @Test
    fun `apollo maps to hospital`() {
        val result = parser.parse("AXISBK", "Rs.850.00 paid at APOLLO PHARMACY on 12-07-26 from A/c XX3333")
        assertThat(result).isNotNull()
        assertThat(result!!.merchantName).isEqualTo("APOLLO PHARMACY")
        assertThat(result.merchantCategory).isEqualTo(MerchantCategory.HOSPITAL)
    }

    @Test
    fun `zerodha maps to investment`() {
        val result = parser.parse("HDFCBK", "Rs.10,000.00 debited from A/c XX4444 towards ZERODHA mutual fund SIP")
        assertThat(result).isNotNull()
        assertThat(result!!.merchantCategory).isEqualTo(MerchantCategory.INVESTMENT)
    }

    @Test
    fun `electricity maps to utility bill`() {
        val result = parser.parse("PYTMPB", "Rs.1,540.00 paid towards ELECTRICITY bill for consumer 123456 via UPI")
        assertThat(result).isNotNull()
        assertThat(result!!.merchantCategory).isEqualTo(MerchantCategory.UTILITY_BILL)
    }

    @Test
    fun `otp message is not a transaction`() {
        val result = parser.parse("HDFCBK", "Your OTP is 482910 for txn of Rs.4,500 at Amazon. Do not share it with anyone.")
        assertThat(result).isNull()
    }

    @Test
    fun `promotional offer is not a transaction`() {
        val result = parser.parse("VM-OFFERS", "Flat 40% off up to Rs.100 on your first order. Order now! T&C apply.")
        assertThat(result).isNull()
    }

    @Test
    fun `promotional and credit advance messages are not transactions`() {
        val messages =
            listOf(
                "Weekend offer at Example Pizza! Buy 2 Large Pizzas and get 1 FREE or Rs2000 OFF. " +
                    "Purchased pizza should be from the same range. StopAd? SMS NO EXAMPLE to 7000000000",
                "Get a 10% Cashback on your 2nd utility bill paid over Rs 500/- between 5PM and 7PM today. " +
                    "StopAd? SMS NO ExamplePay to 7000000000",
                "Convert ANY purchase over Rs 25,000/- into a 0% Payment Plan with Example Credit Cards. " +
                    "Valid till 31-Oct.",
                "Grab the best-selling 4G device for just Rs. 7,900.10. Eligible to purchase up to 2 devices! " +
                    "Offer valid until 31st December 2026. T&C apply.",
                "Dear customer, you have received an Auto Loan of Rs. 100/-. The processing fee of Rs.2/- " +
                    "will not be charged if you reload within next 24 hours.",
                "Dear customer, You have received Rs. 100/- Bonus.",
            )
        messages.forEach { body ->
            assertWithMessage(body.take(60)).that(parser.parse("EXAMPLE", body)).isNull()
        }
    }

    @Test
    fun `completed transactions survive promotional and inquiry boilerplate`() {
        val messages =
            listOf(
                "Purchase at EXAMPLE STORE for Rs.1,250.00 on 12/08/2026 has been authorised. T&C apply.",
                "Rs.750.00 debited from A/c XX1234 on 12-08-2026. Avl Bal Rs.5,000.00. Offer valid this week.",
                "Rs.2,000.00 credited to A/c **4321 on 12-08-2026. For inquiries call 1800000000.",
                "Payment of Rs.850.00 has been paid successfully for your utility bill. T&C apply.",
                "Recharge of Rs.239.00 paid successfully. For inquiries call 1800000000.",
                "Payment of Rs.10,000.00 received on your Example Credit Card ending 4400. T&C apply.",
                "Thank you for shopping with EXAMPLE OUTLET. You have made a purchase of Rs. 6999.00. " +
                    "Bill No. AB0001. Enjoy 10% off on your next visit. T&C apply.",
            )
        messages.forEach { body ->
            assertWithMessage(body.take(60)).that(parser.parse("EXAMPLE", body)).isNotNull()
        }
    }

    @Test
    fun `ussd code is not masked account evidence`() {
        assertThat(parser.hasCompletedTransactionEvidence("Card #1234")).isTrue()
        assertThat(parser.hasCompletedTransactionEvidence("Dial #1234# for the offer")).isFalse()
    }

    @Test
    fun `credit without amount is not a transaction`() {
        val result = parser.parse("REWARDS", "Your account has been credited with reward points for your last purchase.")
        assertThat(result).isNull()
    }

    @Test
    fun `balance alert is not a transaction`() {
        val result = parser.parse("SBIBNK", "Avl Bal in A/c XX1234 is Rs.5,000.00 as on 20-07-26. Missed call to 09223766666 for balance.")
        assertThat(result).isNull()
    }
}
