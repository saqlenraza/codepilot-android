package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.agent.McpOAuthManager
import com.example.agent.OfficialMcpCatalog
import com.example.data.local.McpServerEntity
import com.example.data.local.SkillEntity
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.DestructiveButton
import com.example.ui.components.EmptyState
import com.example.ui.components.ErrorBanner
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.Toggle
import com.example.ui.components.flightDeckContentTransform
import com.example.ui.components.rememberReducedMotion
import com.example.ui.icons.AppIcons
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle
import org.json.JSONArray
import java.util.UUID

private val ToolsControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val ToolsSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@Composable
fun AgentsScreen(
    mcpServers: List<McpServerEntity>,
    skills: List<SkillEntity>,
    vaultVersion: Int = 0,
    hasMcpOAuthToken: (String) -> Boolean = { false },
    hasMcpStaticToken: (McpServerEntity) -> Boolean = { false },
    skillCompanionCount: (SkillEntity) -> Int = { 0 },
    onSaveMcpServer: (McpServerEntity, String?, Boolean) -> Unit,
    onTestMcpServer: (McpServerEntity) -> Unit,
    onAuthorizeMcpServer: (McpServerEntity, String?, String?) -> Unit = { _, _, _ -> },
    onDisconnectMcpAuth: (McpServerEntity) -> Unit = {},
    onToggleMcpServer: (McpServerEntity, Boolean) -> Unit,
    onDeleteMcpServer: (McpServerEntity) -> Unit,
    onSaveSkill: (String?, String, String, String?) -> Unit,
    onImportSkillLocal: () -> Unit,
    onImportSkillGitHub: (String, String, String?) -> Unit,
    onRefreshSkillFiles: (SkillEntity) -> Unit = {},
    onToggleSkill: (String, Boolean) -> Unit,
    onDeleteSkill: (String) -> Unit
) {
    val colors = FlightDeckTheme.colors
    val reducedMotion = rememberReducedMotion()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("MCP", "Skills")

    var editingMcp by remember { mutableStateOf<McpServerEntity?>(null) }
    var deletingMcp by remember { mutableStateOf<McpServerEntity?>(null) }
    var editingSkill by remember { mutableStateOf<SkillEntity?>(null) }
    var deletingSkill by remember { mutableStateOf<SkillEntity?>(null) }
    var showGitHubSkillDialog by remember { mutableStateOf(false) }
    var showMcpDirectory by remember { mutableStateOf(mcpServers.isEmpty()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Screen Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 8.dp)
        ) {
            Text(
                text = "Tools",
                style = MaterialTheme.typography.headlineLarge,
                color = colors.textPrimary
            )
            Text(
                text = "Connect MCP servers and reusable skills for Chat.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted
            )
        }

        // Flight Deck TabRow
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = colors.panel,
            contentColor = colors.amber,
            indicator = { tabPositions ->
                if (selectedTab < tabPositions.size) {
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                        height = 2.dp,
                        color = colors.amber
                    )
                }
            },
            divider = { HorizontalDivider(color = colors.hairline, thickness = 1.dp) }
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = selectedTab == idx
                Tab(
                    selected = selected,
                    onClick = { selectedTab = idx },
                    modifier = Modifier.testTag("tools_tab_${label.lowercase()}"),
                    text = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) colors.amber else colors.textMuted
                        )
                    }
                )
            }
        }

        AnimatedContent(
            targetState = selectedTab,
            transitionSpec = { flightDeckContentTransform(reducedMotion) },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            label = "tools_tab_body"
        ) { tabIdx ->
            when (tabIdx) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                PrimaryButton(
                                    text = "Add custom MCP",
                                    icon = Icons.Filled.Add,
                                    onClick = {
                                        editingMcp = McpServerEntity(
                                            id = UUID.randomUUID().toString(),
                                            name = "",
                                            transport = "STREAMABLE_HTTP",
                                            endpointOrCommand = "https://"
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("add_mcp_server_btn")
                                )
                                SecondaryButton(
                                    text = if (showMcpDirectory) "Hide directory" else "Directory",
                                    icon = AppIcons.Hub,
                                    onClick = { showMcpDirectory = !showMcpDirectory },
                                    modifier = Modifier.testTag("toggle_mcp_directory_btn")
                                )
                            }
                        }
                        if (showMcpDirectory) {
                            item {
                                Panel(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(14.dp)
                                ) {
                                    Text(
                                        text = "Official MCP Directory",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = "Tap Connect to pre-fill official remote MCP servers.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textMuted
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OfficialMcpCatalog.entries.forEach { entry ->
                                            val alreadyAdded = mcpServers.any {
                                                it.endpointOrCommand.trimEnd('/').equals(
                                                    entry.endpointUrl.trimEnd('/'),
                                                    ignoreCase = true
                                                )
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        Text(
                                                            text = entry.name,
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = colors.textPrimary,
                                                            maxLines = 1
                                                        )
                                                        Chip(
                                                            label = entry.authHint.label,
                                                            variant = ChipVariant.Neutral
                                                        )
                                                    }
                                                    Text(
                                                        text = entry.description,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = colors.textMuted,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                SecondaryButton(
                                                    text = if (alreadyAdded) "Added" else "Connect",
                                                    enabled = !alreadyAdded,
                                                    onClick = {
                                                        editingMcp = entry.toMcpServerEntity()
                                                    },
                                                    modifier = Modifier.testTag("mcp_catalog_connect_${entry.id}")
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (mcpServers.isEmpty()) {
                            item {
                                EmptyState(
                                    icon = AppIcons.Hub,
                                    title = "No MCP servers yet",
                                    description = "Pick a server from the Official MCP Directory above or add a custom URL."
                                )
                            }
                        } else {
                            items(mcpServers, key = { it.id }) { server ->
                                val toolCount = runCatching { JSONArray(server.discoveredToolsJson).length() }.getOrDefault(0)
                                val isOAuthConnected = remember(server.id, vaultVersion) { hasMcpOAuthToken(server.id) }
                                val isTokenSaved = remember(server.id, server.authKeyAlias, vaultVersion) { hasMcpStaticToken(server) }
                                val needsAuth = server.transport == "STREAMABLE_HTTP" && (
                                    server.status == "AUTH_REQUIRED" ||
                                        server.lastError?.contains("401", ignoreCase = true) == true ||
                                        server.lastError?.contains("auth", ignoreCase = true) == true ||
                                        server.lastError?.contains("unauthorized", ignoreCase = true) == true
                                    )
                                val (statusLabel, statusVariant) = when (server.status) {
                                    "CONNECTED" -> "Connected" to ChipVariant.Success
                                    "AUTH_REQUIRED" -> "Sign in required" to ChipVariant.Caution
                                    "ERROR" -> "Error" to ChipVariant.Error
                                    else -> "Disconnected" to ChipVariant.Neutral
                                }

                                Panel(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = server.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = server.endpointOrCommand,
                                                style = MonoMetaTextStyle,
                                                color = colors.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Toggle(
                                            checked = server.isEnabled,
                                            onCheckedChange = { onToggleMcpServer(server, it) }
                                        )
                                    }

                                    Spacer(Modifier.height(10.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Chip(
                                            label = statusLabel,
                                            variant = statusVariant,
                                            showDot = server.status == "CONNECTED" || server.status == "AUTH_REQUIRED"
                                        )
                                        Chip(
                                            label = if (toolCount == 1) "1 tool" else "$toolCount tools",
                                            variant = ChipVariant.Neutral
                                        )
                                        if (isOAuthConnected) {
                                            Chip(label = "OAuth", variant = ChipVariant.Success)
                                        } else if (isTokenSaved) {
                                            Chip(label = "Token", variant = ChipVariant.Neutral)
                                        }
                                    }

                                    Spacer(Modifier.height(6.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconAction(
                                            icon = AppIcons.Sync,
                                            tooltip = "Connect and discover tools",
                                            onClick = { onTestMcpServer(server) }
                                        )
                                        IconAction(
                                            icon = Icons.Filled.Edit,
                                            tooltip = "Edit server",
                                            onClick = { editingMcp = server }
                                        )
                                        IconAction(
                                            icon = AppIcons.DeleteOutline,
                                            tooltip = "Delete server",
                                            destructive = true,
                                            onClick = { deletingMcp = server }
                                        )
                                    }

                                    if (needsAuth) {
                                        Spacer(Modifier.height(8.dp))
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            PrimaryButton(
                                                text = "Sign in",
                                                icon = AppIcons.LockOpen,
                                                onClick = { onAuthorizeMcpServer(server, null, null) },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("mcp_authorize_btn_${server.id}")
                                            )
                                            SecondaryButton(
                                                text = "Token",
                                                icon = AppIcons.Key,
                                                onClick = { editingMcp = server }
                                            )
                                        }
                                    }

                                    if (!server.lastError.isNullOrBlank()) {
                                        Spacer(Modifier.height(10.dp))
                                        ErrorBanner(
                                            message = server.lastError,
                                            fixHint = if (needsAuth) {
                                                "Tap Sign in or add a Bearer token to authorize this server."
                                            } else {
                                                "Check the server URL or tap Sync to retry."
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryButton(
                                    text = "New skill",
                                    icon = Icons.Filled.Add,
                                    onClick = {
                                        editingSkill = SkillEntity(
                                            id = "",
                                            name = "",
                                            description = "",
                                            scope = "GLOBAL",
                                            markdownContent = "---\nname: Custom skill\ndescription: Short purpose\n---\n# Rules\n- Be concise.\n"
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("create_skill_btn")
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    SecondaryButton(
                                        text = "Import file",
                                        icon = AppIcons.UploadFile,
                                        onClick = onImportSkillLocal,
                                        modifier = Modifier.weight(1f)
                                    )
                                    SecondaryButton(
                                        text = "Import URL",
                                        icon = AppIcons.CloudDownload,
                                        onClick = { showGitHubSkillDialog = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("import_github_skill_btn")
                                    )
                                }
                            }
                        }

                        if (skills.isEmpty()) {
                            item {
                                EmptyState(
                                    icon = AppIcons.Bolt,
                                    title = "No skills yet",
                                    description = "Create a custom SKILL.md or import one from a file or GitHub URL, then type / in Chat."
                                )
                            }
                        } else {
                            items(skills, key = { it.id }) { skill ->
                                val refCount = remember(skill.id, vaultVersion) { skillCompanionCount(skill) }
                                val isRemoteGitHub = skill.sourceLabel.startsWith("https://", ignoreCase = true)

                                Panel(
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = skill.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (refCount > 0) {
                                                    Chip(
                                                        label = if (refCount == 1) "1 ref" else "$refCount refs",
                                                        variant = ChipVariant.Neutral
                                                    )
                                                }
                                            }
                                            if (skill.description.isNotBlank()) {
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    text = skill.description,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.textMuted,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Toggle(
                                            checked = skill.isEnabled,
                                            onCheckedChange = { onToggleSkill(skill.id, it) }
                                        )
                                    }

                                    Spacer(Modifier.height(4.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (isRemoteGitHub) {
                                            IconAction(
                                                icon = AppIcons.Sync,
                                                tooltip = "Sync reference files",
                                                onClick = { onRefreshSkillFiles(skill) }
                                            )
                                        }
                                        IconAction(
                                            icon = Icons.Filled.Edit,
                                            tooltip = "Edit skill",
                                            onClick = { editingSkill = skill }
                                        )
                                        IconAction(
                                            icon = AppIcons.DeleteOutline,
                                            tooltip = "Delete skill",
                                            destructive = true,
                                            onClick = { deletingSkill = skill }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deletingMcp?.let { server ->
        ConfirmDialog(
            title = "Delete '${server.name}'?",
            message = "Removes this MCP server and any saved authorization tokens from CodePilot.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                onDeleteMcpServer(server)
                deletingMcp = null
            },
            onDismiss = { deletingMcp = null }
        )
    }

    deletingSkill?.let { skill ->
        ConfirmDialog(
            title = "Delete '${skill.name}'?",
            message = "Removes this skill from your local library.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                onDeleteSkill(skill.id)
                deletingSkill = null
            },
            onDismiss = { deletingSkill = null }
        )
    }

    editingMcp?.let { target ->
        val existingOAuth = remember(target.id, vaultVersion) { hasMcpOAuthToken(target.id) }
        val existingStatic = remember(target.id, target.authKeyAlias, vaultVersion) { hasMcpStaticToken(target) }

        var name by remember(target.id) { mutableStateOf(target.name) }
        var transport by remember(target.id) { mutableStateOf(target.transport) }
        var endpoint by remember(target.id) {
            mutableStateOf(
                if (target.transport == "STREAMABLE_HTTP") {
                    McpOAuthManager.sanitizeEndpointUrl(target.endpointOrCommand).ifBlank { target.endpointOrCommand }
                } else {
                    target.endpointOrCommand
                }
            )
        }
        var authMode by remember(target.id) {
            mutableStateOf(if (existingStatic && !existingOAuth) "TOKEN" else "OAUTH")
        }
        var authHeader by remember(target.id) { mutableStateOf(target.authHeaderName.ifBlank { "Authorization" }) }
        var authToken by remember(target.id) { mutableStateOf("") }
        var customClientId by remember(target.id) { mutableStateOf("") }
        var customScope by remember(target.id) { mutableStateOf("") }

        val cleanedPreviewUrl = remember(endpoint, transport) {
            if (transport == "STREAMABLE_HTTP") McpOAuthManager.sanitizeEndpointUrl(endpoint) else endpoint.trim()
        }

        AlertDialog(
            onDismissRequest = { editingMcp = null },
            shape = ToolsSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("MCP server", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Name (e.g. Canva)") },
                        singleLine = true,
                        shape = ToolsControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip(
                            label = "HTTP (Recommended)",
                            variant = if (transport == "STREAMABLE_HTTP") ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = { transport = "STREAMABLE_HTTP" }
                        )
                        Chip(
                            label = "Stdio (Local)",
                            variant = if (transport == "STDIO") ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = { transport = "STDIO" }
                        )
                    }
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text(if (transport == "STDIO") "Local binary command" else "Server URL") },
                        placeholder = {
                            Text(if (transport == "STDIO") "/data/local/tmp/mcp-server" else "https://mcp.canva.com/mcp")
                        },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = ToolsControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (transport == "STDIO") {
                        Text(
                            text = "Android restricts desktop npx/uvx binaries. Use HTTP (OAuth 2.1 or API token) for remote MCP servers.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.caution
                        )
                    }
                    if (transport == "STREAMABLE_HTTP" && cleanedPreviewUrl != endpoint.trim() && cleanedPreviewUrl.startsWith("http")) {
                        Text(
                            text = "Connects to: $cleanedPreviewUrl",
                            style = MonoMetaTextStyle,
                            color = colors.amber
                        )
                    }

                    if (transport == "STREAMABLE_HTTP") {
                        Text(
                            text = "Authorization",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textMuted
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Chip(
                                label = "OAuth 2.1",
                                variant = if (authMode == "OAUTH") ChipVariant.Selected else ChipVariant.Neutral,
                                onClick = { authMode = "OAUTH" }
                            )
                            Chip(
                                label = "API key / token",
                                variant = if (authMode == "TOKEN") ChipVariant.Selected else ChipVariant.Neutral,
                                onClick = { authMode = "TOKEN" }
                            )
                        }

                        if (authMode == "OAUTH") {
                            Text(
                                text = if (existingOAuth) {
                                    "OAuth token is encrypted in Android Keystore and refreshes automatically."
                                } else {
                                    "Uses RFC 8252 loopback OAuth 2.1 (${McpOAuthManager.DEFAULT_LOOPBACK_REDIRECT_URI})."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (existingOAuth) colors.success else colors.textMuted
                            )
                            OutlinedTextField(
                                value = customClientId,
                                onValueChange = { customClientId = it },
                                label = { Text("Client ID (optional)") },
                                placeholder = { Text("Leave blank for auto-registration") },
                                textStyle = MonoMetaTextStyle,
                                singleLine = true,
                                shape = ToolsControlShape,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = customScope,
                                onValueChange = { customScope = it },
                                label = { Text("Scopes (optional)") },
                                textStyle = MonoMetaTextStyle,
                                singleLine = true,
                                shape = ToolsControlShape,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                SecondaryButton(
                                    text = if (existingOAuth) "Re-authorize" else "Save & sign in",
                                    icon = AppIcons.LockOpen,
                                    enabled = name.isNotBlank() && cleanedPreviewUrl.startsWith("http"),
                                    onClick = {
                                        if (name.isNotBlank() && cleanedPreviewUrl.startsWith("http")) {
                                            val updated = target.copy(
                                                name = name.trim(),
                                                transport = transport,
                                                endpointOrCommand = cleanedPreviewUrl,
                                                authHeaderName = "Authorization"
                                            )
                                            onAuthorizeMcpServer(
                                                updated,
                                                customClientId.trim().takeIf { it.isNotEmpty() },
                                                customScope.trim().takeIf { it.isNotEmpty() }
                                            )
                                            editingMcp = null
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                if (existingOAuth) {
                                    DestructiveButton(
                                        text = "Sign out",
                                        filled = false,
                                        onClick = {
                                            onDisconnectMcpAuth(target)
                                            editingMcp = null
                                        }
                                    )
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = authHeader,
                                onValueChange = { authHeader = it },
                                label = { Text("Auth header") },
                                textStyle = MonoMetaTextStyle,
                                singleLine = true,
                                shape = ToolsControlShape,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = authToken,
                                onValueChange = { authToken = it },
                                label = { Text(if (existingStatic) "Replace saved token (optional)" else "Bearer token or API key") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                shape = ToolsControlShape,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (existingStatic) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Token encrypted in Keystore",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.success
                                    )
                                    DestructiveButton(
                                        text = "Clear",
                                        filled = false,
                                        onClick = {
                                            onDisconnectMcpAuth(target)
                                            editingMcp = null
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Save",
                    enabled = name.isNotBlank() && cleanedPreviewUrl.isNotBlank(),
                    onClick = {
                        if (name.isNotBlank() && cleanedPreviewUrl.isNotBlank()) {
                            onSaveMcpServer(
                                target.copy(
                                    name = name.trim(),
                                    transport = transport,
                                    endpointOrCommand = cleanedPreviewUrl,
                                    authHeaderName = authHeader.trim().ifBlank { "Authorization" }
                                ),
                                authToken.takeIf { it.isNotBlank() },
                                false
                            )
                            editingMcp = null
                        }
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { editingMcp = null }) }
        )
    }

    editingSkill?.let { target ->
        var markdown by remember(target.id) { mutableStateOf(target.markdownContent) }
        AlertDialog(
            onDismissRequest = { editingSkill = null },
            shape = ToolsSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("Edit SKILL.md", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                OutlinedTextField(
                    value = markdown,
                    onValueChange = { markdown = it },
                    textStyle = CodeTextStyle,
                    minLines = 7,
                    shape = ToolsControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Save",
                    enabled = markdown.isNotBlank(),
                    onClick = {
                        onSaveSkill(target.id.ifBlank { null }, markdown, "GLOBAL", null)
                        editingSkill = null
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { editingSkill = null }) }
        )
    }

    if (showGitHubSkillDialog) {
        var url by remember { mutableStateOf("https://github.com/") }
        AlertDialog(
            onDismissRequest = { showGitHubSkillDialog = false },
            shape = ToolsSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("Import skill from URL", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste a GitHub repo (owner/repo), folder URL, skills.sh link, raw SKILL.md URL, or npx skills add command.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Repository URL or command") },
                        placeholder = { Text("owner/repo or https://github.com/...") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = ToolsControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Import",
                    enabled = url.isNotBlank(),
                    onClick = {
                        onImportSkillGitHub(url, "GLOBAL", null)
                        showGitHubSkillDialog = false
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showGitHubSkillDialog = false }) }
        )
    }
}
