package com.example.agent

import com.example.data.local.McpServerEntity
import java.util.UUID

enum class McpAuthHint(val label: String) {
    OAUTH("OAuth 2.0"),
    BEARER_TOKEN("Bearer Token")
}

data class OfficialMcpCatalogEntry(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val authHint: McpAuthHint,
    val description: String,
    val suggestedHeaderName: String = "Authorization",
    val docsUrl: String = ""
) {
    fun toMcpServerEntity(entityId: String = UUID.randomUUID().toString()): McpServerEntity =
        McpServerEntity(
            id = entityId,
            name = name,
            transport = "STREAMABLE_HTTP",
            endpointOrCommand = endpointUrl,
            authHeaderName = suggestedHeaderName,
            status = "DISCONNECTED",
            isEnabled = true
        )
}

/**
 * Curated catalog of official remote Streamable HTTP MCP servers with
 * pre-filled endpoint URLs and authentication hints for 1-tap setup.
 */
object OfficialMcpCatalog {
    val entries: List<OfficialMcpCatalogEntry> = listOf(
        OfficialMcpCatalogEntry(
            id = "github",
            name = "GitHub",
            endpointUrl = "https://api.githubcopilot.com/mcp/",
            authHint = McpAuthHint.BEARER_TOKEN,
            description = "Repositories, pull requests, issues, code search, and workflow runs.",
            docsUrl = "https://github.com/github/github-mcp-server"
        ),
        OfficialMcpCatalogEntry(
            id = "supabase",
            name = "Supabase",
            endpointUrl = "https://mcp.supabase.com/mcp",
            authHint = McpAuthHint.OAUTH,
            description = "Inspect Postgres schemas, run SQL queries, and manage Edge Functions.",
            docsUrl = "https://supabase.com/docs/guides/getting-started/mcp"
        ),
        OfficialMcpCatalogEntry(
            id = "vercel",
            name = "Vercel",
            endpointUrl = "https://mcp.vercel.com",
            authHint = McpAuthHint.OAUTH,
            description = "Search docs, inspect deployments, check build logs, and manage projects.",
            docsUrl = "https://vercel.com/docs/mcp/vercel-mcp"
        ),
        OfficialMcpCatalogEntry(
            id = "notion",
            name = "Notion",
            endpointUrl = "https://mcp.notion.com/mcp",
            authHint = McpAuthHint.OAUTH,
            description = "Search, read, and update workspace pages, specs, and databases.",
            docsUrl = "https://developers.notion.com/docs/mcp"
        ),
        OfficialMcpCatalogEntry(
            id = "figma",
            name = "Figma",
            endpointUrl = "https://mcp.figma.com/mcp",
            authHint = McpAuthHint.OAUTH,
            description = "Extract design tokens, frames, layout specs, and assets straight into code.",
            docsUrl = "https://developers.figma.com/docs/figma-mcp-server/"
        ),
        OfficialMcpCatalogEntry(
            id = "stripe",
            name = "Stripe",
            endpointUrl = "https://mcp.stripe.com",
            authHint = McpAuthHint.BEARER_TOKEN,
            description = "Query customers, products, prices, invoices, and Stripe documentation.",
            docsUrl = "https://docs.stripe.com/mcp"
        ),
        OfficialMcpCatalogEntry(
            id = "context7",
            name = "Context7",
            endpointUrl = "https://mcp.context7.com/mcp",
            authHint = McpAuthHint.BEARER_TOKEN,
            description = "Up-to-date, version-specific documentation snippets for popular libraries.",
            docsUrl = "https://context7.com"
        )
    )
}
