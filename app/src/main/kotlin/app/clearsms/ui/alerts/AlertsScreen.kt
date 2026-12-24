package app.clearsms.ui.alerts

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clearsms.R
import app.clearsms.data.db.ReminderEntity
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.MoneyFormat
import app.clearsms.domain.model.ReminderType
import app.clearsms.ui.common.CrossScreenUndoEffect
import app.clearsms.ui.common.rememberDisplayLocale
import app.clearsms.ui.components.AvatarDefaults
import app.clearsms.ui.components.EmptyState
import app.clearsms.ui.components.SenderAvatar
import app.clearsms.ui.components.SwipeDismissSnackbarHost
import app.clearsms.ui.finance.reminderGlyph
import app.clearsms.ui.navigation.PillConfig
import app.clearsms.ui.navigation.ScrollToTopTitle
import app.clearsms.ui.navigation.SearchSettingsActions
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// Pattern only - a user-facing due date, rendered in the display locale per
// call (withLocale), so the month name follows the app language.
private val DUE_DATE_FORMAT = DateTimeFormatter.ofPattern("d MMM yyyy")

/** Alerts: upcoming bill/payment reminder cards plus a collapsible past section. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsScreen(
    onOpenMessage: (threadId: Long, messageId: Long) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    viewModel: AlertsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // Hoisted so the title's tap-to-top (ScrollToTopTitle) can drive the list.
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    // With the Inbox tab hidden this start tab is where a conversation
    // deleted from its own overflow menu returns, so it shows that Undo
    // (issue #184).
    CrossScreenUndoEffect(snackbarHostState)
    val scope = rememberCoroutineScope()
    val sourceDeletedMessage = stringResource(R.string.source_message_deleted)

    // How many Older cards are rendered; grows via the "Show more" button.
    var olderVisible by rememberSaveable { mutableIntStateOf(OlderPaging.PAGE_SIZE) }

    // Bulk clear-older confirmation dialog.
    var confirmClearOlder by rememberSaveable { mutableStateOf(false) }

    val openReminder: (ReminderEntity) -> Unit = { reminder ->
        scope.launch {
            val ref = viewModel.sourceMessageFor(reminder.rawSmsId)
            if (ref != null) {
                onOpenMessage(ref.threadId, ref.messageId)
            } else {
                snackbarHostState.showSnackbar(sourceDeletedMessage)
            }
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        topBar = {
            LargeTopAppBar(
                // Same "Clear SMS" title as the Inbox, tap-to-top included (see ScrollToTopTitle).
                title = { ScrollToTopTitle(scrollBehavior = scrollBehavior, listState = listState) },
                // Same search + settings pair as the Inbox (see SearchSettingsActions).
                actions = { SearchSettingsActions(onSearch = onSearch, onSettings = onSettings) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        // Issue #63: the state starts on AlertsUiState's defaults - the
        // built-in pill set and order - until the first settings + data
        // emission sets loaded. Those are not the user's values, so the body
        // stays blank (title bar only) until they are; same gate as the Inbox.
        if (!state.loaded) return@Scaffold
        if (state.upcoming.isEmpty() && state.past.isEmpty() && state.filter == AlertFilter.ALL) {
            EmptyState(
                icon = Icons.Outlined.NotificationsNone,
                title = stringResource(R.string.alerts_empty_title),
                subtitle = stringResource(R.string.alerts_empty_subtitle),
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            // Every pill hidden = no pill row at all (shared PillConfig rule).
            if (state.pills.showsRow) {
                item(key = "chips") {
                    AlertsPillRow(state = state, onSelect = viewModel::setFilter)
                }
            }
            items(state.upcoming, key = { "up_${it.id}" }) { reminder ->
                ReminderCard(
                    reminder = reminder,
                    richAvatars = state.showRichAvatars,
                    onOpen = { openReminder(reminder) },
                    onDismiss = { viewModel.dismiss(reminder.id) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            if (state.past.isNotEmpty()) {
                item(key = "past_header") {
                    PastRemindersHeader(
                        count = state.past.size,
                        expanded = state.pastExpanded,
                        onToggle = viewModel::togglePastExpanded,
                    )
                }
                if (state.pastExpanded) {
                    // Windowed composition: Older is a complete archive that
                    // can span years; render a page at a time and grow on
                    // demand (see OlderPaging).
                    val visible = OlderPaging.visibleCount(total = state.past.size, requested = olderVisible)
                    items(state.past.take(visible), key = { "past_${it.id}" }) { reminder ->
                        ReminderCard(
                            reminder = reminder,
                            richAvatars = state.showRichAvatars,
                            onOpen = { openReminder(reminder) },
                            onDismiss = { viewModel.dismiss(reminder.id) },
                            onRestore = { viewModel.restore(reminder.id) },
                            onDelete = { viewModel.deleteForever(reminder.id) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            past = true,
                        )
                    }
                    val remaining = OlderPaging.remaining(total = state.past.size, requested = olderVisible)
                    item(key = "past_footer") {
                        Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                            if (remaining > 0) {
                                TextButton(onClick = { olderVisible = OlderPaging.grow(olderVisible) }) {
                                    Text(stringResource(R.string.alerts_show_more_older, remaining))
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            // Older never auto-purges, so the only bulk way
                            // out of a years-long archive is explicit.
                            TextButton(onClick = { confirmClearOlder = true }) {
                                Text(stringResource(R.string.alerts_clear_older))
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirmClearOlder) {
        AlertDialog(
            onDismissRequest = { confirmClearOlder = false },
            title = { Text(stringResource(R.string.alerts_clear_older_title)) },
            text = { Text(stringResource(R.string.alerts_clear_older_message, state.past.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearOlder = false
                        viewModel.clearOlder()
                    },
                ) { Text(stringResource(R.string.ui_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearOlder = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/**
 * The Alerts filter chips: only the VISIBLE pills, in the user's order,
 * keyed and selected by identity (see [PillConfig]).
 */
