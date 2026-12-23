package app.clearsms.domain.parser

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Unit contract of [TransactionParser.normalizeMerchantCandidate] - the single
 * cleanup applied to every rule-supplied merchant extract and the parser's own
 * "Info:" narration, so raw narration captures can never ship as titles.
 */
class MerchantNormalizationTest {
    private val parser = TransactionParser()

    @Test
    fun `strips leading masked reference and trailing month-year`() {
        assertThat(parser.normalizeMerchantCandidate("XXXXXXXXXX6894- RD Installment-Jul 2026"))
            .isEqualTo("RD Installment")
    }

    @Test
    fun `strips trailing month-year only`() {
        assertThat(parser.normalizeMerchantCandidate("Salary Jan 2026")).isEqualTo("Salary")
    }

    @Test
    fun `clean names pass through unchanged`() {
        assertThat(parser.normalizeMerchantCandidate("Uber")).isEqualTo("Uber")
        assertThat(parser.normalizeMerchantCandidate("HDFC Flexi Cap Fund")).isEqualTo("HDFC Flexi Cap Fund")
        assertThat(parser.normalizeMerchantCandidate("Prepaid Recharge")).isEqualTo("Prepaid Recharge")
    }

    @Test
    fun `pure reference captures are rejected`() {
        assertThat(parser.normalizeMerchantCandidate("XXXXXXXXXX6894-")).isNull()
        assertThat(parser.normalizeMerchantCandidate("UPI-519876543210")).isNull()
    }

    @Test
    fun `leftover long digit runs are rejected`() {
        assertThat(parser.normalizeMerchantCandidate("Order 7481038541423177728")).isNull()
    }

    @Test
    fun `short digits inside a name survive`() {
        assertThat(parser.normalizeMerchantCandidate("Store 24")).isEqualTo("Store 24")
    }

    @Test
    fun `upi handles are kept verbatim even with digit runs`() {
        // A UPI handle is an identifier, not narration: the digits ARE the
        // name (phone-number VPAs, gpay-/rzp- merchant handles).
        assertThat(parser.normalizeMerchantCandidate("9123456789@ybl")).isEqualTo("9123456789@ybl")
        assertThat(parser.normalizeMerchantCandidate("gpay-11223344556@okbizaxis"))
            .isEqualTo("gpay-11223344556@okbizaxis")
        assertThat(parser.normalizeMerchantCandidate("shopdemo123456.rzp-AbCdEf123GhIjK@rxairtel"))
            .isEqualTo("shopdemo123456.rzp-AbCdEf123GhIjK@rxairtel")
        assertThat(parser.normalizeMerchantCandidate("paytmqrdemo12@ptys")).isEqualTo("paytmqrdemo12@ptys")
    }

    @Test
    fun `text that only contains a handle is still normalized`() {
        // Only a WHOLE capture shaped like a payee handle bypasses the cleanup.
        assertThat(parser.normalizeMerchantCandidate("UPI-519876543210-9123456789@ybl")).isNull()
        assertThat(parser.normalizeMerchantCandidate("519876543210 9123456789@ybl")).isNull()
        assertThat(parser.normalizeMerchantCandidate("@ybl")).isNull()
    }

    @Test
    fun `references dressed as handles are rejected`() {
        assertThat(parser.normalizeMerchantCandidate("519876543210-9123456789@ybl")).isNull()
        assertThat(parser.normalizeMerchantCandidate("UPI519876543210-9123456789@ybl")).isNull()
        assertThat(parser.normalizeMerchantCandidate("MB-519876543210-demo@ybl")).isNull()
        // A UPI mandate number is a reference shaped like a handle.
        assertThat(parser.normalizeMerchantCandidate("4e6c1da5c2cbf333e063b22fb00aef94@oksbi")).isNull()
    }

    @Test
    fun `a narration word glued on after the handle is not part of it`() {
        assertThat(parser.normalizeMerchantCandidate("9123456789@ybl.Ref")).isNull()
        assertThat(parser.normalizeMerchantCandidate("9123456789@ybl.AvlBal")).isNull()
        assertThat(parser.normalizeMerchantCandidate("9123456789@ybl.Ref512345678905")).isNull()
        assertThat(parser.normalizeMerchantCandidate("9123456789@ybl.RefNo")).isNull()
        assertThat(parser.normalizeMerchantCandidate("9123456789@ybl.RRN")).isNull()
        assertThat(parser.normalizeMerchantCandidate("shop@okaxis.online")).isEqualTo("shop@okaxis.online")
        assertThat(parser.normalizeMerchantCandidate("shop.demo@upi.example")).isEqualTo("shop.demo@upi.example")
    }

    @Test
    fun `account-number handles are not surfaced as titles`() {
        assertThat(parser.normalizeMerchantCandidate("123456789012@BARB0DEMO01.ifsc.npci")).isNull()
    }

    @Test
    fun `rail-led handles are rejected even without a long reference`() {
        assertThat(parser.normalizeMerchantCandidate("UPI-9123456789@ybl")).isNull()
        assertThat(parser.normalizeMerchantCandidate("IMPS_9123456789@ybl")).isNull()
    }

    @Test
    fun `digit-bearing handle detection follows the generic cleanup exactly`() {
        assertThat(UpiHandles.isDigitBearingPayeeHandle("9123456789@ybl")).isTrue()
        assertThat(UpiHandles.isDigitBearingPayeeHandle("gpay-11223344556@okbizaxis")).isTrue()
        // The generic cleanup strips "12-" and keeps "shop@ybl": that title
        // existed before, so it is not treated as new.
        assertThat(UpiHandles.isDigitBearingPayeeHandle("12-shop@ybl")).isFalse()
        assertThat(UpiHandles.isDigitBearingPayeeHandle("shopkeeper.demo@ptys")).isFalse()
    }
}
