package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.ProviderType
import com.example.filesystem.ProjectTemplate
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.icons.AppIcons
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

data class QuickStartProviderOption(
    val type: ProviderType,
    val shortTitle: String,
    val badge: String,
    val keyUrl: String,
    val keyHint: String
)

object OnboardingProviders {
    val options: List<QuickStartProviderOption> = listOf(
        QuickStartProviderOption(
            type = ProviderType.GEMINI,
            shortTitle = "Gemini",
            badge = "Free Tier",
            keyUrl = "https://aistudio.google.com/apikey",
            keyHint = "AIza..."
        ),
        QuickStartProviderOption(
            type = ProviderType.OPENROUTER,
            shortTitle = "OpenRouter",
            badge = "Multi-model",
            keyUrl = "https://openrouter.ai/keys",
            keyHint = "sk-or-..."
        ),
        QuickStartProviderOption(
            type = ProviderType.ANTHROPIC,
            shortTitle = "Anthropic",
            badge = "Claude",
            keyUrl = "https://console.anthropic.com/settings/keys",
            keyHint = "sk-ant-..."
        ),
        QuickStartProviderOption(
            type = ProviderType.OPENAI,
            shortTitle = "OpenAI",
            badge = "GPT",
            keyUrl = "https://platform.openai.com/api-keys",
            keyHint = "sk-..."
        ),
        QuickStartProviderOption(
            type = ProviderType.OLLAMA,
            shortTitle = "Local / Colab",
            badge = "No key needed",
            keyUrl = "https://ollama.com/download",
            keyHint = "http://127.0.0.1:11434"
        )
    )
}

