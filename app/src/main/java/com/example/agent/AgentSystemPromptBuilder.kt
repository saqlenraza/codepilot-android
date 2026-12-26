package com.example.agent

import com.example.ai.LlmMessage
import java.util.Locale

/**
 * Extracted prompt classification, compact system prompt generation, and continuation-nudge
 * helpers for [CodingAgentEngine]. Keeping these pure functions standalone ensures fast
 * JVM testing and avoids duplicating prompt logic inside the orchestrator loop.
 */
object AgentSystemPromptBuilder {

    fun buildLightweightChatSystemPrompt(projectName: String): String =
        "You are CodePilot, a helpful software engineering assistant in the CodePilot Android app (workspace: $projectName). " +
            "Reply directly, clearly, and concisely in clean Markdown. If the user later asks to build, inspect, or edit files, you have workspace tools ready."

    fun buildCompactSystemPrompt(projectName: String): String =
        "You are CodePilot, a coding agent working on workspace '$projectName'. " +
            "Use tools (`list_files`, `read_file`, `write_file`, `patch_file`, `grep_files`, `run_command`) to read and write real project files with relative paths (no leading `/` or `..`). " +
            "Never paste placeholders (`// TODO`); write complete, working code and respond concisely in clean Markdown."

    fun stripVolatileWorkspaceContextFromMessages(messages: MutableList<LlmMessage>) {
        val regex = Regex("""\s*<workspace_context>[\s\S]*?</workspace_context>\s*""")
        for (i in messages.indices) {
            val msg = messages[i]
            if (msg.role == "user" && msg.content.contains("<workspace_context>")) {
                val cleaned = regex.replace(msg.content, " ").trim()
                if (cleaned.isNotEmpty() && cleaned != msg.content) {
                    messages[i] = msg.copy(content = cleaned)
                }
            }
        }
    }

    /**
     * Detects short, purely conversational prompts (greetings, identity/model checks, casual chat)
     * that do not need 30+ coding tool JSON schemas or the full repository map — cutting Turn-1
     * prompt size from ~5,000 tokens down to ~120 tokens so small-context local/Colab models reply fast.
     */
    fun isSimpleConversationalPrompt(
        prompt: String,
        hasExplicitSkills: Boolean = false,
        hasExplicitMcps: Boolean = false,
        hasAttachedImages: Boolean = false
    ): Boolean {
        if (hasExplicitSkills || hasExplicitMcps || hasAttachedImages) return false
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || trimmed.length > 180) return false
        if (trimmed.contains("```") || trimmed.contains('\n')) return false
        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("@") || lower.startsWith("/")) return false

        // Reject anything referencing file paths, URLs, or project/coding actions
        if (Regex("""\b\w+\.(kt|java|js|ts|tsx|jsx|html|css|py|json|xml|md|sh|yaml|yml|gradle|sql|svg)\b""").containsMatchIn(lower)) {
            return false
        }
        if (lower.contains("http://") || lower.contains("https://")) return false

        val workspaceOrActionKeywords = listOf(
            "file", "folder", "dir", "project", "workspace", "repo", "code", "app", "website", "webpage",
            "html", "css", "javascript", "python", "kotlin", "react", "script", "server", "api", "database",
            "bug", "error", "crash", "fix", "debug", "build", "create", "make", "generate", "edit", "modify",
            "update", "change", "write", "add", "remove", "delete", "refactor", "implement", "install",
            "run", "execute", "test", "check", "verify", "preview", "git", "commit", "push", "pull",
            "search", "find", "grep", "read", "open", "list", "show", "inspect", "audit", "review",
            "skill", "mcp", "terminal", "command", "package", "npm", "pip", "node", "deploy", "export",
            "banao", "banado", "bana", "likho", "dikhao", "kholo", "badlo", "hatao", "chalao", "karo"
        )
        if (workspaceOrActionKeywords.any { kw ->
                Regex("""\b${Regex.escape(kw)}\b""").containsMatchIn(lower)
            }
        ) {
            return false
        }

        return true
    }

    fun isActionableWorkPrompt(prompt: String): Boolean {
        val lower = prompt.lowercase().trim()
        if (lower.length < 6) return false
        val questionOnlyPrefixes = listOf("what is", "explain ", "why does", "how does", "describe ", "kya hai")
        if (questionOnlyPrefixes.any { lower.startsWith(it) } &&
            !lower.contains("fix") &&
            !lower.contains("add") &&
            !lower.contains("create") &&
            !lower.contains("build") &&
            !lower.contains("change")
        ) {
            return false
        }
        val actionKeywords = listOf(
            "create", "build", "make", "add", "update", "edit", "modify", "change", "fix",
            "refactor", "implement", "write", "delete", "remove", "design", "style", "improve",
            "bnao", "banao", "banado", "karo", "kardo", "jodo", "hatado", "hatao", "thik", "theek",
            "continue", "finish", "complete", "setup", "install", "integrate"
        )
        return actionKeywords.any { lower.contains(it) }
    }

    fun shouldNudgeContinuation(
        assistantText: String,
        anyToolExecuted: Boolean,
        anyFileModified: Boolean
    ): Boolean {
        val lower = assistantText.lowercase()
        val hasFencedCode = assistantText.contains("```")
        val unfinishedPhrases = listOf(
            "i will now", "let me ", "next, i will", "next i'll", "i'll start by",
            "first, let's", "i am going to", "let's start by", "now let me",
            "here is the code", "you can replace", "update your file with"
        )
        val soundsUnfinished = unfinishedPhrases.any { lower.contains(it) }

        if (!anyToolExecuted && (hasFencedCode || soundsUnfinished)) return true
        if (!anyFileModified && hasFencedCode) return true
        if (soundsUnfinished && lower.takeLast(240).let { tail ->
                tail.contains("next") || tail.contains("let me") || tail.contains("i will") || tail.contains("proceed")
            }
        ) return true
        return false
    }
}
