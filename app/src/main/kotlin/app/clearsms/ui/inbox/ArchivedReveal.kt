package app.clearsms.ui.inbox

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.res.Configuration
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.clearsms.R
import app.clearsms.ui.common.rememberDisplayLocale
import app.clearsms.ui.components.AvatarDefaults
import java.text.NumberFormat
import kotlin.math.roundToInt

/**
 * What the inbox's hidden Archived row shows (issue #184): how many
 * conversations are archived - ALL of them, whatever pill or Unread view the
 * inbox is on - and the names of the newest few. A count of 0 is a real
 * state: with archiving on the row still unfolds, and says nothing is
 * archived.
 */
data class ArchivedRowSummary(
    val count: Int,
    val newestNames: List<String>,
) {
    /** Conversations the row does not name ("and 9 more"). */
    val moreCount: Int get() = (count - newestNames.size).coerceAtLeast(0)

    /** Nothing is archived: the row shows its empty line and no count badge. */
    val isEmpty: Boolean get() = count <= 0

    companion object {
        /** Names the row spells out before "and N more". */
        const val NAMES_SHOWN = 3

        /**
         * How many of the newest archived threads are read while looking
         * for [NAMES_SHOWN] distinct names, so one sender with hundreds of
         * archived threads never makes the summary read the whole archive.
         */
        const val NAME_SCAN_LIMIT = 20

        /** The row with nothing archived. */
        val EMPTY = ArchivedRowSummary(count = 0, newestNames = emptyList())

        /**
         * The summary for [count] archived conversations whose newest ones
         * came from [senders] (newest first); [EMPTY] when nothing is
         * archived. Whether the row exists at all is the archiving switch's
         * call, not this one's.
         */
        fun from(
            count: Int,
            senders: List<String>,
            nameOf: (String) -> String,
        ): ArchivedRowSummary {
            if (count <= 0) return EMPTY
            val names = LinkedHashSet<String>()
            for (sender in senders.asSequence().take(NAME_SCAN_LIMIT)) {
                if (names.size == NAMES_SHOWN) break
                names += nameOf(sender)
            }
            return ArchivedRowSummary(count = count, newestNames = names.toList())
        }
    }
}

/**
 * The fold state of the inbox's Archived row. At rest the row is folded to
 * zero height between the pill row and the first conversation; a finger
 * pull at the very top unfolds it in step with the finger, and a release
 * past [thresholdPx] leaves it OPEN until the row is scrolled out of view.
 * A release short of the threshold folds it again.
 *
 * Only [open] survives a configuration change or a trip into a
 * conversation: a half-finished pull is never restored.
 */
@Stable
class ArchivedRevealState(
    initiallyOpen: Boolean = false,
) {
    /** Finger travel that commits the reveal (about 72 dp, set from the density). */
    var thresholdPx by mutableFloatStateOf(1f)

    /** Finger travel of the pull in progress; 0 when no pull is running. */
    var pullPx by mutableFloatStateOf(0f)
        private set

    /** True once a pull was released past the threshold, until the row folds again. */
    var open by mutableStateOf(initiallyOpen)
        private set

    /** True while a finger pull is driving the row. */
    var dragging by mutableStateOf(false)
        private set

    /** The pull has passed the threshold: releasing now keeps the row open. */
    val armed: Boolean get() = dragging && pullPx >= thresholdPx

    /** How far the row is unfolded, 0 (folded) to 1 (full height). */
    val targetFraction: Float
        get() = if (open) 1f else (pullPx / thresholdPx).coerceIn(0f, 1f)

    /**
     * Adds a downward finger delta to the pull. Returns true exactly when
     * this delta carried the pull across the threshold (one haptic tick per
     * crossing, never one per frame).
     */
    fun pull(delta: Float): Boolean {
        if (delta <= 0f || open) return false
        val wasArmed = armed
        dragging = true
        pullPx += delta
        return !wasArmed && armed
    }

    /**
     * Takes an upward finger delta (negative) back out of the pull. Returns
     * the part consumed - never more than the pull holds, so the rest
     * scrolls the list as usual. A pull taken all the way back ends: the
     * same finger moving down again later, with the list no longer at its
     * top, must scroll the list rather than resume a pull.
     */
    fun unpull(delta: Float): Float {
        if (delta >= 0f || pullPx <= 0f) return 0f
        val taken = maxOf(delta, -pullPx)
        pullPx += taken
        if (pullPx <= 0f) cancelPull()
        return taken
    }

    /**
     * The finger lifted. Past the threshold the row stays open; short of
     * it the row springs back. Returns true when this release opened it.
     */
    fun release(): Boolean {
        val opened = armed
        if (opened) open = true
        dragging = false
        pullPx = 0f
        return opened
    }

    /** Folds the row back to zero height (scrolled out of view, archive emptied, gesture off). */
    fun fold() {
        open = false
        dragging = false
        pullPx = 0f
    }

    /** Abandons a pull in progress without changing [open]. */
    fun cancelPull() {
        dragging = false
        pullPx = 0f
    }

    /**
     * True when the OPEN row has been scrolled out of view UPWARDS and must
     * fold: the list's first visible item comes after the row's index. A row
     * that sits below the viewport (banners filling a short window) has not
     * been scrolled away - it is still to come.
     */
    fun isScrolledAway(
        firstVisibleIndex: Int,
        rowIndex: Int,
    ): Boolean = open && firstVisibleIndex > rowIndex

    /** Opens the row without a pull (the title's "Show archived" action). */
    fun reveal() {
        cancelPull()
        open = true
    }

    companion object {
        /** The pull that commits the reveal. */
        val THRESHOLD = 72.dp

        val Saver: Saver<ArchivedRevealState, Boolean> =
            Saver(save = { it.open }, restore = { ArchivedRevealState(initiallyOpen = it) })
    }
}

