package app.clearsms.ui.finance

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clearsms.R
import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.domain.cash.CashAtmSuggestion
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.MoneyFormat
import app.clearsms.ui.components.AmountKind
import app.clearsms.ui.components.BalanceRevealButton
import app.clearsms.ui.components.BalanceRevealCardButton
import app.clearsms.ui.components.MaskedAmountText
import app.clearsms.ui.components.SwipeDismissSnackbarHost
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun CashOnHandCard(
    balance: Double,
    monthIn: Double,
    monthOut: Double,
    currency: String,
    otherCurrencyCount: Int,
    gated: Boolean,
    revealed: Boolean,
    onOpen: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.cash_open_screen), onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Payments, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.cash_on_hand),
                    style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.cash_add))
                }
            }
            MaskedAmountText(
                amount = balance,
                currency = currency,
                kind = AmountKind.BALANCE,
                gated = gated,
                revealed = revealed,
                style = androidx.compose.material3.MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                CashMiniTotal(stringResource(R.string.cash_in), monthIn, currency, AmountKind.CREDIT, gated, revealed)
                CashMiniTotal(stringResource(R.string.cash_out), monthOut, currency, AmountKind.DEBIT, gated, revealed)
            }
            if (otherCurrencyCount > 0) {
                Text(
                    stringResource(R.string.cash_other_currency_count, otherCurrencyCount),
                    style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun CashMiniTotal(
    label: String,
    amount: Double,
    currency: String,
    kind: AmountKind,
    gated: Boolean,
    revealed: Boolean,
) {
    val displayedAmount =
        if (gated && !revealed) {
            stringResource(R.string.balance_hidden)
        } else {
            MoneyFormat.signed(amount, positive = kind == AmountKind.CREDIT, currencyCode = currency)
        }
    val amountDescription = "$label $displayedAmount"
    Column(
        modifier =
            Modifier.semantics(mergeDescendants = true) {
                contentDescription = amountDescription
            },
    ) {
        Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelMedium)
        MaskedAmountText(
            amount = amount,
            currency = currency,
            kind = kind,
            gated = gated,
            revealed = revealed,
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CashScreen(
    onBack: () -> Unit,
    viewModel: CashViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showSheet by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showCount by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val deletedMessage = stringResource(R.string.cash_deleted)
    val undoLabel = stringResource(R.string.undo_action)
    val onToggleBalances =
        balanceToggleHandler(
            revealed = state.balancesRevealed,
            onReveal = viewModel::revealBalances,
            onConceal = viewModel::concealBalances,
        )
    val editing = state.entries.firstOrNull { it.id == editingId }

    Scaffold(
        snackbarHost = { SwipeDismissSnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.cash_on_hand)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "cash_header") {
                Card(
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.cash_balance), style = androidx.compose.material3.MaterialTheme.typography.labelLarge)
                        MaskedAmountText(
                            amount = state.summary.balance,
                            currency = state.currency,
                            kind = AmountKind.BALANCE,
                            gated = state.balanceGated,
                            revealed = state.balancesRevealed,
                            style = androidx.compose.material3.MaterialTheme.typography.headlineMedium,
                        )
                        BalanceRevealCardButton(
                            state = BalanceRevealButton.state(state.balanceGated, state.balancesRevealed),
                            onToggle = onToggleBalances,
                        )
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            CashMiniTotal(
                                stringResource(R.string.cash_in_this_month),
                                state.summary.monthIn,
                                state.currency,
                                AmountKind.CREDIT,
                                state.balanceGated,
                                state.balancesRevealed,
                            )
                            CashMiniTotal(
                                stringResource(R.string.cash_out_this_month),
                                state.summary.monthOut,
                                state.currency,
                                AmountKind.DEBIT,
                                state.balanceGated,
                                state.balancesRevealed,
                            )
                        }
                        Button(
                            onClick = { showCount = true },
                            enabled = state.loaded && state.balancesRevealed,
                            modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.cash_count_cash))
                        }
                    }
                }
            }
            if (state.atmSuggestions.isNotEmpty()) {
                item(key = "atm_suggestions") {
                    Text(
                        stringResource(R.string.cash_atm_suggestions),
                        style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                    )
                }
                items(state.atmSuggestions, key = { "atm_${it.transaction.rawSmsId}" }) { suggestion ->
                    AtmSuggestionCard(suggestion, viewModel::addAtmSuggestion, viewModel::dismissAtmSuggestion)
                }
            }
            item(key = "cash_actions") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        editingId = null
                        showSheet = true
                    }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.cash_add))
                    }
                }
            }
            item(key = "cash_filters") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    CashFilter.entries.forEachIndexed { index, filter ->
                        SegmentedButton(
                            selected = state.filter == filter,
                            onClick = { viewModel.setFilter(filter) },
                            shape = SegmentedButtonDefaults.itemShape(index, CashFilter.entries.size),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                when (filter) {
                                    CashFilter.ALL -> stringResource(R.string.cash_filter_all)
                                    CashFilter.OUT -> stringResource(R.string.cash_filter_out)
                                    CashFilter.IN -> stringResource(R.string.cash_filter_in)
                                },
                            )
                        }
                    }
                }
            }
            state.groups.forEach { group ->
                item(key = "day_${group.date}") {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            group.date.format(DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())),
                            modifier = Modifier.weight(1f),
                            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.cash_day_total),
                            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        )
                        MaskedAmountText(
                            amount = kotlin.math.abs(group.total),
                            currency = state.currency,
                            kind = if (group.total >= 0) AmountKind.CREDIT else AmountKind.DEBIT,
                            gated = state.balanceGated,
                            revealed = state.balancesRevealed,
                            style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                items(group.entries, key = { "entry_${it.id}" }) { entry ->
                    CashEntryRow(entry, state.currency, state.balanceGated, state.balancesRevealed) {
                        editingId = entry.id
                        showSheet = true
                    }
                }
            }
            if (state.groups.isEmpty()) {
                item(key = "cash_empty") { Text(stringResource(R.string.cash_empty), modifier = Modifier.padding(vertical = 24.dp)) }
            }
        }
    }

    if (showSheet) {
        QuickCashSheet(
            entry = editing,
            onDismiss = { showSheet = false },
            onSave = { amount, kind, category, note, timestamp ->
                viewModel.save(editingId, amount, kind, category, note, timestamp)
            },
            onSaved = { another ->
                if (another) editingId = null else showSheet = false
            },
            onDelete = {
                editing?.let {
                    viewModel.delete(it)
                    showSheet = false
                    scope.launch {
                        val result = snackbarHostState.showSnackbar(deletedMessage, actionLabel = undoLabel)
                        if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete()
                    }
                }
            },
        )
    }
    if (showCount) {
        CountCashDialog(
            onDismiss = { showCount = false },
            onCount = { value, note ->
                val valid = viewModel.countCash(value, note)
                if (valid) showCount = false
                valid
            },
        )
    }
}

