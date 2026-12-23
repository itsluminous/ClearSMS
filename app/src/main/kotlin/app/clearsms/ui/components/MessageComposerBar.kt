package app.clearsms.ui.components

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloseFullscreen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clearsms.R
import app.clearsms.mms.StagedAttachment
import app.clearsms.sms.SenderRepliability.Repliability
import app.clearsms.sms.SimLabel
import app.clearsms.ui.common.AttachmentError
import app.clearsms.ui.common.RepliabilityText
import kotlinx.coroutines.flow.drop

/**
 * The compose-bar SIM indicator. [visible] only on devices with 2+ active
 * subscriptions - single-SIM devices keep the pre-feature compose bar.
 */
data class SimUiState(
    val visible: Boolean = false,
    /** 1-based slot of the SIM the next send uses, drawn inside the icon; 0 = unknown. */
    val slot: Int = 0,
    /** Count of active SIMs, for the accessibility description. */
    val simCount: Int = 0,
    /** Operator / user-given subscription name, surfaced as a toast on tap. */
    val operatorName: String = "",
    /** System SIM colour (ARGB) for the chosen subscription; null = none. */
    val iconTint: Int? = null,
) {
    /**
     * Accessibility description of the icon indicator ("SIM 1 of 2 -
     * Airtel"). Built here, not as a resource, so the mapping stays
     * unit-testable and consistent with the tap toast.
     */
    val contentDescription: String get() = "SIM $slot of $simCount${SimLabel.nameSuffix(operatorName)}"

    /**
     * Tap-toast label, slot FIRST ("SIM 1 - Airtel"): with the same carrier
     * on both SIMs the operator name alone is ambiguous, the slot never is.
     * The name (the platform's SubscriptionInfo display name, which is the
     * user's nickname when one is set) stays for users who rely on it.
     * Formatted by the shared [SimLabel], the same formatter the "More
     * details" dialog's SIM row uses, so the two can never drift.
     */
    val tapLabel: String get() = SimLabel.slotFirst(slot, operatorName)

    /**
     * Long-press identity hint, "Sends with SIM 1 - Airtel" (GitHub #7,
     * round 2): tap already CYCLES and announces the new choice, so
     * long-press is the non-mutating "tell me what this is" - it names the
     * SIM the next send will use without changing anything. Slot first for
     * the same reason as [tapLabel]: with the same carrier on both SIMs the
     * name alone is ambiguous, the slot never is.
     */
    val hintLabel: String get() = "Sends with ${SimLabel.slotFirst(slot, operatorName)}"
}

