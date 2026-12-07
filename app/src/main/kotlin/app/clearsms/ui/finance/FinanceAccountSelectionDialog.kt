package app.clearsms.ui.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.clearsms.R
import app.clearsms.data.db.AccountEntity
import app.clearsms.domain.model.AccountType

@Composable
internal fun FinanceAccountScope.displayName(): String =
    stringResource(
        when (this) {
            FinanceAccountScope.ALL -> R.string.finance_scope_all
            FinanceAccountScope.PERSONAL -> R.string.finance_scope_personal
            FinanceAccountScope.BUSINESS -> R.string.finance_scope_business
            FinanceAccountScope.OTHER -> R.string.finance_scope_other
            FinanceAccountScope.CUSTOM -> R.string.finance_scope_custom
        },
    )

@Composable
internal fun FinanceAccountScope.displayName(selection: FinanceAccountSelection): String =
    selection.labels[this]?.title?.takeIf { it.isNotBlank() } ?: displayName()

@Composable
private fun FinanceAccountGroup?.displayName(selection: FinanceAccountSelection): String =
    stringResource(
        when (this) {
            null -> R.string.finance_scope_unclassified
            FinanceAccountGroup.PERSONAL -> R.string.finance_scope_personal
            FinanceAccountGroup.BUSINESS -> R.string.finance_scope_business
            FinanceAccountGroup.OTHER -> R.string.finance_scope_other
        },
    ).let { default ->
        this?.let { selection.labels[FinanceAccountScope.valueOf(it.name)]?.title?.takeIf(String::isNotBlank) } ?: default
    }

@Composable
internal fun FinanceAccountSelectionDialog(
    selection: FinanceAccountSelection,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onSave: (FinanceAccountSelection) -> Unit,
) {
    var draft by remember(selection) { mutableStateOf(selection) }
    var editingLabels by remember { mutableStateOf(false) }
    val accountRows =
        accounts
            .mapNotNull { account -> FinanceAccountKey.from(account)?.let { key -> key to account } }
            .groupBy { it.first }
            .values
            .mapNotNull { it.singleOrNull() }
            .sortedWith(compareBy({ it.first.bankName }, { it.first.accountNumber }))
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(decorFitsSystemWindows = true),
        title = { Text(stringResource(R.string.finance_scope_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.finance_scope_help), style = MaterialTheme.typography.bodySmall)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(FinanceAccountScope.entries, key = { it.name }) { option ->
                        FilterChip(
                            selected = draft.scope == option,
                            onClick = { draft = draft.copy(scope = option) },
                            label = { Text(option.displayName(draft)) },
                        )
                    }
                }
                TextButton(onClick = { editingLabels = !editingLabels }) {
                    Text(stringResource(if (editingLabels) R.string.finance_scope_manage else R.string.finance_scope_edit_labels))
                }
                if (editingLabels) {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            listOf(FinanceAccountScope.PERSONAL, FinanceAccountScope.BUSINESS, FinanceAccountScope.OTHER),
                            key = { it.name },
                        ) { option ->
                            val label = draft.labels[option] ?: FinanceScopeLabel()
                            Text(option.displayName(), style = MaterialTheme.typography.titleSmall)
                            OutlinedTextField(
                                value = label.title,
                                onValueChange = { title ->
                                    if (title.length <= 24) {
                                        draft = draft.copy(labels = draft.labels + (option to label.copy(title = title)))
                                    }
                                },
                                label = { Text(stringResource(R.string.finance_scope_label_title)) },
                                placeholder = { Text(option.displayName()) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                            OutlinedTextField(
                                value = label.subtitle,
                                onValueChange = { subtitle ->
                                    if (subtitle.length <= 48) {
                                        draft = draft.copy(labels = draft.labels + (option to label.copy(subtitle = subtitle)))
                                    }
                                },
                                label = { Text(stringResource(R.string.finance_scope_label_subtitle)) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                    }
                } else if (accountRows.isEmpty()) {
                    Text(stringResource(R.string.finance_scope_no_accounts))
                } else {
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(accountRows, key = { it.second.id }) { (key, account) ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.finance_scope_account, account.bankName, account.accountNumber),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                if (account.type == AccountType.SAVINGS) {
                                    OutlinedTextField(
                                        value = draft.accountLabels[key].orEmpty(),
                                        onValueChange = { subtitle ->
                                            if (subtitle.length <= 48) {
                                                val labels =
                                                    if (subtitle.isEmpty()) {
                                                        draft.accountLabels - key
                                                    } else {
                                                        draft.accountLabels + (key to subtitle)
                                                    }
                                                draft = draft.copy(accountLabels = labels)
                                            }
                                        },
                                        label = { Text(stringResource(R.string.finance_scope_label_subtitle)) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                    )
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    items(listOf(null) + FinanceAccountGroup.entries) { group ->
                                        FilterChip(
                                            selected = draft.groups[key] == group,
                                            onClick = {
                                                val groups =
                                                    if (group == null) {
                                                        draft.groups - key
                                                    } else {
                                                        draft.groups + (key to group)
                                                    }
                                                draft = draft.copy(groups = groups)
                                            },
                                            label = { Text(group.displayName(draft)) },
                                        )
                                    }
                                }
                                if (draft.scope == FinanceAccountScope.CUSTOM) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = key in draft.customAccounts,
                                            onCheckedChange = { checked ->
                                                val keys =
                                                    if (checked) {
                                                        draft.customAccounts + key
                                                    } else {
                                                        draft.customAccounts - key
                                                    }
                                                draft = draft.copy(customAccounts = keys)
                                            },
                                        )
                                        Text(stringResource(R.string.finance_scope_include))
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft) },
            ) { Text(stringResource(R.string.finance_scope_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.finance_scope_cancel))
            }
        },
    )
}
