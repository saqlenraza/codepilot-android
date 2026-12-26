package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.MaskedApiKeyInfo
import com.example.ai.ProviderType
import com.example.ai.cleanDisplayName
import com.example.data.local.ProviderConfigEntity
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.Toggle
import com.example.ui.icons.AppIcons
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

private val FallbackControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val FallbackSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@Composable
fun ProviderKeyPoolPanel(
    providerName: String,
    keys: List<MaskedApiKeyInfo>,
    onAddBackupKey: (label: String, rawKey: String) -> Unit,
    onPromoteKey: (keyId: String) -> Unit,
    onRemoveKey: (keyId: String) -> Unit
) {
    val colors = FlightDeckTheme.colors
    var showAddKeyDialog by remember { mutableStateOf(false) }
    var deletingKey by remember { mutableStateOf<MaskedApiKeyInfo?>(null) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "API keys (${keys.size})",
                style = MaterialTheme.typography.labelLarge,
                color = colors.textMuted
            )
            TextButton(
                onClick = { showAddKeyDialog = true },
                modifier = Modifier.testTag("add_backup_key_btn")
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = colors.amber, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add backup key", style = MaterialTheme.typography.labelLarge, color = colors.amber)
            }
        }

        if (keys.isNotEmpty()) {
            keys.forEach { keyInfo ->
                Surface(
                    shape = FallbackControlShape,
                    color = colors.panelAlt,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (keyInfo.isPrimary) colors.amber.copy(alpha = 0.55f) else colors.hairline
                    ),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            AppIcons.Key,
                            contentDescription = null,
                            tint = if (keyInfo.isPrimary) colors.amber else colors.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = keyInfo.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (keyInfo.isPrimary) {
                                    Chip(label = "Primary", variant = ChipVariant.Selected)
                                }
                                if (keyInfo.isCoolingDown) {
                                    Chip(label = "Limit ${keyInfo.cooldownRemainingSec}s", variant = ChipVariant.Caution)
                                }
                            }
                            Text(
                                text = keyInfo.maskedPreview,
                                style = MonoMetaTextStyle,
                                color = colors.textMuted
                            )
                        }
                        if (!keyInfo.isPrimary) {
                            IconAction(
                                icon = AppIcons.StarOutline,
                                tooltip = "Make primary key",
                                onClick = { onPromoteKey(keyInfo.id) }
                            )
                        } else {
                            Icon(
                                Icons.Filled.Star,
                                contentDescription = "Primary key",
                                tint = colors.amber,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp)
                                    .size(18.dp)
                            )
                        }
                        IconAction(
                            icon = AppIcons.DeleteOutline,
                            tooltip = "Remove key",
                            destructive = true,
                            onClick = { deletingKey = keyInfo }
                        )
                    }
                }
            }
            Text(
                text = "Rotates to the next key automatically on HTTP 429 rate limits or quota exhaustion.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted
            )
        }
    }

    if (showAddKeyDialog) {
        AddBackupKeyDialog(
            providerName = providerName,
            defaultLabel = "Key ${keys.size + 1}",
            onDismiss = { showAddKeyDialog = false },
            onSave = { label, rawKey ->
                onAddBackupKey(label, rawKey)
                showAddKeyDialog = false
            }
        )
    }

    deletingKey?.let { key ->
        ConfirmDialog(
            title = "Remove '${key.label}'?",
            message = "Deletes this encrypted API key from $providerName.",
            confirmLabel = "Remove",
            destructive = true,
            onConfirm = {
                onRemoveKey(key.id)
                deletingKey = null
            },
            onDismiss = { deletingKey = null }
        )
    }
}

