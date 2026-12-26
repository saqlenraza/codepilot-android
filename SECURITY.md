# Security Policy

## Reporting a Vulnerability

If you discover a security vulnerability in **CodePilot Android** (such as secret leakage, path traversal, SSRF bypass, or WebView bridge exposure), please **do not open a public GitHub issue**.

Instead, report it privately using **GitHub Security Advisories** (`Security` tab -> `Report a vulnerability`) or contact the maintainer directly. Please include:
- A clear description of the vulnerability and impact
- Steps to reproduce or a minimal proof of concept
- Affected app version and Android API level

## Core Security Controls

- **Encrypted Secret Storage:** All API keys, GitHub/Vercel/Netlify tokens, MCP OAuth tokens, and custom headers are stored using hardware-backed **Android Keystore (AES-256-GCM)** via `SecretStore` / `KeystoreVault`.
- **Log Redaction:** `SecretRedactor` strips sensitive tokens before persisting errors or tool outputs.
- **Path & Archive Confinement:** `WorkspaceFileSystem` canonicalizes paths and blocks directory traversal and Zip Slip escapes.
- **SSRF Protection:** `WebFetchEngine` restricts requests to `https://` and blocks private RFC1918, link-local (`169.254.0.0/16`), and loopback addresses.
- **WebView Origin Guard:** Preview WebViews disable file access (`allowFileAccess = false`) and restrict `@JavascriptInterface` bridge calls to the active `127.0.0.1` / `localhost` loopback preview origin.