/**
 * The one compose bar: an add affordance (a "+" opening the sheet of
 * attachments and the insert-as-text Contact row), removable attachment chips with a running size indicator, text
 * field, dual-SIM indicator (tap cycles SIMs and toasts the operator name)
 * and a Send button whose long-press opens the schedule picker (text-only
 * messages; with attachments staged, scheduling is SMS-only and the
 * long-press explains that instead). A small toggle at the box's top right
 * - shown once the draft spans more than one laid-out line, and always
 * while expanded - expands the field to fill all space above the keyboard
 * for long messages ([ComposerExpansion] holds the pure state logic);
 * expanded, attach/SIM/Send hide and [recipientLabel] keeps the recipient
 * visible.
 * Shared by the conversation screen and the new-conversation screen so
 * send affordances - and the expansion behaviour - never diverge.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MessageComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    sim: SimUiState,
    onCycleSim: () -> SimUiState?,
    onScheduleSend: () -> Unit,
    recipientLabel: String,
    modifier: Modifier = Modifier,
    attachments: List<StagedAttachment> = emptyList(),
    onAttachClick: (() -> Unit)? = null,
    onRemoveAttachment: (StagedAttachment) -> Unit = {},
    attachmentError: AttachmentError? = null,
    attachmentBudgetBytes: Long = 0L,
    insertions: ComposerInsertions? = null,
) {
    val context = LocalContext.current
    // Expand-to-full-screen: state lives HERE, in the one shared bar, so
    // both compose entry points get identical behaviour for free.
    // rememberSaveable keeps the choice across rotation.
    var expanded by rememberSaveable { mutableStateOf(false) }
    val barState = ComposerExpansion.affordances(expanded)
    // Back collapses first; collapsed, the handler is disabled so back is
    // never swallowed and leaves the screen as always.
    BackHandler(enabled = ComposerExpansion.backCollapsesFirst(expanded)) { expanded = false }

    // The field's text + cursor/selection live in a TextFieldState (the
    // state-based BasicTextField), saved across config changes by
    // rememberTextFieldState's TextFieldState.Saver, so a long message never
    // loses the caret. State-based on purpose - see the field below: the
    // TextFieldValue field's cursor-handle drag is clamped to the visible
    // window, so a held cursor could never scroll (issue #30), and it exposes
    // no text-layout callback for the line count the toggle needs.
    // The String draft stays the source of truth in the ViewModel; external
    // changes (send-consume, failure-restore, persisted-draft load) are
    // adopted only across an empty boundary - see shouldAdoptExternalDraft.
    val textState = rememberTextFieldState(initialText = draft, initialSelection = TextRange(draft.length))
    val currentOnDraftChange by rememberUpdatedState(onDraftChange)
    LaunchedEffect(textState) {
        // Field -> ViewModel. drop(1): the first value is the text the field
        // STARTED with (the draft itself, or the restored text), not an
        // edit - echoing it would write "" over a persisted draft that
        // happened to load between composition and this collection.
        snapshotFlow { textState.text.toString() }
            .drop(1)
            .collect { currentOnDraftChange(it) }
    }
    LaunchedEffect(draft) {
        // ViewModel -> field, across the empty boundary only.
        if (ComposerExpansion.shouldAdoptExternalDraft(external = draft, field = textState.text.toString())) {
            textState.setTextAndPlaceCursorAtEnd(draft)
        }
    }
    LaunchedEffect(insertions, textState) {
        // Picked text (a contact's name and number, GitHub #150) -> field,
        // AT THE CURSOR. It must land on the TextFieldState itself: the
        // ViewModel->field path above adopts only across an empty boundary,
        // so a ViewModel-side append would be dropped while the field holds
        // text. The field->ViewModel flow above then persists it as typed.
        insertions?.requestFlow?.collect { text -> ContactInsert.insertAtCursor(textState, text) }
    }
    // The REAL laid-out line count, straight from the field's text layout
    // (see onTextLayout below); drives the expand toggle's visibility.
    var laidOutLines by remember { mutableIntStateOf(1) }
    // derivedStateOf: the toggle recomposes only when the visibility
    // decision FLIPS, not on every 2->3->4 line change - and never when a
    // layout pass reports no result (nextLaidOutLineCount holds the count).
    val toggleVisible by remember {
        derivedStateOf { ComposerExpansion.toggleVisible(laidOutLineCount = laidOutLines, expanded = expanded) }
    }

    // Expanded, the box pads by the LIVE insets - max(IME, nav bar), pure
    // and unit-tested - rather than any assumed keyboard height; the
    // status-bar inset keeps the recipient header out from under the clock.
    val density = LocalDensity.current
    val expandedBottomPad =
        with(density) {
            ComposerExpansion
                .expandedBottomInsetPx(
                    imeBottomPx = WindowInsets.ime.getBottom(this),
                    navigationBarsBottomPx = WindowInsets.navigationBars.getBottom(this),
                ).toDp()
        }
    Column(
        modifier =
            if (expanded) {
                modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
                    .padding(bottom = expandedBottomPad)
            } else {
                // union (not chained padding) = max(ime, navigation bar):
                // keyboard open, the IME inset governs; closed, the bar must
                // still clear the system navigation bar (3-button mode drew
                // the field's bottom underneath it).
                modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            },
    ) {
        if (barState.recipientHeaderVisible) {
            // Expanded, the field covers the top app bar, so the recipient
            // identity (contact name or number / the conversation's sender)
            // moves into this header - the user always sees who they are
            // writing to. The shrink toggle does NOT live up here: this row
            // sits in the top screen band right under the status bar, where
            // system chrome (the notification-shade pull-down slop, OEM
            // top-edge gesture regions) competes for touches - issue #30's
            // device swallowed every tap on a control in this band while the
            // identical control on the field's corner worked. The toggle
            // stays on the compose box itself, below this header.
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = recipientLabel,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (barState.attachmentsRowVisible) {
            if (attachments.isNotEmpty()) {
                AttachmentChipsRow(
                    attachments = attachments,
                    onRemove = onRemoveAttachment,
                    error = attachmentError,
                    budgetBytes = attachmentBudgetBytes,
                )
            } else {
                // An error can outlive its refused attachment (nothing staged).
                AttachmentErrorText(attachmentError)
            }
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (barState.fieldFillsHeight) Modifier.weight(1f) else Modifier)
                    .padding(
                        horizontal =
                            if (barState.fieldFillsHeight) {
                                ComposerBarSpacing.ExpandedRowEdgePadding
                            } else {
                                ComposerBarSpacing.RowEdgePadding
                            },
                        vertical = ComposerBarSpacing.RowVerticalPadding,
                    ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ComposerBarSpacing.InterElementSpacing),
        ) {
            if (barState.attachVisible && onAttachClick != null) {
                TooltipIconButton(
                    label = stringResource(R.string.compose_attach),
                    onClick = onAttachClick,
                    icon = Icons.Outlined.Add,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // ONE BasicTextField call for both states (only modifiers and the
            // line limit change), so the field node - and with it the in-flight
            // selection and internal scroll - survives every expand/collapse.
            // The STATE-based BasicTextField (TextFieldState), dressed as an
            // OutlinedTextField via its DecorationBox, rather than the
            // TextFieldValue OutlinedTextField, for issue #30's held-cursor
            // scroll: the value-based field's cursor-handle drag clamps the
            // pointer to the visible window (TextLayoutResultProxy coerces it
            // into the scroll viewport), so the cursor could never leave the
            // visible lines and the field never had an off-screen offset to
            // follow - the drag "would not scroll past the visible text". The
            // state-based field places the cursor from the un-clamped
            // text-layout position and its core node scrolls its ScrollState
            // (and bringIntoView) to follow the moved cursor, so holding the
            // cursor and dragging past the top or bottom edge scrolls the
            // field to the line under the finger. It also exposes the text
            // layout (onTextLayout), the expand toggle's line count.
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .then(if (barState.fieldFillsHeight) Modifier.fillMaxHeight() else Modifier),
            ) {
                val interactionSource = remember { MutableInteractionSource() }
                val focused by interactionSource.collectIsFocusedAsState()
                val colors = OutlinedTextFieldDefaults.colors()
                // The field's OWN vertical scroll: with the collapsed height
                // capped in lines (fieldMaxLines), text beyond the cap scrolls
                // here - no ancestor scroll, no clipping height modifier.
                val fieldScroll = rememberScrollState()
                CompositionLocalProvider(LocalTextSelectionColors provides colors.textSelectionColors) {
                    BasicTextField(
                        state = textState,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .then(if (barState.fieldFillsHeight) Modifier.fillMaxHeight() else Modifier)
                                // What OutlinedTextField applies around its own
                                // field: the same 56dp floor, so the bar's height
                                // and touch geometry are unchanged.
                                .defaultMinSize(
                                    minWidth = OutlinedTextFieldDefaults.MinWidth,
                                    minHeight = OutlinedTextFieldDefaults.MinHeight,
                                ),
                        // Direction follows what is being TYPED (GitHub
                        // #139): the field re-lays its text out on every
                        // edit, so the paragraph - with caret, alignment and
                        // selection handles - flips to RTL on the first
                        // Persian letter and back when the text is cleared,
                        // whatever language the UI is in. Same mechanism as
                        // the bubbles (MessageTextDirection), so a message
                        // reads in the field as it will in the thread.
                        textStyle =
                            LocalTextStyle.current
                                .merge(
                                    TextStyle(color = if (focused) colors.focusedTextColor else colors.unfocusedTextColor),
                                ).merge(MessageTextDirection.style),
                        // Height-in-lines cap, NOT a layout line cap: the text
                        // lays out in full (so lineCount is the real count) and
                        // scrolls within the capped window.
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = barState.fieldMaxLines),
                        // Ask for sentence capitalisation so the keyboard's own
                        // auto-capitalisation setting applies (GitHub #171).
                        keyboardOptions = MessageTextKeyboardOptions,
                        onTextLayout = { getResult ->
                            // The actual laid-out line count of the text as
                            // rendered - font scale, emoji, CJK, soft wraps
                            // included. A null result keeps the last count
                            // (nextLaidOutLineCount) so the icon cannot blink.
                            laidOutLines =
                                ComposerExpansion.nextLaidOutLineCount(
                                    current = laidOutLines,
                                    reported = getResult()?.lineCount,
                                )
                        },
                        interactionSource = interactionSource,
                        cursorBrush = SolidColor(colors.cursorColor),
                        scrollState = fieldScroll,
                        decorator =
                            TextFieldDecorator { innerTextField ->
                                OutlinedTextFieldDefaults.DecorationBox(
                                    value = textState.text.toString(),
                                    innerTextField = innerTextField,
                                    enabled = true,
                                    singleLine = false,
                                    visualTransformation = VisualTransformation.None,
                                    interactionSource = interactionSource,
                                    placeholder = { Text(stringResource(R.string.conversation_reply_hint)) },
                                    colors = colors,
                                    container = {
                                        OutlinedTextFieldDefaults.Container(
                                            enabled = true,
                                            isError = false,
                                            interactionSource = interactionSource,
                                            colors = colors,
                                            shape = RoundedCornerShape(28.dp),
                                        )
                                    },
                                )
                            },
                    )
                }
                // The operator's "one small icon on top right": it rides the
                // compose box's own top-right corner - in BOTH states. The
                // shrink toggle used to sit in the recipient header at the
                // very top of the screen, where issue #30's device delivered
                // no taps to it (system chrome contests that band; see the
                // header comment above); on the field's corner - the exact
                // spot the working expand icon occupies - the finger that
                // just expanded finds the shrink control in the same place.
                // Shown only when useful (toggleVisible, pure): hidden for an
                // empty or single-line draft, from the second laid-out line
                // on, and always while expanded. It is an OVERLAY on the
                // field's Box, never a trailing slot: it takes part in no
                // measurement, so appearing/disappearing cannot re-wrap the
                // text (no 1->2->1 feedback loop at the boundary) and the row
                // does not jolt. A fade, not a pop, at the boundary.
                ExpandToggle(
                    visible = toggleVisible,
                    expanded = expanded,
                    onToggle = { expanded = ComposerExpansion.toggled(expanded) },
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }
            // Compact SIM indicator, dual-SIM devices only: a plain SIM-card
            // outline whose ONLY content is the slot number - the stock icon's
            // contact dots made the digit illegible (GitHub #7). Tapping
            // cycles SIMs and toasts the slot-first label; long-press is the
            // non-mutating identity hint ("Sends with SIM 1 - Airtel").
            // Outline and digit take the system's SIM colour when it is
            // legible on this theme's surface (see simIndicatorTint).
            if (barState.simIndicatorVisible) {
                if (sim.visible) {
                    val simIdentity = stringResource(R.string.conversation_sim_identity)
                    val simTint =
                        simIndicatorTint(
                            systemTint = sim.iconTint?.let { Color(it) },
                            surface = MaterialTheme.colorScheme.surface,
                            fallback = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .combinedClickable(
                                    onClick = {
                                        // Toast the POST-switch state the cycle returns - never
                                        // the `sim` parameter: that is the state captured when
                                        // this composition was built, so inside the click lambda
                                        // it is one step BEHIND the switch it just made
                                        // (switching to SIM 2 used to toast "SIM 1"). No switch
                                        // (no active SIMs) means no toast.
                                        onCycleSim()?.let { switched ->
                                            Toast.makeText(context, switched.tapLabel, Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onClickLabel = stringResource(R.string.conversation_sim_switch),
                                    onLongClick = {
                                        Toast.makeText(context, sim.hintLabel, Toast.LENGTH_LONG).show()
                                    },
                                    onLongClickLabel = simIdentity,
                                ).padding(6.dp),
                    ) {
                        Icon(
                            SimOutlineGlyph,
                            contentDescription = sim.contentDescription,
                            tint = simTint,
                        )
                        // The digit IS the indicator: as large as the outline's
                        // interior (~11dp wide at the 24dp icon size) allows
                        // without clipping. Same tint as the outline, so the
                        // system colour (or the onSurfaceVariant fallback) reads
                        // as ONE mark that stays legible on the bar surface in
                        // both light and dark themes.
                        Text(
                            text = sim.slot.toString(),
                            fontSize = ComposeBarIndicatorMetrics.GlyphFontSize,
                            lineHeight = ComposeBarIndicatorMetrics.GlyphFontSize,
                            fontWeight = FontWeight.Bold,
                            color = simTint,
                        )
                    }
                }
            }
            // Send: tap sends now, long-press opens the schedule picker. A
            // custom surface because FilledIconButton exposes no long-press.
            // While there is a text-only message to send, a small clock rides
            // the button's top-start corner hinting that Send has a long-press
            // behind it; with attachments staged, scheduling is SMS-only and
            // the long-press says so instead. Hidden while EXPANDED (the
            // operator's ask): the full-screen box is for writing, and
            // send-with-schedule stays a collapsed-only affordance.
            if (barState.sendVisible) {
                val enabled = draft.isNotBlank() || attachments.isNotEmpty()
                val scheduleAvailable = scheduleHintVisible(draft, attachments.size)
                val scheduleSmsOnly = stringResource(R.string.compose_attachment_schedule_sms_only)
                Box {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color =
                            if (enabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            },
                        modifier =
                            Modifier.combinedClickable(
                                enabled = enabled,
                                onClick = onSend,
                                onClickLabel = stringResource(R.string.action_send),
                                onLongClick =
                                    if (scheduleAvailable) {
                                        onScheduleSend
                                    } else {
                                        { Toast.makeText(context, scheduleSmsOnly, Toast.LENGTH_SHORT).show() }
                                    },
                                onLongClickLabel = stringResource(R.string.conversation_schedule_send),
                            ),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Send,
                            contentDescription = stringResource(R.string.action_send),
                            tint =
                                if (enabled) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                    if (scheduleAvailable) {
                        Icon(
                            Icons.Outlined.Schedule,
                            contentDescription = stringResource(R.string.conversation_schedule_send),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier =
                                Modifier
                                    .align(Alignment.TopStart)
                                    .offset(x = (-4).dp, y = (-4).dp)
                                    .size(14.dp)
                                    .background(MaterialTheme.colorScheme.surface, CircleShape),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The expand/shrink toggle riding the compose box's top-right corner in both
 * states: a deliberately SMALL glyph ([ComposerToggleMetrics.GlyphSize])
 * whose clickable padding yields a REAL 48dp touch box
 * ([ComposerToggleMetrics.TouchTarget]). The box must be genuinely 48dp, not
 * framework-expanded to it: the toggle overlaps the text field, and
 * Compose's minimum-touch-target expansion ring LOSES hit-testing to the
 * field's direct hits - an expanded 40dp box guaranteed only 40dp here. A
 * custom affordance rather than [TooltipIconButton] because the wrapper's
 * opaque IconButton corner would swallow taps meant to place the cursor at
 * the end of the text; this box keeps the glyph small so the overlap stays
 * visually honest. Distinct content descriptions and click labels per
 * state, so TalkBack announces "Expand compose box" vs "Shrink compose box".
 */
