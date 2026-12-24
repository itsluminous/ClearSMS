package app.clearsms

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import app.clearsms.applock.AppLock
import app.clearsms.applock.AppLockStatus
import app.clearsms.shortcuts.ConversationShortcutSelection
import app.clearsms.ui.applock.AppLockGateModel
import app.clearsms.ui.applock.AppLockHandoff
import app.clearsms.ui.finance.BalanceVisibility
import app.clearsms.ui.navigation.ClearSmsApp
import app.clearsms.work.WorkScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Single-activity, edge-to-edge entry point.
 *
 * Extends [FragmentActivity] (itself a ComponentActivity, so Compose is
 * unaffected) because `androidx.biometric.BiometricPrompt` - the device-lock
 * gate behind Settings → Privacy → Show balance - requires a fragment host.
 *
 * Intent triage (see [IntentTriage]):
 * - ACTION_SEND / ACTION_SENDTO / ACTION_VIEW with sms:/smsto:/mms:/mmsto:
 *   URIs (default SMS app requirement; VIEW is what browsers fire for a
 *   tapped sms: link, issue #32) open the compose screen with recipient/body
 *   prefilled - never auto-sent.
 * - ACTION_VIEW `clearsms://` deep links (notification taps) are translated
 *   into explicit navigation by the composition (LaterIntentTriage) - never
 *   by the NavController's own deep-link handling, which would plain-push a
 *   top-level tab onto the current tab's back stack, and never the compose
 *   screen.
 * - Hostile or malformed deep links from third-party apps are stripped before
 *   they reach the navigation controller.
 */
@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    @Inject
    lateinit var balanceVisibility: BalanceVisibility

    @Inject
    lateinit var appLock: AppLock

    /**
     * Intents that arrive while this activity is already alive - a
     * notification tap with the app in the background is the common case.
     *
     * Only the creation intent reaches the composition by itself (the
     * `initialIntent` handed to ClearSmsApp in onCreate). Without this relay
     * a later `clearsms://conversation/...` was accepted, stored by
     * setIntent, and then read by nobody: the app came to the foreground on
     * whatever screen it was last on, which is exactly the reported "can't
     * open on notification".
     *
     * A channel, not a shared flow: an intent sent before the app's screens
     * are composed (they wait for the first unlock) is kept until they
     * collect it instead of being dropped.
     */
    private val laterIntents = Channel<Intent>(Channel.BUFFERED)

    /**
     * Intents that arrived while the app was locked (GitHub #192). They are
     * delivered only after the unlock, so a notification tap, share,
     * shortcut or link can never navigate - or mark a conversation read -
     * behind the lock screen.
     */
    private val heldIntents = ArrayDeque<Intent>()

    // The app lock's view of this activity, as Compose state written on the
    // main thread in onStart: the first frame after the app comes back
    // already draws the lock screen when it must.
    private val lockStatus = mutableStateOf(AppLockStatus.LOADING)
    private val lockAppearance = mutableStateOf(0)
    private val sharePending = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Defensive: any app can fire clearsms:// VIEW intents at this
        // exported activity. Strip malformed deep links (non-numeric or
        // out-of-range ids, unknown hosts) so they can never crash the
        // navigation graph or navigate anywhere unexpected.
        setIntent(IntentTriage.sanitizeDeepLink(intent))
        val send = IntentTriage.extractSendIntent(intent)
        if (send.rejectedAttachment) {
            // A share with a non-image stream: keep the text, say why the
            // attachment was dropped - never fail the share silently.
            Toast.makeText(this, R.string.share_only_images, Toast.LENGTH_LONG).show()
        }
        sharePending.value = IntentTriage.isComposeIntent(intent)
        observeAppLock()
        val lockModel =
            AppLockGateModel(
                status = lockStatus,
                sharePending = sharePending,
                appearance = lockAppearance,
                handoff = handoff,
                claimAutoPrompt = appLock::claimAutoPrompt,
                onUnlocked = {
                    appLock.unlock()
                    syncLockState()
                },
                onDeviceLockMissing = {
                    appLock.onDeviceLockMissing()
                    syncLockState()
                },
                // Back on the lock screen leaves the app the way Home does;
                // it never finishes the activity, so nothing waiting behind
                // the lock (a share, a draft) is lost.
                onLeave = { moveTaskToBack(true) },
            )
        setContent {
            ClearSmsApp(
                laterIntents = laterIntents.receiveAsFlow(),
                initialIntent = intent,
                initialRecipient = send.recipient,
                initialBody = send.body,
                initialImageUri = send.imageUri,
                initialShareThreadId = send.shareThreadId,
                initialOpenCompose = send.explicitCompose,
                onOnboarded = { WorkScheduler.scheduleAll(applicationContext) },
                appLock = lockModel,
            )
        }
    }

    /**
     * With `singleTop`, a notification tap resumes this instance instead of
     * building a second one, and the intent lands here.
     */
    override fun onNewIntent(intent: Intent) {
        val sanitized = IntentTriage.sanitizeDeepLink(intent) ?: intent
        super.onNewIntent(sanitized)
        setIntent(sanitized)
        // Asked of the lock itself, not the last drawn status: a warm start
        // delivers the intent before onStart has applied the relock rule.
        if (!appLock.isLockedNow()) {
            laterIntents.trySend(sanitized)
        } else {
            heldIntents.addLast(sanitized)
            if (IntentTriage.isComposeIntent(sanitized)) sharePending.value = true
        }
    }

    override fun onStart() {
        super.onStart()
        appLock.onAppVisible()
        syncLockState()
    }

    override fun onStop() {
        super.onStop()
        // Reveal-lifetime rule: balances unlocked via the device-lock gate
        // re-mask whenever the app leaves the foreground (recents, home,
        // another app). A rotation is not "leaving", so configuration
        // changes keep the reveal.
        if (!isChangingConfigurations) balanceVisibility.conceal()
        // The app lock's away clock starts here. A rotation is reported
        // too, so the lock can tell it from leaving.
        appLock.onAppHidden(changingConfigurations = isChangingConfigurations)
    }

    /** Pickers and the unlock sheet the app opens itself never count as leaving it. */
    private val handoff =
        object : AppLockHandoff {
            override fun beforePicker() = appLock.beforeHandoff()

            override fun pickerFailed() = appLock.handoffFailed()

            override fun promptStarted() = appLock.onPromptStarted()

            override fun promptFinished() = appLock.onPromptFinished()
        }

    /**
     * Follows the lock's settings and status for this activity: the recents
     * preview is hidden while Lock app is on, and a lock that opens (unlock,
     * switched off, paused) releases the intents held behind it.
     */
    private fun observeAppLock() {
        lifecycleScope.launch {
            appLock.config
                .map { it?.enabled == true }
                .distinctUntilChanged()
                .collect(::applyRecentsPrivacy)
        }
        lifecycleScope.launch {
            appLock.status.collect { syncLockState() }
        }
    }

    private fun syncLockState() {
        val status = appLock.status.value
        lockStatus.value = status
        lockAppearance.value = appLock.appearance.value
        if (status.open) {
            sharePending.value = false
            while (heldIntents.isNotEmpty()) laterIntents.trySend(heldIntents.removeFirst())
        }
    }

    /**
     * Hides the app's preview in recent apps while Lock app is on. Android
     * 13+ has a switch for exactly that, which leaves screenshots of the
     * unlocked app working; older versions only have FLAG_SECURE, which
     * blocks screenshots too.
     */
    private fun applyRecentsPrivacy(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!hide)
        } else if (hide) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