@Composable
fun FallbackChainCard(
    providers: List<ProviderConfigEntity>,
    fallbackEnabled: Boolean,
    vaultVersion: Int,
    keyCountForProvider: (ProviderConfigEntity) -> Int,
    onSetFallbackEnabled: (Boolean) -> Unit,
    onToggleProviderEnabled: (String, Boolean) -> Unit,
    onMoveProviderPriority: (String, Boolean) -> Unit,
    onAddKeyToProvider: (providerId: String, label: String, rawKey: String) -> Unit,
    onAddFallbackProvider: (name: String, type: ProviderType, baseUrl: String, modelId: String, apiKey: String?) -> Unit,
    onDeleteFallbackProvider: (String) -> Unit
) {
    val colors = FlightDeckTheme.colors
    var showAddProviderDialog by remember { mutableStateOf(false) }
    var addKeyTargetProvider by remember { mutableStateOf<ProviderConfigEntity?>(null) }
    var deletingProvider by remember { mutableStateOf<ProviderConfigEntity?>(null) }

    val visibleChain = remember(providers, vaultVersion) {
        providers
            .sortedBy { it.priorityOrder }
            .filter { p ->
                p.priorityOrder == 0 ||
                    p.isEnabled ||
                    keyCountForProvider(p) > 0 ||
                    p.id.startsWith("provider_fb_")
            }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "Automatic fallback",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Switch automatically to backup keys or providers when one hits a rate limit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                }
                Toggle(
                    checked = fallbackEnabled,
                    onCheckedChange = onSetFallbackEnabled,
                    modifier = Modifier.testTag("fallback_enabled_switch")
                )
            }
        }

        if (visibleChain.isNotEmpty()) {
            visibleChain.forEachIndexed { index, provider ->
                val keysCount = remember(provider.id, vaultVersion) { keyCountForProvider(provider) }
                val isPrimary = index == 0
                val badgeText = if (isPrimary) "#1 Primary" else "#${index + 1} Fallback"

                Panel(
                    borderColor = if (isPrimary) colors.amber.copy(alpha = 0.55f) else colors.hairline,
                    contentPadding = PaddingValues(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Chip(
                            label = badgeText,
                            variant = if (isPrimary) ChipVariant.Selected else ChipVariant.Neutral
                        )
                        Text(
                            text = provider.cleanDisplayName(isPrimary = isPrimary),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (!isPrimary) {
                            Toggle(
                                checked = provider.isEnabled,
                                onCheckedChange = { onToggleProviderEnabled(provider.id, it) }
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    val type = ProviderType.fromId(provider.providerType)
                    val modelLabel = provider.modelId.ifBlank { type.defaultModel }
                    Text(
                        text = modelLabel,
                        style = MonoMetaTextStyle,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val keySummary = when {
                            !type.requiresApiKey -> "Local"
                            keysCount == 0 -> "No key"
                            keysCount == 1 -> "1 key"
                            else -> "$keysCount keys"
                        }
                        Chip(
                            label = keySummary,
                            variant = if (!type.requiresApiKey || keysCount > 0) ChipVariant.Success else ChipVariant.Caution
                        )

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (type.requiresApiKey) {
                                TextButton(onClick = { addKeyTargetProvider = provider }) {
                                    Text("+ Key", style = MaterialTheme.typography.labelLarge, color = colors.amber)
                                }
                            }
                            if (index > 0) {
                                IconAction(
                                    icon = AppIcons.ArrowUpward,
                                    tooltip = "Move higher priority",
                                    onClick = { onMoveProviderPriority(provider.id, true) }
                                )
                            }
                            if (index < visibleChain.lastIndex) {
                                IconAction(
                                    icon = AppIcons.ArrowDownward,
                                    tooltip = "Move lower priority",
                                    onClick = { onMoveProviderPriority(provider.id, false) }
                                )
                            }
                            if (!isPrimary) {
                                IconAction(
                                    icon = AppIcons.DeleteOutline,
                                    tooltip = "Remove fallback provider",
                                    destructive = true,
                                    onClick = { deletingProvider = provider }
                                )
                            }
                        }
                    }
                }
            }
        }

        PrimaryButton(
            text = "Add fallback provider",
            icon = Icons.Filled.Add,
            onClick = { showAddProviderDialog = true },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("add_fallback_provider_btn")
        )
    }

    addKeyTargetProvider?.let { target ->
        val existingCount = keyCountForProvider(target)
        AddBackupKeyDialog(
            providerName = target.cleanDisplayName(isPrimary = target.priorityOrder == 0),
            defaultLabel = "Key ${existingCount + 1}",
            onDismiss = { addKeyTargetProvider = null },
            onSave = { label, rawKey ->
                onAddKeyToProvider(target.id, label, rawKey)
                addKeyTargetProvider = null
            }
        )
    }

    if (showAddProviderDialog) {
        AddFallbackProviderDialog(
            onDismiss = { showAddProviderDialog = false },
            onAdd = { name, type, baseUrl, modelId, apiKey ->
                onAddFallbackProvider(name, type, baseUrl, modelId, apiKey)
                showAddProviderDialog = false
            }
        )
    }

    deletingProvider?.let { target ->
        ConfirmDialog(
            title = "Remove '${target.cleanDisplayName(isPrimary = false)}'?",
            message = "Removes this fallback provider from your priority chain.",
            confirmLabel = "Remove",
            destructive = true,
            onConfirm = {
                onDeleteFallbackProvider(target.id)
                deletingProvider = null
            },
            onDismiss = { deletingProvider = null }
        )
    }
}

@Composable
private fun AddBackupKeyDialog(
    providerName: String,
    defaultLabel: String,
    onDismiss: () -> Unit,
    onSave: (label: String, rawKey: String) -> Unit
) {
    val colors = FlightDeckTheme.colors
    var label by remember { mutableStateOf(defaultLabel) }
    var rawKey by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = FallbackSheetShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Add backup key",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "If the primary key for $providerName hits a rate limit, CodePilot rotates to this key automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (e.g. Work key)") },
                    singleLine = true,
                    shape = FallbackControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = rawKey,
                    onValueChange = { rawKey = it },
                    label = { Text("API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    shape = FallbackControlShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("backup_api_key_input")
                )
            }
        },
        confirmButton = {
            PrimaryButton(
                text = "Add key",
                enabled = rawKey.trim().length >= 6,
                onClick = { onSave(label.trim().ifBlank { defaultLabel }, rawKey.trim()) },
                modifier = Modifier.testTag("confirm_add_backup_key_btn")
            )
        },
        dismissButton = { SecondaryButton(text = "Cancel", onClick = onDismiss) }
    )
}