@Composable
private fun ExpandToggle(
    visible: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Fade, never a pop, and never a layout change: [visible] flips at the
    // one-line/two-line boundary while the user types, and the wrapper takes
    // part in no measurement of the row (it overlays the field's corner).
    // Hidden, nothing is composed - the field's corner is fully tappable.
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        val label = stringResource(if (expanded) R.string.compose_collapse else R.string.compose_expand)
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onToggle, onClickLabel = label)
                    .padding(ComposerToggleMetrics.GlyphPadding),
        ) {
            Icon(
                if (expanded) Icons.Outlined.CloseFullscreen else Icons.Outlined.OpenInFull,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(ComposerToggleMetrics.GlyphSize),
            )
        }
    }
}

/**
 * The ONE source of the expand/shrink toggle's sizes, so the 48dp
 * accessibility minimum cannot silently erode (ComposerBarContractTest pins
 * these). [GlyphPadding] is derived, never hand-tuned: glyph + 2x padding
 * IS the touch target.
 */
internal object ComposerToggleMetrics {
    /** The visible expand/shrink glyph - small on purpose (see ExpandToggle). */
    val GlyphSize = 20.dp

    /** The real clickable box - the 48dp minimum interactive size. */
    val TouchTarget = 48.dp

    /** Padding that makes the box: (48 - 20) / 2 = 14dp per side. */
    val GlyphPadding = (TouchTarget - GlyphSize) / 2
}