/**
 * Recipient/body/shared-image extracted from a compose-style intent; all
 * null otherwise. [rejectedAttachment] is true when a share carried a
 * non-image stream (video, audio, arbitrary file) - the share is still
 * honored for its text, with a polite toast about the dropped attachment.
 * [explicitCompose] is true when the intent carried an sms-family URI
 * (`sms:`/`smsto:`/`mms:`/`mmsto:`): the sender explicitly asked for the
 * message composer, so it opens even when there is nothing to prefill
 * (a bare `sms:` link must show an empty composer, not do nothing).
 * [shareThreadId] is the app thread id a Direct Share pick named through
 * `Intent.EXTRA_SHORTCUT_ID` (a conversation shortcut, `thread:<id>`): the
 * composer then prefills that thread's address as the recipient so the share
 * lands in the chosen conversation. Null for every other intent.
 */
internal data class SendIntent(
    val recipient: String?,
    val body: String?,
    val imageUri: String? = null,
    val rejectedAttachment: Boolean = false,
    val explicitCompose: Boolean = false,
    val shareThreadId: Long? = null,
)

/**
 * Pure intent-classification helpers for [MainActivity], extracted for
 * testability.
 *
 * Security note: everything arriving here is untrusted - the activity is
 * exported (launcher + default-SMS-app contract), so a co-installed app can
 * send arbitrary actions, schemes, and extras. Nothing in this object may
 * trigger a send or navigation by itself; it only classifies and validates.
 */
