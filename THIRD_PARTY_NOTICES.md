# Third-Party Notices & Repository Study

This document records the five GitHub reference repositories studied prior to implementation, licensing analysis, architectural inspirations, and bundled open-source libraries used in **CodePilot Android**.

## 1. Studied Reference Repositories

| Repository | License | Usage in CodePilot Android |
| :--- | :--- | :--- |
| **`anomalyco/opencode`** (https://github.com/anomalyco/opencode) | MIT | **Architectural Reference**. Inspired the provider-agnostic coding agent loop, explicit tool-level permission policies (`allow`/`ask`/`deny`), Build vs Plan workflow, and MCP tool exposure. Native Kotlin implementation written from scratch for Android compatibility (desktop CLI binary not bundled). |
| **`yuga-hashimoto/and-code`** (https://github.com/yuga-hashimoto/and-code) | MIT | **Architectural Reference**. Informed mobile-first coding workspace navigation, Android filesystem/SAF ergonomics, and transparent documentation of PRoot/Linux runtime trade-offs on non-rooted Android. |
| **`anthropics/claude-code`** (https://github.com/anthropics/claude-code) | Proprietary / Commercial Terms | **UX Concept Reference Only — Zero Code Reused**. Studied interactive approval modes, diff-first editing workflow, and context-aware planning ergonomics. No proprietary code or binaries are included. |
| **`modelcontextprotocol/kotlin-sdk`** (https://github.com/modelcontextprotocol/kotlin-sdk) | MIT | **Protocol & Design Reference**. Guided JSON-RPC 2.0 MCP handshake (`initialize`, `tools/list`, `tools/call`, `resources/list`, `prompts/list`) implemented directly on OkHttp + STDIO in Kotlin to keep APK dependencies lean. |
| **`kyegomez/swarms`** (https://github.com/kyegomez/swarms) | Apache License 2.0 | **Architectural Reference**. Informed sequential and concurrent multi-agent role specialization (Planner, Developer, Tester, Reviewer, Debugger, Researcher) implemented natively in Kotlin Coroutines without introducing a Python runtime. |

## 2. Bundled Open-Source Dependencies

- **AndroidX Jetpack Compose, Navigation, Room, DataStore, DocumentFile, WorkManager, Core KTX** — Apache License 2.0
- **Kotlin Standard Library & Kotlinx Coroutines** — Apache License 2.0
- **Square OkHttp & Moshi** — Apache License 2.0
- **Eclipse JGit (`org.eclipse.jgit`)** — Eclipse Distribution License v1.0 (BSD-3-Clause compatible)
- **JSch Fork (`com.github.mwiede:jsch`)** — BSD-style License
- **SLF4J (`org.slf4j:slf4j-nop`)** — MIT License
- **Google Fonts (`Space Grotesk`, `Inter`, `JetBrains Mono`)** — SIL Open Font License 1.1
