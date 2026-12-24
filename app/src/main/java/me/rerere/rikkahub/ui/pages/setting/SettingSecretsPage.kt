package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Key01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.data.secret.SecretMetadata
import me.rerere.rikkahub.data.secret.SecretVault
import me.rerere.rikkahub.data.secret.normalizeSecretAlias
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.utils.writeClipboardText
import org.koin.compose.koinInject
import java.text.DateFormat
import java.util.Date

@Composable
fun SettingSecretsPage() {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val secretVault: SecretVault = koinInject()
    val entries by secretVault.entries.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val toaster = LocalToaster.current

    var editingTarget by remember { mutableStateOf<SecretMetadata?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var deletingTarget by remember { mutableStateOf<SecretMetadata?>(null) }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("API Key Vault") },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showCreateDialog = true }) {
                Icon(HugeIcons.Add01, contentDescription = "Add API key")
            }
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item("vaultInfo") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Private on-device key storage",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Keys are encrypted with Android Keystore and never sent to AI models or cloud backups. " +
                                "Use {{secret:ALIAS}} in MCP headers, MCP tool calls, or Workspace commands—the app injects the real key only when executing and hides it from all outputs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }

            if (entries.isEmpty()) {
                item("emptyState") {
                    CardGroup(title = { Text("Saved keys") }) {
                        formItem {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(vertical = 8.dp),
                            ) {
                                Text(
                                    text = "No API keys saved yet",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Tap + to add one now, or let an assistant request a key securely in chat.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else {
                item("savedKeys") {
                    val containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
                    CardGroup(title = { Text("Saved keys (${entries.size})") }) {
                        entries.forEach { entry ->
                            val expired = entry.isExpired()
                            val statusText = buildString {
                                append(entry.placeholder)
                                entry.expiresAtMillis?.let { exp ->
                                    append(" · ")
                                    append(if (expired) "Expired " else "Expires ")
                                    append(dateFormat.format(Date(exp)))
                                } ?: append(" · No expiry")
                            }
                            item(
                                onClick = { editingTarget = entry },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.Key01,
                                        containerColor = if (expired) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            containerColor
                                        },
                                        contentColor = if (expired) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            contentColor
                                        },
                                    )
                                },
                                headlineContent = {
                                    Text(entry.label.ifBlank { entry.alias })
                                },
                                supportingContent = {
                                    Text(
                                        text = statusText,
                                        color = if (expired) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                },
                                trailingContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = {
                                            context.writeClipboardText(entry.placeholder)
                                            toaster.show("Copied ${entry.placeholder}")
                                        }) {
                                            Icon(
                                                imageVector = HugeIcons.Copy01,
                                                contentDescription = "Copy placeholder",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(onClick = { editingTarget = entry }) {
                                            Icon(
                                                imageVector = HugeIcons.Refresh01,
                                                contentDescription = "Rotate key",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(onClick = { deletingTarget = entry }) {
                                            Icon(
                                                imageVector = HugeIcons.Delete01,
                                                contentDescription = "Delete key",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        SecretEditorDialog(
            existing = null,
            onDismiss = { showCreateDialog = false },
            onSave = { alias, label, value, expiryDays ->
                secretVault.saveSecret(
                    alias = alias,
                    secretValue = value,
                    label = label,
                    expiresInDays = expiryDays,
                )
                showCreateDialog = false
                toaster.show("Saved ${normalizeSecretAlias(alias)} to Vault")
            },
        )
    }

    editingTarget?.let { target ->
        SecretEditorDialog(
            existing = target,
            onDismiss = { editingTarget = null },
            onSave = { alias, label, value, expiryDays ->
                secretVault.saveSecret(
                    alias = alias,
                    secretValue = value,
                    label = label,
                    expiresInDays = expiryDays,
                )
                editingTarget = null
                toaster.show("Updated ${target.alias}")
            },
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingTarget = null },
            title = { Text("Delete ${target.alias}?") },
            text = {
                Text("This permanently removes the encrypted key from your device. Tools referencing ${target.placeholder} will stop receiving it.")
            },
            confirmButton = {
                TextButton(onClick = {
                    secretVault.deleteSecret(target.alias)
                    deletingTarget = null
                    toaster.show("Deleted ${target.alias}")
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SecretEditorDialog(
    existing: SecretMetadata?,
    onDismiss: () -> Unit,
    onSave: (alias: String, label: String, value: String, expiryDays: Int?) -> Unit,
) {
    var alias by remember(existing) { mutableStateOf(existing?.alias ?: "") }
    var label by remember(existing) { mutableStateOf(existing?.label ?: "") }
    var secretValue by remember(existing) { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }
    var expiryDays by remember(existing) { mutableStateOf<Int?>(7) }

    val normalizedPreview = remember(alias) {
        if (alias.isBlank()) "" else "{{secret:${normalizeSecretAlias(alias)}}}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (existing == null) "Add API Key" else "Rotate ${existing.alias}")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { if (existing == null) alias = it },
                    enabled = existing == null,
                    label = { Text("Key nickname (alias)") },
                    placeholder = { Text("e.g. WEEKLY_AUTH_KEY") },
                    supportingText = if (normalizedPreview.isNotEmpty()) {
                        {
                            Text(
                                text = "Placeholder: $normalizedPreview",
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Display label (optional)") },
                    placeholder = { Text("e.g. Weekly Auth Token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = secretValue,
                    onValueChange = { secretValue = it },
                    label = { Text(if (existing == null) "Secret API key" else "New secret API key") },
                    placeholder = { Text("Paste key here") },
                    singleLine = true,
                    visualTransformation = if (showSecret) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { showSecret = !showSecret }) {
                            Icon(
                                imageVector = if (showSecret) HugeIcons.ViewOff else HugeIcons.View,
                                contentDescription = if (showSecret) "Hide key" else "Show key",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Expiry reminder",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf(
                            null to "Never",
                            7 to "7 days",
                            30 to "30 days",
                            90 to "90 days",
                        ).forEach { (days, title) ->
                            FilterChip(
                                selected = expiryDays == days,
                                onClick = { expiryDays = days },
                                label = { Text(title, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = alias.isNotBlank() && secretValue.isNotBlank(),
                onClick = {
                    onSave(alias, label, secretValue, expiryDays)
                },
            ) {
                Text(if (existing == null) "Save" else "Update")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
