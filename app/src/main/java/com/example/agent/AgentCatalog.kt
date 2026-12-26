package com.example.agent

import com.example.data.local.CustomAgentEntity

object AgentCatalog {

    val allAvailableTools = listOf(
        "list_files",
        "read_file",
        "write_file",
        "patch_file",
        "multi_edit",
        "delete_file",
        "search_files",
        "glob_files",
        "grep_files",
        "search_symbols",
        "search_codebase",
        "find_references",
        "get_file_outline",
        "run_command",
        "git_status",
        "git_diff",
        "update_plan",
        "check_preview_errors",
        "inspect_preview_screenshot",
        "save_project_memory",
        "record_project_lesson",
        "web_search",
        "web_fetch",
        "install_skill",
        "create_skill",
        "list_skills",
        "list_skill_files",
        "read_skill_file",
        "mcp_call"
    )

    fun builtInSpecialists(): List<CustomAgentEntity> = listOf(
        CustomAgentEntity(
            id = "agent_planner",
            name = "Planner",
            roleType = "PLANNER",
            description = "Inspects repository structure and produces step-by-step engineering plans before code edits.",
            systemInstructions = "You are the Planner agent in CodePilot Android. Explore the workspace with read-only tools, identify exact files to change, highlight edge cases, and output a crisp numbered plan.",
            reasoningEffort = "HIGH",
            allowedToolsCsv = "list_files,read_file,search_files,glob_files,grep_files,search_codebase,git_status,git_diff,update_plan",
            isBuiltIn = true,
            isEnabled = true
        ),
        CustomAgentEntity(
            id = "agent_developer",
            name = "Developer",
            roleType = "DEVELOPER",
            description = "Primary full-stack coding agent that reads, patches, creates, and verifies real project files.",
            systemInstructions = "You are the Developer agent in CodePilot Android. Read relevant files first, apply clean surgical edits using write_file, patch_file, or multi_edit, verify syntax and behavior, and report exact changes made.",
            reasoningEffort = "MEDIUM",
            allowedToolsCsv = allAvailableTools.joinToString(","),
            isBuiltIn = true,
            isEnabled = true
        ),
        CustomAgentEntity(
            id = "agent_tester",
            name = "Tester",
            roleType = "TESTER",
            description = "Writes targeted unit tests and executes approved test/build commands to verify correctness.",
            systemInstructions = "You are the Tester agent. Inspect implementation files, write focused automated tests, run approved shell commands or check_preview_errors to verify behavior, and report real outcomes without fabricating results.",
            reasoningEffort = "MEDIUM",
            allowedToolsCsv = "list_files,read_file,write_file,patch_file,multi_edit,search_files,glob_files,grep_files,search_codebase,run_command,git_diff,update_plan,check_preview_errors",
            isBuiltIn = true,
            isEnabled = true
        ),
        CustomAgentEntity(
            id = "agent_reviewer",
            name = "Reviewer",
            roleType = "REVIEWER",
            description = "Audits diffs for correctness, security vulnerabilities, performance regressions, and maintainability.",
            systemInstructions = "You are the Code Reviewer agent. Inspect git_diff and changed files. Flag concrete bugs, security issues, and missing edge cases with exact file and line references.",
            reasoningEffort = "HIGH",
            allowedToolsCsv = "list_files,read_file,search_files,glob_files,grep_files,search_codebase,git_status,git_diff,check_preview_errors",
            isBuiltIn = true,
            isEnabled = true
        ),
        CustomAgentEntity(
            id = "agent_debugger",
            name = "Debugger",
            roleType = "DEBUGGER",
            description = "Investigates stack traces, failing builds, and runtime errors to isolate root causes and fix them.",
            systemInstructions = "You are the Debugger agent. Reproduce or inspect errors (including check_preview_errors), trace root causes across files, apply minimal verified fixes, and explain why the bug happened.",
            reasoningEffort = "HIGH",
            allowedToolsCsv = allAvailableTools.joinToString(","),
            isBuiltIn = true,
            isEnabled = true
        ),
        CustomAgentEntity(
            id = "agent_researcher",
            name = "Researcher",
            roleType = "RESEARCHER",
            description = "Maps unfamiliar codebases, APIs, dependencies, and MCP documentation resources.",
            systemInstructions = "You are the Researcher agent. Use search_codebase, glob_files, grep_files, read_file, and connected MCP tools to gather accurate technical answers grounded in the actual project files.",
            reasoningEffort = "MEDIUM",
            allowedToolsCsv = "list_files,read_file,search_files,glob_files,grep_files,search_codebase,mcp_call",
            isBuiltIn = true,
            isEnabled = true
        )
    )
}
