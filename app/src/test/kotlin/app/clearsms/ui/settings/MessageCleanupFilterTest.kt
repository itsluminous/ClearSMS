package app.clearsms.ui.settings

import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.util.concurrent.TimeUnit

/** Settings → "Clean up messages": what a filter selects, and what it must never touch. */
class MessageCleanupFilterTest {
    private fun filter(
        vararg kinds: CleanupKind,
        sender: String = "",
        card: String = "",
    ) = MessageCleanupFilter(kinds.toSet(), CleanupAge.ANY_AGE, sender, card)

    private fun MessageCleanupFilter.matches(
        body: String,
        category: Category = Category.IMPORTANT,
        subCategory: SubCategory? = SubCategory.TRANSACTION,
        sender: String = "VM-DEMOBK-S",
        normalizedSender: String = "DEMOBK",
    ) = matches(sender, normalizedSender, body, category, subCategory)

    @Test
    fun `money kind covers transactions, bank alerts, bills and recharges only`() {
        val money = filter(CleanupKind.MONEY)
        for (sub in listOf(SubCategory.TRANSACTION, SubCategory.BANK_ALERT, SubCategory.BILL, SubCategory.RECHARGE)) {
            assertWithMessage("$sub").that(money.matches("x", subCategory = sub)).isTrue()
        }
        for (sub in listOf(SubCategory.DELIVERY, SubCategory.GENERAL, null)) {
            assertWithMessage("$sub").that(money.matches("x", subCategory = sub)).isFalse()
        }
    }

    @Test
    fun `records people keep are never offered by any kind`() {
        val everything = filter(*CleanupKind.entries.toTypedArray())
        val kept =
            listOf(
                SubCategory.INVESTMENT,
                SubCategory.MUTUAL_FUND,
                SubCategory.FIXED_DEPOSIT,
                SubCategory.GOVERNMENT,
                SubCategory.TRAVEL,
                SubCategory.APPOINTMENT,
            )
        for (sub in kept) {
            assertWithMessage("$sub").that(everything.matches("x", subCategory = sub)).isFalse()
        }
        assertThat(everything.matches("hi", category = Category.PERSONAL, subCategory = null)).isFalse()
        assertThat(everything.categories).doesNotContain(Category.PERSONAL)
    }

    @Test
    fun `whole-category kinds ignore the sub-category`() {
        assertThat(filter(CleanupKind.PROMOTIONAL).matches("x", Category.PROMOTIONAL, SubCategory.OFFER)).isTrue()
        assertThat(filter(CleanupKind.PROMOTIONAL).matches("x", Category.PROMOTIONAL, null)).isTrue()
        assertThat(filter(CleanupKind.SPAM).matches("x", Category.SPAM, SubCategory.SCAM)).isTrue()
        assertThat(filter(CleanupKind.OTP).matches("x", Category.OTP, null)).isTrue()
        assertThat(filter(CleanupKind.OTP).matches("x", Category.PROMOTIONAL, null)).isFalse()
    }

    @Test
    fun `sender query matches the normalized or raw sender, case-insensitively`() {
        val f = filter(CleanupKind.MONEY, sender = " hdfc ")
        assertThat(f.matches("x", sender = "VM-HDFCBK-S", normalizedSender = "HDFCBK")).isTrue()
        assertThat(f.matches("x", sender = "AD-HDFCBN", normalizedSender = "AD-HDFCBN")).isTrue()
        assertThat(f.matches("x", sender = "VM-ICICIB", normalizedSender = "ICICIB")).isFalse()
    }

    @Test
    fun `card ending matches the tails banks write`() {
        val f = filter(CleanupKind.MONEY, card = "4321")
        val tails =
            listOf(
                "Spent Rs.500 On HDFC Bank Card 4321 At DEMO On 2026-01-01",
                "Rs.500 debited from A/c XX4321 on 01-01-26",
                "Payment received towards your credit card ending with 4321",
                "statement for AMEX Card **********74321 has been generated",
                "You've spent INR 10 on your AMEX card ** 74321 at DEMO",
                "Txn Rs.10 On HDFC Bank Card x4321 At demo@upi by UPI",
                "a/c no. XXXXXX4321 credited",
            )
        for (body in tails) assertWithMessage(body).that(f.matches(body)).isTrue()
    }

    @Test
    fun `card ending ignores amounts, references and other cards`() {
        val f = filter(CleanupKind.MONEY, card = "4321")
        val others =
            listOf(
                "Rs 4321 debited from A/c XX9999",
                "Txn Rs.10 On HDFC Bank Card 9999 Ref 543214321",
                "Spent Rs.500 On HDFC Bank Card 43210 At DEMO",
                "UPI ref 984321 credited to A/c XX1111",
            )
        for (body in others) assertWithMessage(body).that(f.matches(body)).isFalse()
    }

    @Test
    fun `validity needs a kind and a 3 to 6 digit ending when one is given`() {
        assertThat(filter().isValid).isFalse()
        assertThat(filter(CleanupKind.SPAM).isValid).isTrue()
        assertThat(filter(CleanupKind.SPAM, card = "12").isValid).isFalse()
        assertThat(filter(CleanupKind.SPAM, card = "123").isValid).isTrue()
        assertThat(filter(CleanupKind.SPAM, card = "1234567").isValid).isFalse()
        assertThat(filter(CleanupKind.SPAM, card = "12a4").isValid).isFalse()
    }

    @Test
    fun `age cutoffs are fixed day counts and any-age matches everything`() {
        val now = TimeUnit.DAYS.toMillis(5000)
        assertThat(CleanupAge.ANY_AGE.cutoffMs(now)).isEqualTo(Long.MAX_VALUE)
        assertThat(CleanupAge.OLDER_THAN_3_YEARS.cutoffMs(now)).isEqualTo(now - TimeUnit.DAYS.toMillis(1095))
        assertThat(CleanupAge.OLDER_THAN_3_MONTHS.cutoffMs(now)).isEqualTo(now - TimeUnit.DAYS.toMillis(90))
    }
}