@Composable
private fun AddFallbackProviderDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, type: ProviderType, baseUrl: String, modelId: String, apiKey: String?) -> Unit
) {
    val colors = FlightDeckTheme.colors
    var selectedType by remember { mutableStateOf(ProviderType.GEMINI) }
    var name by remember { mutableStateOf(ProviderType.GEMINI.displayName) }
    var baseUrl by remember { mutableStateOf(ProviderType.GEMINI.defaultBaseUrl) }
    var modelId by remember { mutableStateOf(ProviderType.GEMINI.defaultModel) }
    var apiKey by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = FallbackSheetShape,
        containerColor = colors.panel,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Add fallback provider",
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "If your primary provider fails or hits a rate limit, CodePilot falls back to this model in the same turn.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )

                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = FallbackControlShape,
                        color = colors.panelAlt,
                        border = BorderStroke(1.dp, colors.hairline),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(FallbackControlShape)
                            .clickable { menuOpen = true }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = selectedType.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = "Select provider type",
                                tint = colors.textMuted
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                        containerColor = colors.panelAlt
                    ) {
                        ProviderType.entries.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(type.displayName, color = colors.textPrimary) },
                                trailingIcon = {
                                    if (type == selectedType) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = colors.amber,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                },
                                onClick = {
                                    selectedType = type
                                    name = type.displayName
                                    baseUrl = type.defaultBaseUrl
                                    modelId = type.defaultModel
                                    menuOpen = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Label") },
                    singleLine = true,
                    shape = FallbackControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = FallbackControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = FallbackControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
                if (selectedType.requiresApiKey) {
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = FallbackControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            PrimaryButton(
                text = "Add",
                enabled = baseUrl.isNotBlank() && modelId.isNotBlank(),
                onClick = {
                    onAdd(
                        name.trim().ifBlank { selectedType.displayName },
                        selectedType,
                        baseUrl.trim(),
                        modelId.trim(),
                        apiKey.trim().takeIf { it.isNotEmpty() }
                    )
                }
            )
        },
        dismissButton = { SecondaryButton(text = "Cancel", onClick = onDismiss) }
    )
}
