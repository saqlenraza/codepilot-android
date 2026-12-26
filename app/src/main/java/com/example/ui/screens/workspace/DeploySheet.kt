package com.example.ui.screens.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.runtime.DeployProvider
import com.example.runtime.DeployResult
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.icons.AppIcons
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

@Composable
fun DeploySheetContent(
    projectName: String,
    isDeploying: Boolean,
    progressText: String,
    lastResult: DeployResult?,
    lastError: String?,
    hasToken: (DeployProvider) -> Boolean,
    onSaveToken: (DeployProvider, String) -> Unit,
    onDeploy: (provider: DeployProvider, siteName: String, ownerRepo: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val controlShape = RoundedCornerShape(FlightDeckRadii.Control)

    var selectedProvider by remember { mutableStateOf(DeployProvider.GITHUB_PAGES) }
    var siteName by remember(projectName) { mutableStateOf(projectName) }
    var ownerRepo by remember { mutableStateOf("") }
    var tokenInput by remember(selectedProvider) { mutableStateOf("") }
    val tokenSaved = remember(selectedProvider, lastError, isDeploying) { hasToken(selectedProvider) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Deploy \"$projectName\"",
            style = MaterialTheme.typography.headlineSmall,
            color = colors.textPrimary
        )
        Text(
            text = "Publish static builds straight from your device using encrypted Keystore tokens.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DeployProvider.entries.forEach { provider ->
                val selected = selectedProvider == provider
                Surface(
                    onClick = { selectedProvider = provider },
                    shape = controlShape,
                    color = if (selected) colors.amberTint else colors.panelAlt,
                    border = BorderStroke(1.dp, if (selected) colors.amber else colors.hairline),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("deploy_provider_${provider.id}")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = provider.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) colors.onAmberTint else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Panel(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(14.dp)
        ) {
            if (selectedProvider == DeployProvider.GITHUB_PAGES) {
                OutlinedTextField(
                    value = ownerRepo,
                    onValueChange = { ownerRepo = it },
                    label = { Text("GitHub repository (owner/repo)") },
                    placeholder = { Text("username/my-site", style = MonoMetaTextStyle) },
                    singleLine = true,
                    shape = controlShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.amber,
                        unfocusedBorderColor = colors.hairline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("deploy_github_repo_input")
                )
            } else {
                OutlinedTextField(
                    value = siteName,
                    onValueChange = { siteName = it },
                    label = { Text("Site name") },
                    singleLine = true,
                    shape = controlShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.amber,
                        unfocusedBorderColor = colors.hairline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("deploy_site_name_input")
                )
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (tokenSaved) "Token saved in Keystore" else "Personal access token",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (tokenSaved) colors.success else colors.textMuted
                )
                Text(
                    text = "Create token",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.amber,
                    modifier = Modifier
                        .clip(controlShape)
                        .clickable { runCatching { uriHandler.openUri(selectedProvider.tokenHelpUrl) } }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }

            Spacer(Modifier.height(4.dp))

            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text(if (tokenSaved) "Replace token (optional)" else selectedProvider.tokenHint) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = controlShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.amber,
                    unfocusedBorderColor = colors.hairline
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("deploy_token_input")
            )
        }

        if (isDeploying) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(controlShape)
                    .background(colors.amberTint)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.amber
                )
                Text(
                    text = progressText.ifBlank { "Deploying..." },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onAmberTint
                )
            }
        }

        if (!lastError.isNullOrBlank()) {
            Surface(
                shape = controlShape,
                color = colors.errorTint,
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = lastError,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (lastResult != null) {
            Surface(
                shape = controlShape,
                color = colors.success.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.success.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("deploy_result_card")
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "Deployed",
                            tint = colors.success,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = lastResult.message,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.success
                        )
                    }
                    Text(
                        text = lastResult.liveUrl,
                        style = MonoMetaTextStyle,
                        color = colors.textPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { runCatching { uriHandler.openUri(lastResult.liveUrl) } }
                            .padding(vertical = 4.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(
                            text = "Copy URL",
                            icon = AppIcons.ContentCopy,
                            onClick = { clipboard.setText(AnnotatedString(lastResult.liveUrl)) },
                            modifier = Modifier.weight(1f)
                        )
                        PrimaryButton(
                            text = "Open live",
                            icon = AppIcons.Public,
                            onClick = { runCatching { uriHandler.openUri(lastResult.liveUrl) } },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SecondaryButton(
                text = "Close",
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            )
            val canDeploy = !isDeploying &&
                (tokenSaved || tokenInput.trim().isNotEmpty()) &&
                (selectedProvider != DeployProvider.GITHUB_PAGES || ownerRepo.contains('/'))
            PrimaryButton(
                text = if (isDeploying) "Deploying..." else "Deploy now",
                icon = AppIcons.CloudUpload,
                enabled = canDeploy,
                onClick = {
                    val rawToken = tokenInput.trim()
                    if (rawToken.isNotEmpty()) {
                        onSaveToken(selectedProvider, rawToken)
                        tokenInput = ""
                    }
                    onDeploy(selectedProvider, siteName.trim(), ownerRepo.trim())
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("deploy_submit_btn")
            )
        }
    }
}
