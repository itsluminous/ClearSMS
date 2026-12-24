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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.clearsms.R
import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.domain.cash.CashAmountInput
import app.clearsms.domain.cash.CashAmountProblem
import app.clearsms.domain.cash.CashBalanceMath
import app.clearsms.domain.cash.CashSummary
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.MoneyFormat
import app.clearsms.ui.common.ClockFormat
import app.clearsms.ui.common.rememberIs24Hour
import app.clearsms.ui.components.AmountKind
import app.clearsms.ui.components.BalanceRevealButton
import app.clearsms.ui.components.BalanceRevealCardButton
import app.clearsms.ui.components.BrandGlyph
import app.clearsms.ui.components.MaskedAmountText
import app.clearsms.ui.components.SenderAvatar
import app.clearsms.ui.components.SwipeDismissSnackbarHost
import app.clearsms.ui.components.combineDateAndTime
import kotlinx.coroutines.launch
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The cash wallet's row at the end of Finance > Accounts, shown only while
 * Settings > Finance > Track cash is on. Same shape as a bank account row,
 * so cash reads as one more wallet; its subtitle says the figure is typed
 * by the user, not read from an SMS.
 */
@Composable
fun CashAccountCard(
    summary: CashSummary,
    currency: String,
    gated: Boolean,
    revealed: Boolean,
    onOpen: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClickLabel = stringResource(R.string.cash_open_screen), onClick = onOpen)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SenderAvatar(name = stringResource(R.string.cash_wallet_name), glyph = BrandGlyph.WALLET)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.cash_wallet_name),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text =
                        if (summary.otherCurrencyCount > 0) {
                            pluralStringResource(
                                R.plurals.cash_other_currency_count,
                                summary.otherCurrencyCount,
                                summary.otherCurrencyCount,
                            )
                        } else {
                            stringResource(R.string.cash_wallet_subtitle)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            MaskedAmountText(
                amount = summary.balance,
                currency = currency,
                kind = AmountKind.BALANCE,
                gated = gated,
                revealed = revealed,
            )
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
    val description = stringResource(R.string.cash_amount_description, label, displayedAmount)
    Column(modifier = Modifier.clearAndSetSemantics { contentDescription = description }) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        MaskedAmountText(
            amount = amount,
            currency = currency,
            kind = kind,
            gated = gated,
            revealed = revealed,
            style = MaterialTheme.typography.titleSmall,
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
    val masked = state.balanceGated && !state.balancesRevealed
    val editing = state.entries.firstOrNull { it.id == editingId }
    val revealLabel = stringResource(R.string.balance_show_balances)
    // Balances re-hidden (app left, or restored after process death): an open
    // editor or count would show the hidden figures, so they close.
    LaunchedEffect(masked) {
        if (masked) {
            if (editingId != null) showSheet = false
            showCount = false
        }
    }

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
        // Same gate as Finance: the defaults are not the user's data, so the
        // body stays blank until the first emission instead of flashing an
        // empty wallet.
        if (!state.loaded) return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "cash_header") {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(stringResource(R.string.cash_balance), style = MaterialTheme.typography.labelLarge)
                        MaskedAmountText(
                            amount = state.summary.balance,
                            currency = state.currency,
                            kind = AmountKind.BALANCE,
                            gated = state.balanceGated,
                            revealed = state.balancesRevealed,
                            style = MaterialTheme.typography.headlineMedium,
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
                        if (state.summary.otherCurrencyCount > 0) {
                            Text(
                                pluralStringResource(
                                    R.plurals.cash_other_currency_count,
                                    state.summary.otherCurrencyCount,
                                    state.summary.otherCurrencyCount,
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        if (state.currency != state.homeCurrency) {
                            Text(
                                stringResource(R.string.cash_wallet_currency_notice, state.currency, state.homeCurrency),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        // Stacked full-width buttons: side by side they squeezed
                        // "Count cash" to one letter per line on a 320 dp screen.
                        Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    editingId = null
                                    showSheet = true
                                },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.cash_add_entry))
                            }
                            // Counting needs the real balance on screen: the adjustment
                            // is the difference from it.
                            val countLabel = stringResource(R.string.cash_count_cash)
                            OutlinedButton(
                                onClick = { if (masked) onToggleBalances() else showCount = true },
                                modifier =
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                                        // While hidden the tap unlocks first; say so.
                                        if (masked) contentDescription = "$countLabel, $revealLabel"
                                    },
                            ) { Text(countLabel) }
                        }
                    }
                }
            }
            if (state.entries.isNotEmpty()) {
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
                                        CashFilter.OUT -> stringResource(R.string.cash_out)
                                        CashFilter.IN -> stringResource(R.string.cash_in)
                                    },
                                )
                            }
                        }
                    }
                }
            }
            val today = LocalDate.now()
            state.groups.forEach { group ->
                item(key = "day_${group.date}") {
                    val dayTotal =
                        if (masked) {
                            stringResource(R.string.balance_hidden)
                        } else {
                            MoneyFormat.signed(kotlin.math.abs(group.total), positive = group.total >= 0, currencyCode = state.currency)
                        }
                    val dayLabel = formatCashDay(group.date, today)
                    val dayTotalLabel = stringResource(R.string.cash_day_total)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .clearAndSetSemantics {
                                heading()
                                contentDescription = "$dayLabel, $dayTotalLabel $dayTotal"
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(dayLabel, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Text(dayTotalLabel, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.width(4.dp))
                        MaskedAmountText(
                            amount = kotlin.math.abs(group.total),
                            currency = state.currency,
                            kind = if (group.total >= 0) AmountKind.CREDIT else AmountKind.DEBIT,
                            gated = state.balanceGated,
                            revealed = state.balancesRevealed,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                items(group.entries, key = { "entry_${it.id}" }) { entry ->
                    CashEntryRow(entry, state.currency, state.balanceGated, state.balancesRevealed, revealLabel) {
                        // A masked row opens nothing that would show its amount:
                        // the tap asks for the unlock first.
                        if (masked) {
                            onToggleBalances()
                        } else {
                            editingId = entry.id
                            showSheet = true
                        }
                    }
                }
            }
            if (state.entries.isEmpty()) {
                item(key = "cash_empty") {
                    Text(stringResource(R.string.cash_empty), modifier = Modifier.padding(vertical = 24.dp))
                }
            }
        }
    }

    // Composition gate, not just the effect above: a sheet restored after
    // process death never shows an entry before the balance state is known.
    if (showSheet && state.loaded && !(masked && editingId != null)) {
        QuickCashSheet(
            entry = editing,
            currency = editing?.currency ?: state.currency,
            onDismiss = { showSheet = false },
            onSave = { amount, kind, category, note, timestamp ->
                viewModel.save(editingId, amount, kind, category, note, timestamp)
            },
            onSaved = { another ->
                if (another) editingId = null else showSheet = false
            },
            onDelete = {
                editing?.let { deleted ->
                    viewModel.delete(deleted)
                    showSheet = false
                    scope.launch {
                        val result =
                            snackbarHostState.showSnackbar(
                                message = deletedMessage,
                                actionLabel = undoLabel,
                                duration = SnackbarDuration.Short,
                            )
                        if (result == SnackbarResult.ActionPerformed) viewModel.undoDelete(deleted)
                    }
                }
            },
        )
    }
    if (showCount) {
        CountCashDialog(
            currency = state.currency,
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
    walletCurrency: String,
    gated: Boolean,
    revealed: Boolean,
    revealLabel: String,
    onClick: () -> Unit,
) {
    val isIn = entry.kind.isIn
    val label =
        when {
            entry.kind.isAdjustment -> stringResource(R.string.cash_adjustment)
            isIn -> stringResource(R.string.cash_in)
            else -> stringResource(R.string.cash_out)
        }
    val displayedAmount =
        if (gated && !revealed) {
            stringResource(R.string.balance_hidden)
        } else {
            MoneyFormat.signed(entry.amount, positive = isIn, currencyCode = entry.currency)
        }
    // An adjustment is a correction, not a purchase: its category is not shown.
    val details =
        listOfNotNull(categoryLabel(entry.category).takeUnless { entry.kind.isAdjustment }, entry.note).joinToString(" · ")
    val otherCurrency = entry.currency != walletCurrency
    val otherCurrencyLabel = stringResource(R.string.cash_other_currency)
    val description =
        listOfNotNull(
            stringResource(R.string.cash_amount_description, label, displayedAmount),
            details,
            otherCurrencyLabel.takeIf { otherCurrency },
        ).joinToString(", ")
    // One TalkBack stop per entry: the click action on the outer node, a single
    // spoken description (kind, signed amount, details) from the content.
    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .clickable(
                    // While hidden the tap unlocks instead of opening the editor.
                    onClickLabel = if (gated && !revealed) revealLabel else stringResource(R.string.cash_edit_entry),
                    onClick = onClick,
                ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clearAndSetSemantics { contentDescription = description }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                MaskedAmountText(
                    amount = entry.amount,
                    currency = entry.currency,
                    kind = if (isIn) AmountKind.CREDIT else AmountKind.DEBIT,
                    gated = gated,
                    revealed = revealed,
                )
                if (otherCurrency) {
                    Text(otherCurrencyLabel, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickCashSheet(
    entry: CashEntryEntity?,
    currency: String,
    onDismiss: () -> Unit,
    onSave: (String, CashEntryKind, MerchantCategory, String?, Long) -> Boolean,
    onSaved: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val decimalSeparator = remember { DecimalFormatSymbols.getInstance(Locale.getDefault()).decimalSeparator }
    // rememberSaveable keyed on the entry: the sheet keeps what was typed
    // across a rotation, and switching to another entry starts fresh.
    var amount by rememberSaveable(entry?.id) {
        mutableStateOf(entry?.let { CashAmountInput.format(it.amount, it.currency, decimalSeparator) }.orEmpty())
    }
    var isIn by rememberSaveable(entry?.id) { mutableStateOf(entry?.kind?.isIn ?: false) }
    var category by rememberSaveable(entry?.id) { mutableStateOf(entry?.category ?: MerchantCategory.OTHER) }
    var note by rememberSaveable(entry?.id) { mutableStateOf(entry?.note.orEmpty()) }
    var timestamp by rememberSaveable(entry?.id) { mutableLongStateOf(entry?.timestamp ?: System.currentTimeMillis()) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val symbol = CurrencyCatalog.of(currency).symbol.trim()
    val isAdjustment = entry?.kind?.isAdjustment == true
    var problem by rememberSaveable { mutableStateOf<CashAmountProblem?>(null) }
    val amountError = cashAmountErrorText(problem, currency)

    fun kindToSave(): CashEntryKind = CashBalanceMath.editedKind(entry?.kind, isIn)

    fun trySave(): Boolean {
        val saved = onSave(amount, kindToSave(), category, note, timestamp)
        if (!saved) {
            invalid = true
            problem = CashAmountInput.problem(amount, currency) ?: CashAmountProblem.NOT_A_NUMBER
        }
        return saved
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(
                    when {
                        entry == null -> R.string.cash_add_entry
                        isAdjustment -> R.string.cash_edit_adjustment
                        else -> R.string.cash_edit_entry
                    },
                ),
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                value = amount,
                onValueChange = {
                    amount = it
                    invalid = false
                },
                label = { Text(stringResource(R.string.cash_amount)) },
                prefix = { Text(symbol) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                isError = invalid,
                supportingText =
                    if (invalid) {
                        { Text(amountError, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    } else {
                        null
                    },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focusRequester),
            )
            LaunchedEffect(Unit) { if (entry == null) focusRequester.requestFocus() }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                listOf(false, true).forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = isIn == option,
                        onClick = { isIn = option },
                        shape = SegmentedButtonDefaults.itemShape(index, 2),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(if (option) R.string.cash_in else R.string.cash_out)) }
                }
            }
            // A count adjustment is a correction, not a purchase: no category.
            if (!isAdjustment) {
                Text(
                    stringResource(R.string.cash_category),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 12.dp),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 6.dp)) {
                    items(CASH_CATEGORIES, key = { it.name }) { option ->
                        val selected = category == option
                        FilterChip(
                            selected = selected,
                            onClick = { category = option },
                            label = { Text(categoryLabel(option)) },
                            // Selection is shown by a check mark, not by colour alone.
                            leadingIcon =
                                if (selected) {
                                    {
                                        Icon(
                                            Icons.Outlined.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                                        )
                                    }
                                } else {
                                    null
                                },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text(stringResource(R.string.cash_note_optional)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { showPicker = true },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.cash_date_time, formatCashTime(timestamp, rememberIs24Hour())))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (entry != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.cash_delete_entry_desc))
                    }
                }
                Button(
                    onClick = { if (trySave()) onSaved(false) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.action_save)) }
                if (entry == null) {
                    OutlinedButton(
                        onClick = {
                            if (trySave()) {
                                amount = ""
                                note = ""
                                timestamp = System.currentTimeMillis()
                                onSaved(true)
                                focusRequester.requestFocus()
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.cash_save_add_another)) }
                }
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

/** Cash happened in the past: dates after today are not offered, and a time later today snaps to now. */
@OptIn(ExperimentalMaterial3Api::class)
private object PastOrTodayDates : SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long): Boolean {
        val date = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
        return date.year >= FIRST_YEAR && date <= LocalDate.now()
    }

    override fun isSelectableYear(year: Int): Boolean = year in FIRST_YEAR..LocalDate.now().year

    /** Restore drops pre-1970 times, so the picker never offers them. */
    private const val FIRST_YEAR = 1971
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
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli(),
            selectableDates = PastOrTodayDates,
        )
    // Same resolved 12/24-hour choice as every clock the app writes (#158).
    val timeState = rememberTimePickerState(initialHour = local.hour, initialMinute = local.minute, is24Hour = rememberIs24Hour())
    if (!timeStep) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(
                    enabled = dateState.selectedDateMillis != null,
                    onClick = { timeStep = true },
                ) { Text(stringResource(R.string.cash_pick_time)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        ) { DatePicker(dateState) }
    } else {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.cash_pick_time)) },
            text = { TimePicker(timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val chosen =
                        combineDateAndTime(
                            utcDateMillis = dateState.selectedDateMillis ?: return@TextButton,
                            hour = timeState.hour,
                            minute = timeState.minute,
                        )
                    onConfirm(minOf(chosen, System.currentTimeMillis()))
                }) { Text(stringResource(R.string.action_done)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun CountCashDialog(
    currency: String,
    onDismiss: () -> Unit,
    onCount: (String, String) -> Boolean,
) {
    var value by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable { mutableStateOf<CashAmountProblem?>(null) }
    val countNote = stringResource(R.string.cash_count_note)
    val countError = cashAmountErrorText(problem, currency, count = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cash_count_cash)) },
        text = {
            Column {
                Text(stringResource(R.string.cash_count_explainer), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = value,
                    onValueChange = {
                        value = it
                        invalid = false
                    },
                    label = { Text(stringResource(R.string.cash_amount_in_hand)) },
                    prefix = { Text(CurrencyCatalog.of(currency).symbol.trim()) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    isError = invalid,
                    supportingText =
                        if (invalid) {
                            { Text(countError, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        } else {
                            null
                        },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (!onCount(value, countNote)) {
                    invalid = true
                    problem = CashAmountInput.problem(value, currency, allowZero = true) ?: CashAmountProblem.NOT_A_NUMBER
                }
            }) {
                Text(stringResource(R.string.cash_count))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** What to fix in a refused amount, by reason, with an example in [currency]. */
@Composable
private fun cashAmountErrorText(
    problem: CashAmountProblem?,
    currency: String,
    count: Boolean = false,
): String {
    val decimalSeparator = remember { DecimalFormatSymbols.getInstance(Locale.getDefault()).decimalSeparator }
    val example = CashAmountInput.example(currency, decimalSeparator)
    val minorUnits = CurrencyCatalog.of(currency).minorUnits
    return when (problem) {
        CashAmountProblem.ZERO -> {
            stringResource(R.string.cash_amount_error)
        }

        CashAmountProblem.TOO_MANY_DECIMALS -> {
            if (minorUnits == 0) {
                stringResource(R.string.cash_amount_error_no_decimals, example)
            } else {
                pluralStringResource(R.plurals.cash_amount_error_decimals, minorUnits, minorUnits, example)
            }
        }

        CashAmountProblem.TOO_LARGE -> {
            stringResource(R.string.cash_amount_error_large)
        }

        CashAmountProblem.AMBIGUOUS -> {
            stringResource(R.string.cash_amount_error_ambiguous, example)
        }

        CashAmountProblem.NOT_A_NUMBER, null -> {
            if (count) stringResource(R.string.cash_count_error) else stringResource(R.string.cash_amount_error_number, example)
        }
    }
}

@Composable
private fun formatCashDay(
    date: LocalDate,
    today: LocalDate,
): String {
    val locale = Locale.getDefault()
    val pattern = if (date.year == today.year) "EEE, d MMM" else "EEE, d MMM yyyy"
    return date.format(DateTimeFormatter.ofPattern(pattern, locale))
}

@Composable
private fun formatCashTime(
    timestamp: Long,
    is24Hour: Boolean,
): String {
    val locale = Locale.getDefault()
    val time = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault())
    val day = time.format(DateTimeFormatter.ofPattern("d MMM", locale))
    return "$day, ${ClockFormat.clock(time, is24Hour, locale)}"
}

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
