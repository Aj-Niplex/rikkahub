package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import me.rerere.rikkahub.data.secret.normalizeEnvVarName
import me.rerere.rikkahub.data.secret.normalizeSecretAlias
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.utils.writeClipboardText
import org.koin.compose.koinInject

@Composable
fun SettingSecretsPage() {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val secretVault: SecretVault = koinInject()
    val entries by secretVault.entries.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()

    var editingAlias by rememberSaveable { mutableStateOf<String?>(null) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var deletingAlias by rememberSaveable { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var dialogError by remember { mutableStateOf<String?>(null) }

    val editingTarget = remember(editingAlias, entries) { entries.firstOrNull { it.alias == editingAlias } }
    val deletingTarget = remember(deletingAlias, entries) { entries.firstOrNull { it.alias == deletingAlias } }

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
            FloatingActionButton(onClick = {
                dialogError = null
                showCreateDialog = true
            }) {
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
                            text = "Encrypted on-device API keys",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "Keys are encrypted with Android Keystore and never shared with AI models or cloud backups. " +
                                "Terminal commands automatically receive saved keys as environment variables (\$ALIAS) and {{secret:ALIAS}} placeholders, and newly generated keys can be saved straight to the Vault without ever being shown to the AI.",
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
                                    text = "Tap + to add a key, or let an assistant request or capture one securely.",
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
                    CardGroup(title = { Text("Saved keys (${entries.size})") }) {
                        entries.forEach { entry ->
                            item(
                                onClick = {
                                    dialogError = null
                                    editingAlias = entry.alias
                                },
                                leadingContent = {
                                    CardGroupIcon(
                                        icon = HugeIcons.Key01,
                                        containerColor = containerColor,
                                        contentColor = contentColor,
                                    )
                                },
                                headlineContent = {
                                    Text(entry.label.ifBlank { entry.alias })
                                },
                                supportingContent = {
                                    Text(
                                        text = "\$${entry.envVarName} · ${entry.placeholder}",
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                        IconButton(onClick = {
                                            dialogError = null
                                            editingAlias = entry.alias
                                        }) {
                                            Icon(
                                                imageVector = HugeIcons.Refresh01,
                                                contentDescription = "Update key",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        IconButton(onClick = { deletingAlias = entry.alias }) {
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
            isSaving = isSaving,
            errorMessage = dialogError,
            onClearError = { dialogError = null },
            onDismiss = { if (!isSaving) showCreateDialog = false },
            onSave = { alias, label, value ->
                if (isSaving) return@SecretEditorDialog
                isSaving = true
                dialogError = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            secretVault.saveSecret(
                                alias = alias,
                                secretValue = value,
                                label = label,
                            )
                        }
                    }
                    isSaving = false
                    result.onSuccess { saved ->
                        showCreateDialog = false
                        toaster.show("Saved ${saved.alias} to Vault")
                    }.onFailure { err ->
                        dialogError = "Failed to save key: ${err.message ?: "storage error"}"
                    }
                }
            },
        )
    }

    editingTarget?.let { target ->
        SecretEditorDialog(
            existing = target,
            isSaving = isSaving,
            errorMessage = dialogError,
            onClearError = { dialogError = null },
            onDismiss = { if (!isSaving) editingAlias = null },
            onSave = { alias, label, value ->
                if (isSaving) return@SecretEditorDialog
                isSaving = true
                dialogError = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            secretVault.saveSecret(
                                alias = alias,
                                secretValue = value,
                                label = label,
                            )
                        }
                    }
                    isSaving = false
                    result.onSuccess {
                        editingAlias = null
                        toaster.show("Updated ${target.alias}")
                    }.onFailure { err ->
                        dialogError = "Failed to update key: ${err.message ?: "storage error"}"
                    }
                }
            },
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!isSaving) deletingAlias = null },
            title = { Text("Delete ${target.alias}?") },
            text = {
                Text("This permanently removes the encrypted key from your device. Tools and scripts using \$${target.envVarName} or ${target.placeholder} will stop receiving it.")
            },
            confirmButton = {
                TextButton(
                    enabled = !isSaving,
                    onClick = {
                        if (isSaving) return@TextButton
                        isSaving = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { secretVault.deleteSecret(target.alias) }
                            }
                            isSaving = false
                            result.onSuccess {
                                deletingAlias = null
                                toaster.show("Deleted ${target.alias}")
                            }.onFailure { err ->
                                toaster.show("Failed to delete key: ${err.message ?: "storage error"}")
                            }
                        }
                    },
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(enabled = !isSaving, onClick = { deletingAlias = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun SecretEditorDialog(
    existing: SecretMetadata?,
    isSaving: Boolean,
    errorMessage: String?,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (alias: String, label: String, value: String) -> Unit,
) {
    var alias by rememberSaveable(existing?.alias) { mutableStateOf(existing?.alias ?: "") }
    var label by rememberSaveable(existing?.alias) { mutableStateOf(existing?.label ?: "") }
    var secretValue by remember(existing?.alias) { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }

    val aliasValid = existing != null || alias.any { it.isLetterOrDigit() }
    val preview = remember(alias, aliasValid) {
        if (alias.isBlank() || !aliasValid) "" else "\$${normalizeEnvVarName(alias)} · {{secret:${normalizeSecretAlias(alias)}}}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (existing == null) "Add API Key" else "Update ${existing.alias}")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = {
                        if (existing == null) {
                            alias = it
                            onClearError()
                        }
                    },
                    enabled = existing == null && !isSaving,
                    isError = alias.isNotBlank() && !aliasValid,
                    label = { Text("Key name (alias)") },
                    placeholder = { Text("e.g. GITHUB_TOKEN") },
                    supportingText = when {
                        alias.isNotBlank() && !aliasValid -> {
                            { Text("Must contain at least one letter or digit") }
                        }
                        preview.isNotEmpty() -> {
                            {
                                Text(
                                    text = preview,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                        else -> null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = label,
                    onValueChange = {
                        label = it
                        onClearError()
                    },
                    enabled = !isSaving,
                    label = { Text("Display label (optional)") },
                    placeholder = { Text("e.g. GitHub Personal Token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = secretValue,
                    onValueChange = {
                        secretValue = it
                        onClearError()
                    },
                    enabled = !isSaving,
                    label = { Text(if (existing == null) "API key value" else "New API key value") },
                    placeholder = { Text("Paste key here") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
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

                errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSaving && aliasValid && alias.isNotBlank() && secretValue.isNotBlank(),
                onClick = {
                    onSave(alias, label, secretValue)
                },
            ) {
                Text(if (existing == null) "Save" else "Update")
            }
        },
        dismissButton = {
            TextButton(enabled = !isSaving, onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