/**
 * Whether the schedule affordances (clock badge; reachable long-press) are
 * live: exactly when the compose field has something to send AND no
 * attachments are staged. Scheduling is SMS-only this wave: a scheduled
 * row persists only text, and building staged-part persistence plus an
 * alarm-path MMS dispatch would double the send surface for a niche
 * combination - the compose bar says so honestly instead of guessing.
 */
internal fun scheduleHintVisible(
    draft: String,
    attachmentCount: Int = 0,
): Boolean = draft.isNotBlank() && attachmentCount == 0

/**
 * The ONE source of the compose bar row's spacing values, so the text field's
 * reclaimed width cannot silently erode (ComposerBarContractTest pins these).
 *
 * Why so tight: the attach button is a stock 48dp-minimum [TooltipIconButton]
 * whose 24dp glyph already carries 12dp of built-in visual slack per side,
 * and the SIM indicator's ripple box carries 6dp - so the row needs almost
 * no OWN padding for the controls to read as comfortably spaced. Every dp
 * shaved here goes straight to the text field. Touch targets are untouched:
 * nothing here shrinks an interactive size, only the row's chrome.
 */
internal object ComposerBarSpacing {
    /**
     * Horizontal inset of the collapsed compose row. 4dp, not 16dp: the
     * edge-most controls' touch boxes may hug the screen edge (easier to
     * hit one-handed), while their glyphs stay ~16dp in via the built-in
     * slack described above.
     */
    val RowEdgePadding = 4.dp