internal object IntentTriage {
    private val NONE = SendIntent(null, null)
    private val SMS_SCHEMES = setOf("sms", "smsto", "mms", "mmsto")

    /**
     * Pulls recipient and prefilled body out of a SEND/SENDTO intent, if any.
     *
     * ACTION_VIEW is honored only for the sms-family schemes: `clearsms://`
     * notification deep links (and any other scheme) must be routed by the
     * navigation graph, not the compose screen.
     *
     * URI parsing (RFC 5724 and what real senders actually emit):
     * - `sms:` URIs are OPAQUE (no `//`), so `Uri.getQueryParameter` throws
     *   and `schemeSpecificPart` comes back pre-decoded - which turns an
     *   encoded `%26` in the body into a bare `&` BEFORE the query is split,
     *   truncating the body (the classic trap). The RAW encoded part is
     *   therefore split by hand and each piece decoded individually.
     * - Recipients: `,` and `;` both separate multiple recipients in the
     *   wild; they are normalized to a comma-separated list. Each part is
     *   percent-decoded (`%2B` -> `+`) and trimmed.
     * - Body: the `body` query value, percent-decoded (spaces as `%20`,
     *   newlines as `%0A`, UTF-8 non-ASCII). A literal `+` stays `+`: the
     *   sms scheme is not form-encoded, per RFC 5724. Extras (`sms_body`,
     *   EXTRA_TEXT) win over the URI body, preserving prior behavior.
     * - Everything is untrusted: `Uri.decode` never throws on malformed
     *   escapes (it substitutes U+FFFD), and nothing here resolves a thread
     *   or sends - the result only PREFILLS the composer.
     */
    fun extractSendIntent(intent: Intent?): SendIntent {
        if (intent == null) return NONE
        val data = intent.data
        val isSmsScheme = data?.scheme?.lowercase() in SMS_SCHEMES
        val isCompose =
            when (intent.action) {
                Intent.ACTION_SEND, Intent.ACTION_SENDTO -> true
                Intent.ACTION_VIEW -> isSmsScheme
                else -> false
            }
        if (!isCompose) return NONE
        // Raw (still-encoded) scheme-specific part. encodedSchemeSpecificPart
        // can itself throw on a degenerate Uri; degrade to nothing rather
        // than crash on hostile input.
        val rawSsp =
            data
                ?.takeIf { isSmsScheme }
                ?.let { runCatching { it.encodedSchemeSpecificPart }.getOrNull() }
        val recipient = rawSsp?.substringBefore('?')?.let(::decodeRecipients)?.takeIf { it.isNotBlank() }
        val uriBody =
            rawSsp
                ?.substringAfter('?', missingDelimiterValue = "")
                ?.let(::bodyQueryParameter)
        val body =
            intent.getStringExtra("sms_body")
                ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                // A share source may attach EXTRA_TEXT as a non-String
                // CharSequence (styled spans); getStringExtra returns null
                // for those, so fall back to the CharSequence form. Never
                // truncated: the user decides what they share.
                ?: runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
                ?: uriBody
        // A shared media stream: only images are accepted (the MMS compose
        // path). The URI itself is untrusted - it is never opened here;
        // the compose screen copies it into app staging immediately, and a
        // revoked/hostile URI degrades to an inline "could not be read".
        val stream =
            runCatching {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            }.getOrNull()
        val isImageShare = intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true
        val imageUri = stream?.takeIf { isImageShare }?.toString()
        val rejectedAttachment = stream != null && !isImageShare
        return SendIntent(
            recipient,
            body,
            imageUri,
            rejectedAttachment,
            explicitCompose = isSmsScheme,
            shareThreadId = shareThreadId(intent),
        )
    }

