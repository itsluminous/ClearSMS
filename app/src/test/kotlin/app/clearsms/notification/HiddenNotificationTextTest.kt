package app.clearsms.notification

import android.app.Notification
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import app.clearsms.R
import app.clearsms.data.db.MessageEntity
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.NotificationAction
import app.clearsms.domain.model.OtpDisplaySize
import app.clearsms.domain.model.SubCategory
import app.clearsms.testing.FakeSettingsRepository
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Settings > Privacy > Hide message text in notifications (GitHub #192):
 * while the app is locked a message notification names the sender and says
 * "New message", nothing more. All message text here is synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class HiddenNotificationTextTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val iconFactory = SenderIconFactory(context)

    private val rawResolver =
        object : NotificationSenderResolver(
            context,
            app.clearsms.sms.ContactsSource(context),
            SenderIdLookup { null },
        ) {
            override fun resolve(sender: String) = NotificationSender(name = "Synthetic Sender", monogram = "S")
        }

    private val notifier =
        MessageNotifier(
            context,
            rawResolver,
            iconFactory,
            NotificationSectionGate(FakeSettingsRepository()),
            MutedSenderGate(FakeSettingsRepository()),
        )

    private val body = "synthetic secret body 4242"

    private val message =
        MessageEntity(
            id = 9L,
            threadId = 77L,
            sender = "+15550100",
            normalizedSender = "15550100",
            body = body,
            timestamp = 2_000L,
            category = Category.PERSONAL,
        )

    private val actions = setOf(NotificationAction.MARK_READ, NotificationAction.REPLY, NotificationAction.SHARE)

    private fun allText(n: Notification): String {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        return listOfNotNull(
            n.extras.getCharSequence(Notification.EXTRA_TITLE),
            n.extras.getCharSequence(Notification.EXTRA_TEXT),
            n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            n.tickerText,
        ).joinToString(" ") + style?.messages.orEmpty().joinToString(" ") { it.text.toString() }
    }

    @Test
    fun `hidden text keeps the sender and says New message`() {
        val n = notifier.build(message, actions, hideText = true)
        val hidden = context.getString(R.string.notification_text_hidden)
        assertThat(n.extras.getCharSequence(Notification.EXTRA_TITLE).toString()).isEqualTo("Synthetic Sender")
        assertThat(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).isEqualTo(hidden)
        assertThat(allText(n)).doesNotContain(body)
        assertThat(allText(n)).contains(hidden)
    }

    @Test
    fun `reply and mark as read stay, share opens the app behind the lock`() {
        val n = notifier.build(message, actions, hideText = true)
        val titles = n.actions.orEmpty().map { it.title.toString() }
        assertThat(titles)
            .containsExactly(
                context.getString(R.string.notification_action_mark_read),
                context.getString(R.string.notification_reply_label),
                context.getString(R.string.notification_action_share),
            ).inOrder()
        val share = n.actions.single { it.title.toString() == context.getString(R.string.notification_action_share) }
        // The same tap target as the notification itself - not a chooser
        // that would preview the hidden text.
        assertThat(share.actionIntent).isEqualTo(n.contentIntent)
    }

    @Test
    fun `delete is left to the app while the text is hidden`() {
        // Review round 1, F8: deleting from the shade acts on a message
        // nobody could read there.
        val withDelete = actions + NotificationAction.DELETE
        val hidden = notifier.build(message, withDelete, hideText = true)
        assertThat(hidden.actions.orEmpty().map { it.title.toString() })
            .doesNotContain(context.getString(R.string.action_delete))
        val shown = notifier.build(message, withDelete)
        assertThat(shown.actions.orEmpty().map { it.title.toString() })
            .contains(context.getString(R.string.action_delete))
    }

    private val otpNotifier =
        OtpNotifier(
            context,
            rawResolver,
            iconFactory,
            NotificationSectionGate(FakeSettingsRepository()),
            MutedSenderGate(FakeSettingsRepository()),
        )

    private fun otpBody(n: Notification): TextView = n.bigContentView.apply(context, FrameLayout(context)).findViewById(R.id.otp_body)

    @Test
    fun `an OTP keeps its code and drops the rest of the message`() {
        // Review round 1, F3: bank OTP texts carry amounts and merchants.
        val otpMessage = message.copy(body = "Synthetic OTP 482913 for a 4242 payment", category = Category.OTP)
        val hidden =
            otpNotifier.build(otpMessage, "482913", OtpDisplaySize.DEFAULT, MessageNotifier.DEFAULT_SELECTED, hideBody = true)
        assertThat(otpBody(hidden).visibility).isEqualTo(View.GONE)
        assertThat(hidden.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo(OtpNotifier.buildTitle("482913").toString())
        assertThat(allText(hidden)).doesNotContain("4242")

        val shown = otpNotifier.build(otpMessage, "482913", OtpDisplaySize.DEFAULT, MessageNotifier.DEFAULT_SELECTED)
        assertThat(otpBody(shown).text.toString()).isEqualTo(otpMessage.body)
    }

    @Test
    fun `an OTP keeps Copy and drops Delete while the text is hidden`() {
        // Review round 2, R2-F7.
        val otpMessage = message.copy(body = "Synthetic OTP 482913", category = Category.OTP)
        val withDelete = MessageNotifier.DEFAULT_SELECTED + NotificationAction.DELETE + NotificationAction.COPY_OTP
        val hidden = otpNotifier.build(otpMessage, "482913", OtpDisplaySize.DEFAULT, withDelete, hideBody = true)
        val titles = hidden.actions.orEmpty().map { it.title.toString() }
        assertThat(titles).doesNotContain(context.getString(R.string.action_delete))
        assertThat(titles).contains(context.getString(R.string.action_copy))
        val shown = otpNotifier.build(otpMessage, "482913", OtpDisplaySize.DEFAULT, withDelete)
        assertThat(shown.actions.orEmpty().map { it.title.toString() }).contains(context.getString(R.string.action_delete))
    }

    @Test
    fun `a bill reminder shows only its title while the text is hidden`() {
        val reminders = ReminderNotifier(context, NotificationSectionGate(FakeSettingsRepository()))
        val hidden = reminders.build(1L, "Synthetic Bank", "4242", 1234.0, hideDetails = true)
        assertThat(hidden.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            .isEqualTo(context.getString(R.string.bill_due_title))
        assertThat(allText(hidden)).doesNotContain("4242")
        assertThat(allText(hidden)).doesNotContain("Synthetic Bank")
        val shown = reminders.build(1L, "Synthetic Bank", "4242", 1234.0)
        assertThat(allText(shown)).contains("Synthetic Bank")
    }

    @Test
    fun `without the setting the notification is unchanged`() {
        val shown = notifier.build(message, actions)
        assertThat(shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).isEqualTo(body)
        val share = shown.actions.single { it.title.toString() == context.getString(R.string.notification_action_share) }
        assertThat(share.actionIntent).isNotEqualTo(shown.contentIntent)
    }

    @Test
    fun `a scam warning keeps the warning and drops the text`() {
        val scam = message.copy(subCategory = SubCategory.SCAM)
        val n = notifier.buildScam(scam, hideText = true)
        assertThat(allText(n)).doesNotContain(body)
        assertThat(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            .isEqualTo(context.getString(R.string.scam_warning_text, "Synthetic Sender"))
    }
}