/** Pure rules for whether, and when, the pull may happen. */
object ArchivedRevealGesture {
    /**
     * Whether the pull exists at all: only with a row to reveal (archiving
     * on, whether or not anything is archived yet), never in selection mode
     * (like the swipes), and never while assistive navigation shows the
     * row permanently.
     */
    fun allowed(
        rowExists: Boolean,
        selectionActive: Boolean,
        assistiveNavigation: Boolean,
    ): Boolean = rowExists && !selectionActive && !assistiveNavigation

    /**
     * Decided once, when the finger goes down: the gesture may become a
     * pull only if, at that moment, the gesture is allowed, the list is at
     * its very top, the app bar is fully open and the row is not already
     * open. A drag that starts mid-list or under a collapsed bar scrolls
     * the list and opens the bar exactly as before, however far it goes.
     */
    fun eligibleAtDown(
        gestureAllowed: Boolean,
        listAtTop: Boolean,
        barFullyOpen: Boolean,
        rowOpen: Boolean,
    ): Boolean = gestureAllowed && listAtTop && barFullyOpen && !rowOpen
}

/**
 * Drives [state] from the inbox's nested scroll, for FINGER (or stylus)
 * drags only: the screen reports finger down and up through [onFingerDown]
 * and [onFingersUp] from a pointer observer, so a fling's momentum (it
 * arrives after the lift), a mouse wheel or a trackpad never pulls.
 *
 * Installed OUTSIDE the app bar's own connection, so it sees every
 * pre-scroll before the bar does (an upward drag folds a pulled row before
 * it collapses the bar) and every post-scroll after the bar (a downward
 * drag first opens a collapsed bar; only what the bar and the list leave
 * over can become a pull).
 */
class ArchivedRevealConnection(
    private val state: ArchivedRevealState,
    private val gestureAllowed: () -> Boolean,
    private val listAtTop: () -> Boolean,
    private val barFullyOpen: () -> Boolean,
    private val onThresholdCrossed: () -> Unit,
) : NestedScrollConnection {
    private var fingerDown = false

    /** This finger gesture may become a pull (see [ArchivedRevealGesture.eligibleAtDown]). */
    private var eligible = false

    /** The lift just ended a pull: the fling that follows belongs to it, not to the list. */
    private var swallowFling = false

    /** Upward travel left over at the end of the list while the row is open. */
    private var foldTravel = 0f

    fun onFingerDown() {
        fingerDown = true
        swallowFling = false
        foldTravel = 0f
        eligible =
            ArchivedRevealGesture.eligibleAtDown(
                gestureAllowed = gestureAllowed(),
                listAtTop = listAtTop(),
                barFullyOpen = barFullyOpen(),
                rowOpen = state.open,
            )
    }

    fun onFingersUp() {
        fingerDown = false
        eligible = false
        if (state.dragging) {
            swallowFling = state.pullPx > 0f
            state.release()
        }
    }

    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (!fingerDown || !state.dragging || source != NestedScrollSource.UserInput) return Offset.Zero
        return when {
            // Finger moving back up: fold the pulled row first.
            available.y < 0f -> {
                Offset(0f, state.unpull(available.y))
            }

            // Still pulling down: the pull owns the delta, nothing else moves.
            available.y > 0f -> {
                if (state.pull(available.y)) onThresholdCrossed()
                Offset(0f, available.y)
            }

            else -> {
                Offset.Zero
            }
        }
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (!fingerDown || source != NestedScrollSource.UserInput) return Offset.Zero
        if (state.open && available.y < 0f) {
            // An upward drag the list could not take: it is at its end, so
            // a short list can never scroll the open row out of view. Past
            // the threshold this drag folds the row instead.
            foldTravel -= available.y
            if (foldTravel >= state.thresholdPx) state.fold()
            return Offset.Zero
        }
        if (available.y <= 0f || !eligible || !gestureAllowed() || state.open || !listAtTop()) return Offset.Zero
        if (state.pull(available.y)) onThresholdCrossed()
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (swallowFling) {
            swallowFling = false
            return available
        }
        return Velocity.Zero
    }
}