@Composable
fun OnboardingQuickStartContent(
    isTestingConnection: Boolean,
    connectionTestMessage: String?,
    connectionTestSucceeded: Boolean?,
    onValidateProvider: (ProviderType, String, String, String?) -> Unit,
    onSaveProvider: (ProviderType, String, String, String?) -> Unit,
    onTrySampleProject: (ProjectTemplate) -> Unit,
    onSkip: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val uriHandler = LocalUriHandler.current
    val controlShape = RoundedCornerShape(FlightDeckRadii.Control)

    var selectedOption by remember { mutableStateOf(OnboardingProviders.options.first()) }
    var apiKey by remember(selectedOption.type) { mutableStateOf("") }
    var baseUrl by remember(selectedOption.type) { mutableStateOf(selectedOption.type.defaultBaseUrl) }
    var showKey by remember { mutableStateOf(false) }

    val canSave = if (selectedOption.type.requiresApiKey) {
        apiKey.trim().length >= 8
    } else {
        baseUrl.trim().startsWith("http://") || baseUrl.trim().startsWith("https://")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Launch in 60 seconds",
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.textPrimary
                )
                Text(
                    text = "Connect a model key or try an interactive sample project right away.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
            }
            IconButton(
                onClick = onSkip,
                modifier = Modifier.testTag("onboarding_skip_icon_btn")
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Skip onboarding",
                    tint = colors.textMuted
                )
            }
        }

        // Quick-start provider chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OnboardingProviders.options.forEach { opt ->
                val isSelected = selectedOption.type == opt.type
                Surface(
                    onClick = { selectedOption = opt },
                    shape = controlShape,
                    color = if (isSelected) colors.amberTint else colors.panelAlt,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isSelected) colors.amber else colors.hairline
                    ),
                    tonalElevation = 0.dp,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("onboarding_provider_${opt.type.id.lowercase()}")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = opt.shortTitle,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) colors.onAmberTint else colors.textPrimary,
                            maxLines = 1
                        )
                        Text(
                            text = opt.badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) colors.amber else colors.textMuted,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Selected provider credential panel
        Panel(
            modifier = Modifier.fillMaxWidth(),
            borderColor = colors.hairline,
            contentPadding = PaddingValues(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = selectedOption.type.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    onClick = {
                        runCatching { uriHandler.openUri(selectedOption.keyUrl) }
                    },
                    shape = RoundedCornerShape(999.dp),
                    color = colors.amberTint,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("onboarding_get_key_btn")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Key,
                            contentDescription = null,
                            tint = colors.amber,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (selectedOption.type.requiresApiKey) "Get key" else "Setup guide",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.amber
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (selectedOption.type.requiresApiKey) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API key") },
                    placeholder = { Text(selectedOption.keyHint, style = MonoMetaTextStyle) },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) AppIcons.VisibilityOff else AppIcons.Visibility,
                                contentDescription = if (showKey) "Hide key" else "Show key",
                                tint = colors.textMuted
                            )
                        }
                    },
                    shape = controlShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.amber,
                        unfocusedBorderColor = colors.hairline,
                        focusedContainerColor = colors.panelAlt,
                        unfocusedContainerColor = colors.panelAlt
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_api_key_input")
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Encrypted on-device in Android Keystore (AES-256-GCM).",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            } else {
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Server Base URL") },
                    placeholder = { Text(selectedOption.keyHint, style = MonoMetaTextStyle) },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = controlShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.amber,
                        unfocusedBorderColor = colors.hairline,
                        focusedContainerColor = colors.panelAlt,
                        unfocusedContainerColor = colors.panelAlt
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_base_url_input")
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Works with local Ollama, LM Studio, or Google Colab tunnel URLs.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }

            if (!connectionTestMessage.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                val tint = when (connectionTestSucceeded) {
                    true -> colors.success
                    false -> colors.error
                    null -> colors.textMuted
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(controlShape)
                        .background(tint.copy(alpha = 0.12f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (connectionTestSucceeded == true) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Connected",
                            tint = tint,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(tint)
                        )
                    }
                    Text(
                        text = connectionTestMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = tint,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SecondaryButton(
                    text = if (isTestingConnection) "Testing..." else "Test key",
                    enabled = canSave && !isTestingConnection,
                    onClick = {
                        onValidateProvider(
                            selectedOption.type,
                            baseUrl.trim(),
                            selectedOption.type.defaultModel,
                            apiKey.trim().takeIf { it.isNotEmpty() }
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("onboarding_test_key_btn")
                )
                PrimaryButton(
                    text = "Save & start",
                    enabled = canSave && !isTestingConnection,
                    onClick = {
                        onSaveProvider(
                            selectedOption.type,
                            baseUrl.trim(),
                            selectedOption.type.defaultModel,
                            apiKey.trim().takeIf { it.isNotEmpty() }
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("onboarding_save_key_btn")
                )
            }
            if (isTestingConnection) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.amber
                    )
                    Text(
                        text = "Verifying endpoint and credentials...",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
            }
        }

        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // Interactive Sample Project CTA
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Or try an interactive sample project",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary
                )
                Chip(label = "Instant", variant = ChipVariant.Selected)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { onTrySampleProject(ProjectTemplate.WEB_STARTER) },
                    shape = controlShape,
                    color = colors.panelAlt,
                    border = BorderStroke(1.dp, colors.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 64.dp)
                        .testTag("onboarding_sample_web_btn")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "Web App",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "HTML / CSS / JS + Live Preview",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            maxLines = 2
                        )
                    }
                }
                Surface(
                    onClick = { onTrySampleProject(ProjectTemplate.PYTHON_APP) },
                    shape = controlShape,
                    color = colors.panelAlt,
                    border = BorderStroke(1.dp, colors.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 64.dp)
                        .testTag("onboarding_sample_python_btn")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "Python 3.11",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Script + unit tests on-device",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            maxLines = 2
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Skip for now",
                style = MaterialTheme.typography.labelLarge,
                color = colors.textMuted,
                modifier = Modifier
                    .clip(controlShape)
                    .clickable(onClick = onSkip)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("onboarding_skip_btn")
            )
        }
    }
}