    /** Vertical inset of the compose row (unchanged by the width reclaim). */
    val RowVerticalPadding = 8.dp

    /** Gap between attach / field / SIM / Send elements. */
    val InterElementSpacing = 4.dp

    /**
     * The EXPANDED full-screen editor keeps the roomier classic margin -
     * a full-screen text page wants breathing room, and the reclaim brief
     * explicitly leaves the expanded composer undisturbed.
     */
    val ExpandedRowEdgePadding = 16.dp
}

/**
 * The ONE set of size constants for the compose bar's small indicator
 * glyphs. The SIM slot indicator draws from here so the outline and the
 * slot digit stay sized together.
 */
internal object ComposeBarIndicatorMetrics {
    /** Icon footprint - the SIM outline's intrinsic size. */
    val IconSize = 24.dp

    /** Glyph drawn inside the footprint (the SIM slot digit). */
    val GlyphFontSize = 12.sp
}

/**
 * The colour the SIM indicator (outline + digit) is drawn in, pure so the
 * decision is unit-testable without a Compose harness. The system's SIM
 * colour ([android.telephony.SubscriptionInfo.getIconTint]) wins when
 * present AND legible - it is the colour the user already sees for this SIM
 * in system settings (GitHub #7). Legible means the WCAG 1.4.11 non-text
 * contrast minimum, 3:1 against the surface the bar sits on (the same
 * contrast-ratio arithmetic the brand tiles use, [contrastRatio], not a new
 * invention) - so a dark system tint on a dark theme, or a pale one on
 * light, falls back to [fallback] (onSurfaceVariant, the pre-tint colour)
 * instead of vanishing. Absent tint falls back the same way; duplicate
 * tints across SIMs are fine - the slot digit disambiguates, per round 1.
 */
