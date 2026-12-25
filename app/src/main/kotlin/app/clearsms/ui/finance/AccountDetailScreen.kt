package app.clearsms.ui.finance

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clearsms.R
import app.clearsms.data.db.TransactionEntity
import app.clearsms.domain.model.MoneyFormat
import app.clearsms.ui.common.RelativeTime
import app.clearsms.ui.common.rememberDisplayLocale
import app.clearsms.ui.common.rememberRelativeTimeStrings
import app.clearsms.ui.components.AmountText
import app.clearsms.ui.components.BrandGlyph
import app.clearsms.ui.components.EmptyState
import app.clearsms.ui.components.SenderAvatar
import app.clearsms.ui.components.SwipeDismissSnackbarHost
import app.clearsms.ui.theme.LocalSemanticAmountColors
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter

// Pattern only - a user-facing month header, rendered in the display locale
// per call (withLocale), so the month name follows the app language.
private val MONTH_HEADER = DateTimeFormatter.ofPattern("MMMM yyyy")

/** Account detail: chart, direction filter, monthly groups and expandable rows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountDetailScreen(
    onBack: () -> Unit,
    onOpenMessage: (threadId: Long, messageId: Long) -> Unit,
    viewModel: AccountDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var noteDialogFor by remember { mutableStateOf<TransactionEntity?>(null) }
    var groupDialogOpen by rememberSaveable { mutableStateOf(false) }
    // Single-expansion contract shared with the Finance tab's lists:
    // at most one row shows its inline details at a time.
    var expandedTxId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val sourceDeletedMessage = stringResource(R.string.source_message_deleted)

    val openTransaction: (TransactionEntity) -> Unit = { tx ->
        scope.launch {
            val ref = viewModel.sourceMessageFor(tx.rawSmsId)
            if (ref != null) {
                onOpenMessage(ref.threadId, ref.messageId)
            } else {
                snackbarHostState.showSnackbar(sourceDeletedMessage)
            }
        }
    }

    Scaffold(
        snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SenderAvatar(
                            name = state.bankName.ifBlank { stringResource(R.string.finance_unknown_bank) },
                            richAvatars = state.showRichAvatars,
                            isKnownSender = state.bankName.isNotBlank(),
                            glyph = BrandGlyph.BANK,
                        )
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Column {
                            Text(
                                text = state.bankName.ifBlank { stringResource(R.string.finance_unknown_bank) },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            maskedAccountLabel(state.accountNumber)?.let { label ->
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                // No per-screen reveal eye here: the transaction list (individual
                // amounts) is never masked, and the few gated figures follow the
                // app-wide reveal set on the Finance dashboard (shared session
                // state), so a toggle on this screen was redundant and confusing.
            )
        },
    ) { padding ->
        if (state.loaded && state.groups.isEmpty() && state.filter == TxFilter.ALL) {
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (!state.canGroup) {
                    AccountGroupUnavailable(Modifier.padding(16.dp))
                } else {
                    AccountGroupRow(
                        group = state.group,
                        nickname = state.nickname,
                        onClick = { groupDialogOpen = true },
                        modifier = Modifier.padding(16.dp),
                    )
                }
                EmptyState(
                    icon = Icons.AutoMirrored.Outlined.ReceiptLong,
                    title = stringResource(R.string.account_empty_title),
                    subtitle = stringResource(R.string.account_empty_subtitle),
                    modifier = Modifier.weight(1f),
                )
            }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding =
                androidx.compose.foundation.layout
                    .PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "group") {
                if (state.canGroup) {
                    AccountGroupRow(group = state.group, nickname = state.nickname, onClick = { groupDialogOpen = true })
                } else {
                    AccountGroupUnavailable()
                }
            }
            item(key = "chart") {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            text = stringResource(R.string.account_monthly_chart),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        MonthlyBarChart(data = state.chart)
                    }
                }
            }
            item(key = "filter") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    TxFilter.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = state.filter == option,
                            onClick = { viewModel.setFilter(option) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = TxFilter.entries.size),
                        ) {
                            Text(
                                text =
                                    when (option) {
                                        TxFilter.ALL -> stringResource(R.string.account_filter_all)
                                        TxFilter.DEBITED -> stringResource(R.string.account_filter_debited)
                                        TxFilter.CREDITED -> stringResource(R.string.account_filter_credited)
                                    },
                            )
                        }
                    }
                }
            }
            state.groups.forEach { group ->
                item(key = "month_${group.month}") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = MONTH_HEADER.withLocale(rememberDisplayLocale()).format(group.month.atDay(1)),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        val amountColors = LocalSemanticAmountColors.current
                        Text(
                            text = MoneyFormat.signed(group.credits, positive = true, currencyCode = group.currency),
                            style = MaterialTheme.typography.labelMedium,
                            color = amountColors.credit,
                        )
                        Text(
                            text = "  " + MoneyFormat.signed(group.debits, positive = false, currencyCode = group.currency),
                            style = MaterialTheme.typography.labelMedium,
                            color = amountColors.debit,
                        )
                    }
                    if (group.otherCurrencyCount > 0) {
                        Text(
                            text =
                                pluralStringResource(
                                    R.plurals.account_month_other_currency,
                                    group.otherCurrencyCount,
                                    group.otherCurrencyCount,
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(group.transactions, key = { "tx_${it.id}" }) { tx ->
                    TransactionRow(
                        tx = tx,
                        expanded = expandedTxId == tx.id,
                        onToggleExpanded = { expandedTxId = TransactionExpansion.toggle(expandedTxId, tx.id) },
                        loadSms = { viewModel.smsBodyFor(tx.rawSmsId) },
                        balanceGated = state.balanceGated,
                        balancesRevealed = state.balancesRevealed,
                        onAddNote = { noteDialogFor = tx },
                        onOpenMessage = { openTransaction(tx) },
                    )
                }
            }
            item(key = "tx_load_more") {
                LoadMoreRow(
                    hasMore = state.hasMoreTransactions,
                    loading = state.isLoadingMore,
                    onLoadMore = viewModel::loadMore,
                )
            }
        }
    }

    if (groupDialogOpen && state.loaded) {
        AccountGroupDialog(
            initialGroup = state.group,
            initialNickname = state.nickname,
            onDismiss = { groupDialogOpen = false },
            onSave = { group, nickname ->
                viewModel.saveGroup(group, nickname)
                groupDialogOpen = false
            },
        )
    }

    noteDialogFor?.let { tx ->
        AddNoteDialog(
            initial = tx.note.orEmpty(),
            onDismiss = { noteDialogFor = null },
            onConfirm = { note ->
                viewModel.addNote(tx.id, note)
                noteDialogFor = null
            },
        )
    }
}

@Composable
private fun TransactionRow(
    tx: TransactionEntity,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    loadSms: suspend () -> String?,
    balanceGated: Boolean,
    balancesRevealed: Boolean,
    onAddNote: () -> Unit,
    onOpenMessage: () -> Unit,
) {
    Card(
        modifier =
            Modifier.fillMaxWidth().clickable(
                onClickLabel =
                    if (expanded) {
                        stringResource(R.string.finance_collapse_section)
                    } else {
                        stringResource(R.string.finance_expand_section)
                    },
                onClick = onToggleExpanded,
            ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = tx.merchantName ?: tx.bankName.ifBlank { stringResource(R.string.finance_transaction) },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = RelativeTime.format(tx.timestamp, rememberRelativeTimeStrings()),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AmountText(amount = tx.amount, currency = tx.currency, type = tx.type)
            }
            tx.note?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                TransactionExpansionDetails(
                    tx = tx,
                    loadSms = loadSms,
                    balanceGated = balanceGated,
                    balancesRevealed = balancesRevealed,
                    onOpenMessage = onOpenMessage,
                    onAddNote = onAddNote,
                )
            }
        }
    }
}

@Composable
private fun AddNoteDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_add_note)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.account_note_label)) },
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun FinanceAccountGroup?.groupName(): String =
    if (this == null) {
        stringResource(R.string.account_group_none)
    } else {
        FinanceAccountScope.entries.first { it.group == this }.displayName()
    }

/** "Account group · Personal · Self": opens the group and nickname editor. */
@Composable
private fun AccountGroupRow(
    group: FinanceAccountGroup?,
    nickname: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A card like the chart below it, so the row lines up with the rest of
    // the screen instead of sitting at the ListItem's own inset.
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        AccountGroupListItem(group, nickname, onClick)
    }
}