    /**
     * Whether [intent] asks for the message composer (a share, a SEND/SENDTO,
     * an sms-family link): the lock screen then says the share finishes after
     * the unlock (GitHub #192).
     */
    fun isComposeIntent(intent: Intent?): Boolean {
        val send = extractSendIntent(intent)
        return send.explicitCompose ||
            send.recipient != null ||
            send.body != null ||
            send.imageUri != null ||
            send.rejectedAttachment
    }

    /**
     * The app thread id behind a Direct Share pick, or null. The system
     * launches the `<share-target>` activity with the sharer's ACTION_SEND
     * intent plus [Intent.EXTRA_SHORTCUT_ID] naming the chosen conversation
     * shortcut; only ids in the conversation scheme (`thread:<id>`, see
     * [ConversationShortcutSelection.threadIdOf]) are honoured, anything
     * else - a foreign shortcut id, junk from a co-installed app - yields
     * null and the share opens the composer with no recipient, exactly like
     * a share picked on the app icon. Untrusted like everything else here:
     * the id only PREFILLS a recipient the user still has to send to, the
     * same trust level as a `smsto:` recipient, and it never reveals the
     * address to the sending app.
     */
    private fun shareThreadId(intent: Intent): Long? {
        if (intent.action != Intent.ACTION_SEND) return null
        val id = runCatching { intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID) }.getOrNull() ?: return null
        return ConversationShortcutSelection.threadIdOf(id)
    }

    /**
     * Normalizes the recipient half of an sms-family URI: `//` prefixes from
     * a (non-standard but seen) hierarchical form are dropped, `,`/`;`
     * separators both accepted, each recipient percent-decoded and trimmed,
     * blanks removed. Output is a comma-separated list, or "" when nothing
     * usable remains.
     */
    private fun decodeRecipients(rawTarget: String): String =
        rawTarget
            .trimStart('/')
            .split(',', ';')
            .map { Uri.decode(it).trim() }
            .filter { it.isNotBlank() }
            .joinToString(",")

    /**
     * The percent-decoded `body` value out of a RAW (still-encoded) query
     * string, or null. Splitting happens on the encoded form, so an `%26`
     * inside the body survives as a literal `&`. A `+` is NOT turned into a
     * space (RFC 5724 mandates `%20`; the sms scheme is not form-encoded).
     */
    private fun bodyQueryParameter(rawQuery: String): String? =
        rawQuery
            .split('&')
            .firstOrNull { it.substringBefore('=') == "body" && it.contains('=') }
            ?.substringAfter('=')
            ?.let { runCatching { Uri.decode(it) }.getOrNull() }
            ?.takeIf { it.isNotBlank() }

    /**
     * Returns the intent unchanged unless it is a malformed `clearsms://`
     * deep link, in which case the data (and VIEW action) are dropped so the
     * activity opens on its start destination instead of crashing or
     * mis-navigating.
     */
    fun sanitizeDeepLink(intent: Intent?): Intent? {
        if (intent == null) return null
        val uri = intent.data ?: return intent
        if (!uri.scheme.equals("clearsms", ignoreCase = true)) return intent
        if (intent.action == Intent.ACTION_VIEW && isValidDeepLink(uri)) return intent
        return Intent(intent).setAction(Intent.ACTION_MAIN).setData(null)
    }

    /**
     * Validates the two internal deep-link shapes the app fires from its own
     * notifications: `clearsms://alerts` and
     * `clearsms://conversation/{threadId}[?messageId={id}]` with numeric,
     * non-negative ids. Everything else is rejected.
     */
    fun isValidDeepLink(uri: Uri): Boolean =
        when (uri.host?.lowercase()) {
            "alerts" -> {
                uri.pathSegments.isEmpty()
            }

            "conversation" -> {
                val threadId = uri.pathSegments.singleOrNull()?.toLongOrNull()
                val messageIdParam = runCatching { uri.getQueryParameter("messageId") }.getOrNull()
                val messageIdOk =
                    messageIdParam == null || messageIdParam.toLongOrNull()?.let { it >= -1L } == true
                threadId != null && threadId >= 0L && messageIdOk
            }

            else -> {
                false
            }
        }
}