internal fun simIndicatorTint(
    systemTint: Color?,
    surface: Color,
    fallback: Color,
): Color =
    if (systemTint != null && contrastRatio(systemTint.copy(alpha = 1f), surface) >= 3.0) {
        systemTint.copy(alpha = 1f)
    } else {
        fallback
    }

/**
 * A plain SIM-card outline - the familiar clipped-corner card shape and
 * nothing inside it. Replaces the stock Material outlined `SimCard` icon,
 * whose chip-contact dots competed with the slot digit and made it
 * unreadable (GitHub #7). Stroke-only, so [Icon]'s tint colors just the
 * outline and the digit sits directly on the bar surface. No dots, no chip
 * contacts - the overlaid slot digit is the glyph's only content. Internal
 * so the bubble's SIM mark (GitHub #109) draws the SAME outline - one SIM
 * glyph across the app, never two.
 */
internal val SimOutlineGlyph: ImageVector by lazy {
    ImageVector
        .Builder(
            name = "SimOutlineGlyph",
            defaultWidth = ComposeBarIndicatorMetrics.IconSize,
            defaultHeight = ComposeBarIndicatorMetrics.IconSize,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                // Any opaque color works: Icon recolors the whole vector via tint.
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 8.5f)
                // The clipped corner that reads as "SIM card".
                lineTo(11.5f, 3.5f)
                lineTo(16f, 3.5f)
                quadTo(17.5f, 3.5f, 17.5f, 5f)
                lineTo(17.5f, 19f)
                quadTo(17.5f, 20.5f, 16f, 20.5f)
                lineTo(8f, 20.5f)
                quadTo(6.5f, 20.5f, 6.5f, 19f)
                close()
            }
        }.build()
}

/**
 * Replaces [MessageComposerBar] when the sender does not get the composer
 * outright (GitHub #75). The text comes from [RepliabilityText] - one line
 * per [Repliability] verdict, each saying only what the app can know - and
 * a short code adds a "Reply anyway" action, because sending to a short code
 * is technically possible and whether it answers is the service's business,
 * not this app's guess. Lives here because it is a bottom bar: like the
 * composer it must pad for the system navigation bar itself (the Scaffold
 * bottomBar slot adds no inset), and this file is the single sanctioned
 * home for inset reads (see SystemBarInsetOwnershipConventionTest).
 */
@Composable
fun ReplyNoticeBar(
    repliability: Repliability,
    onReplyAnyway: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(RepliabilityText.messageRes(repliability)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (RepliabilityText.offersReplyAnyway(repliability)) {
                TextButton(onClick = onReplyAnyway) {
                    Text(stringResource(RepliabilityText.replyAnywayRes()))
                }
            }
        }
    }
}