@Composable
private fun CashEntryRow(
    entry: CashEntryEntity,
    defaultCurrency: String,
    gated: Boolean,
    revealed: Boolean,
    onClick: () -> Unit,
) {
    val isIn = entry.kind == CashEntryKind.IN || entry.kind == CashEntryKind.ADJUSTMENT_IN
    val label = if (isIn) stringResource(R.string.cash_in) else stringResource(R.string.cash_out)
    val displayedAmount =
        if (gated && !revealed) {
            stringResource(R.string.balance_hidden)
        } else {
            MoneyFormat.signed(entry.amount, positive = isIn, currencyCode = entry.currency)
        }
    val amountDescription = "$label $displayedAmount"
    Card(modifier = Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.cash_edit), onClick = onClick)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                Text(
                    listOfNotNull(categoryLabel(entry.category), entry.note).joinToString(" · "),
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (entry.currency == defaultCurrency) {
                MaskedAmountText(
                    amount = entry.amount,
                    currency = entry.currency,
                    kind = if (isIn) AmountKind.CREDIT else AmountKind.DEBIT,
                    gated = gated,
                    revealed = revealed,
                    modifier = Modifier.semantics { contentDescription = amountDescription },
                )
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    MaskedAmountText(
                        amount = entry.amount,
                        currency = entry.currency,
                        kind = if (isIn) AmountKind.CREDIT else AmountKind.DEBIT,
                        gated = gated,
                        revealed = revealed,
                        modifier = Modifier.semantics { contentDescription = amountDescription },
                    )
                    Text(
                        stringResource(R.string.cash_other_currency),
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun AtmSuggestionCard(
    suggestion: CashAtmSuggestion,
    onAdd: (CashAtmSuggestion) -> Unit,
    onDismiss: (CashAtmSuggestion) -> Unit,
) {
    val merchant = suggestion.transaction.merchantName ?: stringResource(R.string.cash_atm)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                stringResource(
                    R.string.cash_atm_suggestion,
                    MoneyFormat.format(suggestion.transaction.amount, suggestion.transaction.currency),
                    merchant,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                AssistChip(
                    onClick = { onAdd(suggestion) },
                    label = { Text(stringResource(R.string.cash_add)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                AssistChip(
                    onClick = { onDismiss(suggestion) },
                    label = { Text(stringResource(R.string.cash_dismiss)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickCashSheet(
    entry: CashEntryEntity?,
    onDismiss: () -> Unit,
    onSave: (String, CashEntryKind, MerchantCategory, String?, Long) -> Boolean,
    onSaved: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    var amount by remember(entry?.id) { mutableStateOf(entry?.amount?.let { "%.2f".format(Locale.US, it) }.orEmpty()) }
    var kind by remember(entry?.id) { mutableStateOf(entry?.kind ?: CashEntryKind.OUT) }
    var category by remember(entry?.id) { mutableStateOf(entry?.category ?: MerchantCategory.OTHER) }
    var note by remember(entry?.id) { mutableStateOf(entry?.note.orEmpty()) }
    var timestamp by remember(entry?.id) { mutableStateOf(entry?.timestamp ?: System.currentTimeMillis()) }
    var invalid by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                if (entry ==
                    null
                ) {
                    stringResource(R.string.cash_add_entry)
                } else {
                    stringResource(R.string.cash_edit_entry)
                },
                style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                value = amount,
                onValueChange = {
                    amount = it
                    invalid = false
                },
                label = { Text(stringResource(R.string.cash_amount)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                isError = invalid,
                supportingText = if (invalid) ({ Text(stringResource(R.string.cash_amount_error)) }) else null,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focusRequester),
            )
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                listOf(CashEntryKind.OUT, CashEntryKind.IN).forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = kind == option,
                        onClick = { kind = option },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(if (option == CashEntryKind.OUT) stringResource(R.string.cash_out) else stringResource(R.string.cash_in)) }
                }
            }
            Text(
                stringResource(R.string.cash_category),
                style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 12.dp),
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                items(CASH_CATEGORIES, key = { it.name }) { option ->
                    FilterChip(
                        selected = category == option,
                        onClick = { category = option },
                        label = { Text(categoryLabel(option)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            OutlinedTextField(value = note, onValueChange = {
                note = it
            }, label = { Text(stringResource(R.string.cash_note_optional)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cash_date_time, formatCashTime(timestamp)))
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entry != null) {
                    val deleteDescription = stringResource(R.string.cash_delete_entry_desc)
                    IconButton(onClick = onDelete, modifier = Modifier.size(48.dp).semantics { contentDescription = deleteDescription }) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                    }
                }
                Button(
                    onClick = {
                        if (onSave(amount, kind, category, note, timestamp)) onSaved(false) else invalid = true
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.action_save)) }
                Button(
                    onClick = {
                        if (onSave(amount, kind, category, note, timestamp)) {
                            amount = ""
                            note = ""
                            timestamp = System.currentTimeMillis()
                            onSaved(true)
                        } else {
                            invalid = true
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.cash_save_add_another)) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    if (showPicker) {
        CashDateTimePicker(timestamp, onDismiss = { showPicker = false }) { selected ->
            timestamp = selected
            showPicker = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CashDateTimePicker(
    timestamp: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
) {
    var timeStep by rememberSaveable { mutableStateOf(false) }
    val local = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault())
    val dateState =
        rememberDatePickerState(
            initialSelectedDateMillis =
                local
                    .toLocalDate()
                    .atStartOfDay(ZoneId.of("UTC"))
                    .toInstant()
                    .toEpochMilli(),
        )
    val timeState = rememberTimePickerState(initialHour = local.hour, initialMinute = local.minute, is24Hour = true)
    if (!timeStep) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = { TextButton(onClick = { timeStep = true }) { Text(stringResource(R.string.cash_pick_time)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(dateState) }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.cash_pick_time)) },
            text = { TimePicker(timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val date =
                        Instant
                            .ofEpochMilli(
                                dateState.selectedDateMillis ?: return@TextButton,
                            ).atZone(ZoneId.of("UTC"))
                            .toLocalDate()
                    onConfirm(
                        date
                            .atTime(timeState.hour, timeState.minute)
                            .atZone(ZoneId.systemDefault())
                            .toInstant()
                            .toEpochMilli(),
                    )
                }) { Text(stringResource(R.string.action_done)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun CountCashDialog(
    onDismiss: () -> Unit,
    onCount: (String, String) -> Boolean,
) {
    var value by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val countNote = stringResource(R.string.cash_count_note)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cash_count_cash)) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = {
                    value = it
                    invalid = false
                },
                label = { Text(stringResource(R.string.cash_amount_in_hand)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                isError = invalid,
                supportingText = if (invalid) ({ Text(stringResource(R.string.cash_amount_error)) }) else null,
            )
        },
        confirmButton = {
            TextButton(onClick = { if (!onCount(value, countNote)) invalid = true }) {
                Text(stringResource(R.string.cash_count))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun formatCashTime(timestamp: Long): String =
    DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault()).format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))

private val CASH_CATEGORIES =
    listOf(
        MerchantCategory.FOOD,
        MerchantCategory.TRANSPORTATION,
        MerchantCategory.SHOPPING,
        MerchantCategory.UTILITY_BILL,
        MerchantCategory.EDUCATION,
        MerchantCategory.HOSPITAL,
        MerchantCategory.ENTERTAINMENT,
        MerchantCategory.OTHER,
    )

@Composable
private fun categoryLabel(category: MerchantCategory): String =
    stringResource(
        when (category) {
            MerchantCategory.FOOD -> R.string.category_food
            MerchantCategory.TRANSPORTATION -> R.string.category_transport
            MerchantCategory.SHOPPING -> R.string.category_shopping
            MerchantCategory.UTILITY_BILL -> R.string.category_utility_bills
            MerchantCategory.EDUCATION -> R.string.category_education
            MerchantCategory.HOSPITAL -> R.string.category_hospital
            MerchantCategory.ENTERTAINMENT -> R.string.category_entertainment
            else -> R.string.category_other
        },
    )
