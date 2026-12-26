# CodePilot Android — Architecture Guide

## Architectural Layers (MVVM + Local-First Clean Boundaries)

```text
Jetpack Compose UI (Material 3, Obsidian Dark / Light IDE, Adaptive Rail & Split Panes)
        │
        ▼
ViewModels (MainViewModel, WorkspaceViewModel — StateFlow + Coroutines)
        │
        ├── CodingAgentEngine (OpenCode-inspired tool loop, idempotent tool IDs, sequential pipeline)
        │       ├── AgentSystemPromptBuilder, AgentToolRegistry, AgentVerificationLoop
        │       ├── FallbackRouter (Smart task routing + non-silent credential error guard)
        │       ├── ProviderClient + OpenAiCompatibleAdapter / AnthropicAdapter / GeminiAdapter
        │       ├── PermissionGate (Plan / Ask / Auto Edit / Full Access + CompletableDeferred modal)
        │       ├── McpClient + OfficialMcpCatalog (JSON-RPC 2.0 Streamable HTTP/SSE & STDIO)
        │       └── SkillManager (Passive SKILL.md validator & GitHub raw importer)
        │
        ├── WorkspaceFileSystem (POSIX File + Android SAF DocumentFile + Canonical Path Confinement)
        │       ├── CheckpointManager (Pre-edit file snapshots, LCS diffs, one-tap restore)
        │       └── DiffEngine (Unified diffs + addressable DiffHunk accept/reject patching)
        │
        ├── Runtime Adapters
        │       ├── TerminalEngine (/system/bin/sh streaming ProcessBuilder + Runtime Inspector)
        │       ├── NodeJsRuntimeEngine (Embedded QuickJS-NG Node-compatible runtime + loopback HTTP server)
        │       ├── PythonRuntimeEngine (Embedded Chaquopy Python 3.11 + sys.settrace cancel/timeout)
        │       ├── GitEngine (Embedded Eclipse JGit + Keystore GitHub PAT)
        │       ├── DeploymentEngine (GitHub Pages / Vercel / Netlify via Keystore PATs)
        │       ├── LivePreviewServer (Loopback 127.0.0.1 static HTTP server)
        │       └── VoiceInputController (Android SpeechRecognizer + en-IN/hi-IN fallback)
        │
        └── Persistence & Security
                ├── CodePilotDatabase (Room SQLite v8 with explicit migrations)
                ├── PreferencesRepository (Jetpack DataStore Preferences)
                ├── KeystoreVault (Android Keystore AES-256-GCM + SecretRedactor)
                └── AgentBackgroundService + TaskRecoveryWorker (dataSync FGS + WorkManager)
```

## Security & Integrity Controls

1. **Zero Plaintext Secrets**: API keys, backup keys, MCP bearer/OAuth tokens & client secrets, custom provider headers, MCP env vars, and GitHub PATs are stored exclusively via `SecretStore` / `KeystoreVault` (`AES/GCM/NoPadding`) and stripped by `SecretRedactor` before any error or tool output is persisted.
2. **Strict Path Confinement**: `WorkspaceFileSystem.resolveSafeChild` canonicalizes every path and rejects `..` traversal or symlink escapes outside the authorized workspace root. ZIP extraction enforces identical Zip Slip confinement.
3. **Passive Skill Execution**: `SkillManager` parses `SKILL.md` files solely as prompt instructions and flags shell code fences as non-executable documentation.
4. **Non-Duplicate Fallback**: `CodingAgentEngine` tracks committed tool call IDs and file-mutation signatures per turn so upstream provider failovers never double-apply edits.