/**
 * Pure rule for "a screen reader, Switch Access or a keyboard is in use":
 * then the Archived row is always shown as an ordinary focusable item,
 * since none of them can perform the pull.
 */
object AssistiveNavigation {
    fun isActive(
        touchExploration: Boolean,
        enabledServiceIds: Collection<String>,
        spokenOrBrailleService: Boolean,
        hardKeyboardAttached: Boolean,
        keyboardInputMode: Boolean,
        keyFilteringService: Boolean = false,
    ): Boolean =
        touchExploration ||
            spokenOrBrailleService ||
            // Switch and scanning services drive the phone from key events,
            // so they ask to filter them - whoever makes them (the name
            // match below only catches Google's own builds).
            keyFilteringService ||
            enabledServiceIds.any(::isSwitchOrVoiceControl) ||
            hardKeyboardAttached ||
            keyboardInputMode

    /** Switch Access and Voice Access, in their standalone and Accessibility Suite builds. */
    fun isSwitchOrVoiceControl(serviceId: String): Boolean =
        serviceId.contains("switchaccess", ignoreCase = true) ||
            serviceId.contains("voiceaccess", ignoreCase = true)

    fun hardKeyboardAttached(configuration: Configuration): Boolean =
        configuration.keyboard != Configuration.KEYBOARD_NOKEYS &&
            configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
}

/**
 * Whether [AssistiveNavigation] applies right now. Re-read whenever
 * accessibility or touch exploration toggles, on every resume (the
 * enabled-services list has no listener before API 33), and on keyboard
 * configuration or input-mode changes.
 */
@Composable
fun rememberAssistiveNavigationActive(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var services by remember { mutableStateOf(readAssistiveServices(manager)) }
    DisposableEffect(manager) {
        val stateListener = AccessibilityManager.AccessibilityStateChangeListener { services = readAssistiveServices(manager) }
        val touchListener = AccessibilityManager.TouchExplorationStateChangeListener { services = readAssistiveServices(manager) }
        manager?.addAccessibilityStateChangeListener(stateListener)
        manager?.addTouchExplorationStateChangeListener(touchListener)
        onDispose {
            manager?.removeAccessibilityStateChangeListener(stateListener)
            manager?.removeTouchExplorationStateChangeListener(touchListener)
        }
    }
    LifecycleResumeEffect(manager) {
        services = readAssistiveServices(manager)
        onPauseOrDispose { }
    }
    val keyboardMode = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    return AssistiveNavigation.isActive(
        touchExploration = services.touchExploration,
        enabledServiceIds = services.ids,
        spokenOrBrailleService = services.spokenOrBraille,
        hardKeyboardAttached = AssistiveNavigation.hardKeyboardAttached(LocalConfiguration.current),
        keyboardInputMode = keyboardMode,
        keyFilteringService = services.keyFiltering,
    )
}

internal data class AssistiveServices(
    val touchExploration: Boolean = false,
    val spokenOrBraille: Boolean = false,
    val ids: List<String> = emptyList(),
    val keyFiltering: Boolean = false,
)

/** What the accessibility manager reports right now; empty when accessibility is off. */
internal fun readAssistiveServices(manager: AccessibilityManager?): AssistiveServices {
    if (manager == null || !manager.isEnabled) return AssistiveServices()
    val enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).orEmpty()
    val spokenMask = AccessibilityServiceInfo.FEEDBACK_SPOKEN or AccessibilityServiceInfo.FEEDBACK_BRAILLE
    return AssistiveServices(
        touchExploration = manager.isTouchExplorationEnabled,
        spokenOrBraille = enabled.any { it.feedbackType and spokenMask != 0 },
        ids = enabled.mapNotNull { it.id },
        keyFiltering = enabled.any { it.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS != 0 },
    )
}