/** Shown instead of the group row for an "Unknown bank" account, so its absence is explained. */
@Composable
private fun AccountGroupUnavailable(modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.account_group_title)) },
            supportingContent = { Text(stringResource(R.string.account_group_unavailable)) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

@Composable
private fun AccountGroupListItem(
    group: FinanceAccountGroup?,
    nickname: String,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(stringResource(R.string.account_group_title)) },
        supportingContent = { Text(listOf(group.groupName(), nickname).filter { it.isNotBlank() }.joinToString(" · ")) },
        trailingContent = { Icon(Icons.Outlined.Edit, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(R.string.account_group_edit),
                    role = Role.Button,
                    onClick = onClick,
                ),
    )
}

/**
 * Choose this account's group and nickname. Both survive rotation; nothing
 * is written until Save, and Save writes both in one settings update.
 */
@Composable
private fun AccountGroupDialog(
    initialGroup: FinanceAccountGroup?,
    initialNickname: String,
    onDismiss: () -> Unit,
    onSave: (FinanceAccountGroup?, String) -> Unit,
) {
    var group by rememberSaveable { mutableStateOf(initialGroup) }
    var nickname by rememberSaveable { mutableStateOf(initialNickname) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.account_group_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.account_group_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Column(Modifier.selectableGroup()) {
                    (listOf(null) + FinanceAccountGroup.entries).forEach { option ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .selectable(
                                        selected = group == option,
                                        onClick = { group = option },
                                        role = Role.RadioButton,
                                    ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = group == option, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(option.groupName())
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it.take(FinanceAccountSelection.MAX_LABEL_LENGTH) },
                    label = { Text(stringResource(R.string.account_nickname_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(group, nickname) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