@Composable
private fun AlertsPillRow(
    state: AlertsUiState,
    onSelect: (AlertFilter) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(state.pills.visible, key = { it.name }) { option ->
            val label = option.displayName()
            val count = state.counts[option] ?: 0
            val description =
                pluralStringResource(R.plurals.alerts_filter_pill_reminders, count, label, count)
            FilterChip(
                selected = state.filter == option,
                onClick = { onSelect(option) },
                label = { Text(label) },
                trailingIcon =
                    if (count > 0) {
                        { Badge { Text(count.toString()) } }
                    } else {
                        null
                    },
                modifier =
                    Modifier
                        // No explicit height: M3 chips are 32dp tall and already
                        // expand their touch target to the 48dp minimum, so forcing
                        // a taller height here made this row inconsistent with the
                        // Inbox and Finance chip rows.
                        .semantics { contentDescription = description },
            )
        }
    }
}

/** Collapsible section header: count in the title and a rotation-animated chevron. */
@Composable
private fun PastRemindersHeader(
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val rotation by animateFloatAsState(targetValue = if (expanded) 180f else 0f, label = "past_chevron")
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel =
                        if (expanded) {
                            stringResource(R.string.alerts_collapse_past)
                        } else {
                            stringResource(R.string.alerts_expand_past)
                        },
                    onClick = onToggle,
                ).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.alerts_past_reminders_count, count),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Outlined.ExpandMore,
            contentDescription =
                if (expanded) {
                    stringResource(R.string.alerts_collapse_past)
                } else {
                    stringResource(R.string.alerts_expand_past)
                },
            modifier = Modifier.rotate(rotation),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ReminderCard(
    reminder: ReminderEntity,
    richAvatars: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onRestore: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    past: Boolean = false,
) {
    ElevatedCard(
        modifier =
            modifier.fillMaxWidth().clickable(
                onClickLabel = stringResource(R.string.finance_open_source_sms),
                onClick = onOpen,
            ),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TypeBadge(type = reminder.type)
                Spacer(Modifier.weight(1f))
                reminder.bankName?.takeIf { it.isNotBlank() }?.let { bank ->
                    Text(
                        text = bank,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    // Same avatar chain as the inbox: bundled logo → brand
                    // tile → category glyph → letter, gated by the setting -
                    // at the compact diameter so the logo sits level with
                    // the card's label text instead of dominating the row.
                    SenderAvatar(
                        name = bank,
                        richAvatars = richAvatars,
                        isKnownSender = true,
                        glyph = reminderGlyph(reminder.type),
                        size = AvatarDefaults.compactSize,
                    )
                }
            }
            val delivery = reminder.type == ReminderType.DELIVERY
            // What the reminder is for: extracted description, or for
            // deliveries the tracking reference.
            val description =
                if (delivery) {
                    reminder.label?.let { stringResource(R.string.alerts_tracking_ref, it) }
                } else {
                    reminder.label
                }
            description?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!delivery) {
                reminder.accountLast4?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.finance_masked_account, it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Amount due: total prominent, minimum secondary when present.
                if (reminder.totalDue != null || reminder.minDue != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        // Bill figures come from the rupee-anchored reminder
                        // grammar ("Total due Rs ..."), so they render as rupees.
                        reminder.totalDue?.let {
                            Column {
                                Text(
                                    text = stringResource(R.string.alerts_total_due),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = MoneyFormat.format(it, CurrencyCatalog.INR_CODE),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        reminder.minDue?.let {
                            Column {
                                Text(
                                    text = stringResource(R.string.alerts_min_due),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = MoneyFormat.format(it, CurrencyCatalog.INR_CODE),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                    }
                }
            }
            reminder.dueDate?.let { dueMs ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text =
                        stringResource(
                            if (delivery) R.string.alerts_expected_on else R.string.alerts_due_on,
                            DUE_DATE_FORMAT
                                .withLocale(rememberDisplayLocale())
                                .format(Instant.ofEpochMilli(dueMs).atZone(ZoneId.systemDefault())),
                        ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (past) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
            if (past) {
                // Older section: a dismissed card can come back; either kind
                // can be deleted for good (the pre-Older dismiss semantics).
                Row {
                    if (reminder.dismissedAt != null && onRestore != null) {
                        TextButton(onClick = onRestore) {
                            Text(stringResource(R.string.alerts_restore))
                        }
                    }
                    if (onDelete != null) {
                        TextButton(onClick = onDelete) {
                            Text(stringResource(R.string.alerts_delete_forever))
                        }
                    }
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.alerts_dismiss))
                }
            }
        }
    }
}

@Composable
internal fun AlertFilter.displayName(): String =
    when (this) {
        AlertFilter.ALL -> stringResource(R.string.alerts_filter_all)
        AlertFilter.CREDIT_CARDS -> stringResource(R.string.alerts_filter_credit_cards)
        AlertFilter.EMI -> stringResource(R.string.alerts_filter_emi)
        AlertFilter.INSURANCE -> stringResource(R.string.alerts_filter_insurance)
        AlertFilter.BILL -> stringResource(R.string.alerts_filter_bill)
        AlertFilter.SUBSCRIPTION -> stringResource(R.string.alerts_filter_subscription)
        AlertFilter.DEPOSIT -> stringResource(R.string.alerts_filter_deposit)
        AlertFilter.DELIVERY -> stringResource(R.string.alerts_filter_delivery)
        AlertFilter.TRAVEL -> stringResource(R.string.alerts_filter_travel)
    }

@Composable
private fun TypeBadge(type: ReminderType) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text =
                when (type) {
                    ReminderType.CREDIT_CARD -> stringResource(R.string.alerts_type_credit_card)
                    ReminderType.EMI -> stringResource(R.string.alerts_type_emi)
                    ReminderType.DEPOSIT -> stringResource(R.string.alerts_type_deposit)
                    ReminderType.INSURANCE -> stringResource(R.string.alerts_type_insurance)
                    ReminderType.SUBSCRIPTION -> stringResource(R.string.alerts_type_subscription)
                    ReminderType.DELIVERY -> stringResource(R.string.alerts_type_delivery)
                    ReminderType.TRAVEL -> stringResource(R.string.alerts_type_travel)
                    ReminderType.OTHER -> stringResource(R.string.alerts_type_other)
                },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