/**
 * Which top banners the inbox list shows, in the pinned order of
 * [InboxBannerSlot] - the single answer the list's items and the Archived
 * row's index are both built from, so the two cannot drift when a banner
 * slot is added.
 */
object InboxBanners {
    fun shown(
        otp: Boolean,
        defaultSms: Boolean,
        contactsPermission: Boolean,
        sorting: Boolean,
        appLockPaused: Boolean = false,
    ): List<InboxBannerSlot> =
        InboxBannerSlot.entries.filter { slot ->
            when (slot) {
                InboxBannerSlot.OTP -> otp
                InboxBannerSlot.DEFAULT_SMS -> defaultSms
                InboxBannerSlot.APP_LOCK_PAUSED -> appLockPaused
                InboxBannerSlot.CONTACTS_PERMISSION -> contactsPermission
                InboxBannerSlot.SORTING -> sorting
            }
        }

    /** The Archived row comes right after the shown banners and the pill row. */
    fun archivedRowIndex(
        shownBanners: List<InboxBannerSlot>,
        pillRowShown: Boolean,
    ): Int = shownBanners.size + if (pillRowShown) 1 else 0
}

/** The LazyColumn key of the Archived row. */
const val ARCHIVED_ROW_KEY = "archived_row"

/**
 * The inbox's Archived row. Its height is [fraction] of its natural height,
 * read in the LAYOUT phase only, so a pull re-lays out this one row per
 * frame and recomposes nothing; the row hangs from its bottom edge while it unfolds,
 * as if it were being drawn out from under the pills. [tinted] marks it
 * revealed (past the threshold, or open). It has no swipe actions: it is not
 * a conversation.
 */
@Composable
fun ArchivedInboxRow(
    summary: ArchivedRowSummary,
    fraction: () -> Float,
    tinted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val names = summary.newestNames.joinToString(", ")
    val supporting =
        when {
            summary.isEmpty -> stringResource(R.string.archived_empty_title)
            summary.moreCount > 0 -> pluralStringResource(R.plurals.inbox_archived_row_more, summary.moreCount, names, summary.moreCount)
            else -> names
        }
    val description = archivedRowDescription(summary)
    val locale = rememberDisplayLocale()
    val countFormat = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val surface = MaterialTheme.colorScheme.surface
    val container = if (tinted) lerp(surface, MaterialTheme.colorScheme.primaryContainer, TINT_FRACTION) else surface
    Column(
        modifier =
            modifier
                .clipToBounds()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                    val height = (placeable.height * fraction().coerceIn(0f, 1f)).roundToInt()
                    layout(placeable.width, height) { placeable.place(0, height - placeable.height) }
                },
    ) {
        ListItem(
            modifier =
                Modifier
                    .focusRequester(focusRequester)
                    // The click's own focus target, made focusable in touch
                    // mode too (a clickable is not, by default), so "Show
                    // archived" can move focus here whatever the input.
                    .focusProperties { canFocus = enabled }
                    .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                    // One node, read as "Archived, 12 conversations, button".
                    .clearAndSetSemantics { contentDescription = description },
            colors = ListItemDefaults.colors(containerColor = container),
            leadingContent = {
                Surface(
                    modifier = Modifier.size(AvatarDefaults.size),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(Icons.Outlined.Archive, contentDescription = null)
                    }
                }
            },
            headlineContent = {
                Text(
                    text = stringResource(R.string.archived_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            // No badge when nothing is archived: "Nothing archived" says it,
            // and a 0 pill would read as an unread count.
            trailingContent =
                if (summary.isEmpty) {
                    null
                } else {
                    {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                text = countFormat.format(summary.count),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.defaultMinSize(minWidth = 22.dp).padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    }
}

/**
 * The row's one spoken name: "Archived, 12 conversations", or, with nothing
 * archived, the two lines it shows ("Archived, Nothing archived").
 */
@Composable
fun archivedRowDescription(summary: ArchivedRowSummary): String =
    if (summary.isEmpty) {
        stringResource(R.string.archived_title) + ", " + stringResource(R.string.archived_empty_title)
    } else {
        pluralStringResource(R.plurals.inbox_archived_row_description, summary.count, summary.count)
    }

/** The pull's hint: "Keep pulling" until the threshold, "Release" after it. */
@Composable
fun ArchivedPullHint(
    armed: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Text(
            text = stringResource(if (armed) R.string.inbox_archived_release_hint else R.string.inbox_archived_pull_hint),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/** How much of the primary container colours the revealed row over the surface. */
private const val TINT_FRACTION = 0.45f
