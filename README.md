<div align="center">

# CodePilot Android

### The Open-Source AI Coding Workstation for Android

**Local-First · BYOK · 31 Agent Tools · On-Device Node.js, Python 3.11 & Git · Official MCP · No Root · No Server**

[![License: AGPL-3.0](https://img.shields.io/badge/License-AGPL--3.0-blue.svg)](LICENSE)
[![Platform: Android](https://img.shields.io/badge/Android-API%2024%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Android CI](https://github.com/saqlenraza/codepilot-android/actions/workflows/android-ci.yml/badge.svg)](https://github.com/saqlenraza/codepilot-android/actions)
[![Latest Release](https://img.shields.io/github/v/release/saqlenraza/codepilot-android?label=Download%20APK&color=orange)](https://github.com/saqlenraza/codepilot-android/releases/latest)

**English** · [简体中文](docs/README.zh-CN.md) · [हिन्दी](docs/README.hi.md) · [Español](docs/README.es.md)

</div>

---

> **CodePilot Android** brings a desktop-grade autonomous AI coding agent and polyglot development environment directly to your Android phone or tablet — with **zero cloud lock-in, zero subscription fees, and zero root access required**.

## Why CodePilot?

Most mobile AI apps are either simple chat wrappers or cloud-dependent IDEs. CodePilot runs a **real 31-tool coding agent**, **embedded Node.js (QuickJS-NG)**, **embedded Python 3.11 (Chaquopy)**, **on-device Git (Eclipse JGit)**, **Cursor-style inline diffs**, **live React/TSX preview**, and **one-tap deployment** right on your phone.

| Capability | **CodePilot Android** | Termux + CLI | Replit Mobile | Typical LLM Chat Apps |
| :--- | :---: | :---: | :---: | :---: |
| **Native Material 3 Code Editor & Inline Diff** | Yes | No | Cloud-only | No |
| **31-Tool Autonomous Coding Agent** | Yes | Manual setup | Paid / Cloud | No |
| **On-Device Node.js, Python 3.11 & JGit** | Yes (No Root) | Manual setup | Cloud container | No |
| **Live React/JSX/TSX WebView Preview + Visual QA** | Yes | No | Cloud | Limited |
| **BYOK (12 Providers + Ollama/Local + Auto-Fallback)** | Yes | Varies | No | Yes |
| **Official Remote & STDIO MCP Client** | Yes | CLI-only | Limited | Few |
| **Voice-to-Code (English / Hindi / Hinglish)** | Yes | No | No | Basic |
| **1-Tap Deploy (GitHub Pages / Vercel / Netlify)** | Yes | Manual | Paid | No |

## Screenshots
https://github.com/user-attachments/assets/d564465f-9923-4a6d-94a9-fbc5b753595a
| AI Agent Chat & Prompt Caching | 1-Tap Deploy & Tool Calls | Official MCP Directory |
| :---: | :---: | :---: |
| <img src="docs/screenshots/agent-chat.jpg" alt="AI Agent Chat with markdown table and prompt caching stats" width="240" /> | <img src="docs/screenshots/deploy-sheet.jpg" alt="Agent tool calls and 1-tap deploy sheet for GitHub Pages, Vercel, and Netlify" width="240" /> | <img src="docs/screenshots/mcp-directory.jpg" alt="Official 1-tap MCP Directory with GitHub, Supabase, Vercel, Notion, Figma, and Stripe" width="240" /> |

| Projects Home | Reusable Skills Manager | Settings & Themes |
| :---: | :---: | :---: |
| <img src="docs/screenshots/projects-home.jpg" alt="CodePilot Projects home screen with model selector and recent projects" width="240" /> | <img src="docs/screenshots/skills-manager.jpg" alt="Reusable Skills manager with file and URL import" width="240" /> | <img src="docs/screenshots/settings.jpg" alt="Settings screen with provider status, appearance accents, and GitHub connection" width="240" /> |

## Key Features

### Autonomous AI Coding Agent (31 Built-in Tools)
- **Full Repo Intelligence:** Built-in `RepoMapEngine` for symbol search, file outlines, reference tracking, glob/grep, and multi-file patching (`SmartPatchEngine`).
- **Cursor-Style Inline Diffs:** Review agent edits hunk-by-hunk with per-hunk **Accept / Reject** controls backed by pre-edit snapshots (`CheckpointManager`).
- **Self-Healing Verification Loop:** Automatically runs static checks, captures loopback WebView console errors, and inspects preview screenshots (`PreviewVisualInspector`) to fix UI bugs autonomously.
- **Safety First (`PermissionGate`):** Choose from 4 approval modes (`Plan`, `Ask`, `Auto Edit`, `Full Access`) with interactive diff approval dialogs.
- **Subagents, Skills & Project Memory:** Delegate tasks to built-in specialists, load passive validated `SKILL.md` playbooks, and retain project-specific lessons across sessions.
- **Voice-to-Code & Vision-to-Code:** Dictate prompts hands-free with `VoiceInputController` (`en-IN`, `hi-IN`, `en-US`) or attach UI screenshots/sketches directly in the composer.

### On-Device Polyglot Runtime (No Root, No PC Required)
- **JavaScript / TypeScript / React:** Embedded **QuickJS-NG** Node-compatible runtime + `NpmPackageManager` + pure-Kotlin `OnDeviceJsxTsxTranspiler` for live React/Vite preview inside Android WebView.
- **Python 3.11:** Embedded **Chaquopy CPython 3.11** + pure-Python `pip` with cooperative `sys.settrace` cancellation and execution timeouts.
- **Git & GitHub:** Pure on-device **Eclipse JGit** (`init`, `clone`, `status`, `diff`, `branch`, `commit`, `pull`, `push`) with encrypted GitHub PAT storage.
- **One-Tap Deploy:** Ship static/web projects directly from your phone to **GitHub Pages**, **Vercel**, or **Netlify**.
- **Reliable Background Runs:** `dataSync` Foreground Service + WorkManager `TaskRecoveryWorker` so interrupted runs can be safely resumed without duplicating edits.

### BYOK Multi-Provider Engine + MCP
- **12 Built-in Providers:** OpenAI, Anthropic Claude, Google Gemini, OpenRouter, DeepSeek, Groq, Mistral AI, Together AI, Fireworks AI, Ollama (Local), LM Studio (Local), and Custom OpenAI-Compatible endpoints.
- **Resilient Routing:** Multi-key rotation (`ApiKeyPoolManager`), automatic failover on 429/5xx (`FallbackRouter`), prompt caching, and live token/cost estimation (`CostEstimator`).
- **Official MCP Directory:** 1-tap connect for **GitHub, Supabase, Vercel, Notion, Figma, Stripe, Context7**, plus any custom Streamable HTTP/SSE or STDIO MCP server with OAuth 2.0 support.

## Security & Privacy Architecture

- **Zero Server, Zero Telemetry:** Your code, chat history, and keys never leave your device except directly to the LLM/MCP providers you configure.
- **Hardware-Backed Encryption:** All API keys, GitHub/Vercel/Netlify PATs, MCP tokens, and custom headers are encrypted via **Android Keystore (AES-256-GCM)** and scrubbed from logs via `SecretRedactor`.
- **Strict Sandboxing:** Canonical path confinement + Zip Slip protection in `WorkspaceFileSystem`, strict HTTPS/public-IP **SSRF protection** in `WebFetchEngine`, `allowBackup="false"`, global cleartext disabled, and strict `127.0.0.1` loopback origin enforcement on WebView bridges.

See [ARCHITECTURE.md](ARCHITECTURE.md) and [SECURITY.md](SECURITY.md) for technical details.

## Quick Start

### Option 1: Download Ready-to-Install APK (Recommended)
1. Grab the latest APK from [GitHub Releases](https://github.com/saqlenraza/codepilot-android/releases/latest) (Android 7.0+ / `arm64-v8a`).
2. Open CodePilot and follow the **60-second Onboarding Wizard** to add a free Gemini/OpenRouter API key or local Ollama endpoint.
3. Tap **Try Interactive Sample Project** to run your first AI edit and Live Preview immediately.

### Option 2: Build From Source
```bash
git clone https://github.com/saqlenraza/codepilot-android.git
cd codepilot-android
./gradlew assembleDebug
```
Run the full unit test suite (28 test files):
```bash
./gradlew testDebugUnitTest
```

## Contributing

Contributions, bug reports, new starter templates, and translations are welcome! Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a Pull Request.

## License

CodePilot Android is open-source software licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)**. See [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

<div align="center">
If CodePilot helps you code from anywhere, consider giving it a Star!
</div>
