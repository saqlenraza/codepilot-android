<div align="center">

# CodePilot Android

### 开源本地优先 Android AI 编程工作站

**本地优先 · 自带密钥 (BYOK) · 31 个 Agent 工具 · 内置 Node.js / Python 3.11 / Git · 官方 MCP · 无需 Root · 无需服务器**

[English](../README.md) · **简体中文** · [हिन्दी](README.hi.md) · [Español](README.es.md)

</div>

---

**CodePilot Android** 是一款基于 Kotlin 和 Jetpack Compose 原生开发的移动端 AI 编程 IDE 与自主 Agent 工作站，让你无需电脑、无需 Root、无需订阅，直接在手机或平板上完成编码、预览、调试与部署。

## 核心亮点

- **31 工具自主编程 Agent：** 内置代码库符号索引 (`RepoMapEngine`)、多文件智能补丁 (`SmartPatchEngine`)、Cursor 风格行内 Diff 逐块接受/拒绝、自动验证修复循环以及 WebView 视觉截屏自检 (`PreviewVisualInspector`)。
- **纯端侧多语言运行环境：**
  - **Node.js / React / TSX：** 内置 QuickJS-NG 兼容运行时、`NpmPackageManager` 以及纯 Kotlin JSX/TSX 实时转译器，手机端即可直接预览 React/Vite 项目。
  - **Python 3.11：** 内置 Chaquopy CPython 3.11 与纯 Python `pip`，支持 `sys.settrace` 协作式取消与超时保护。
  - **Git & 一键部署：** 内置 Eclipse JGit，支持本地分支/提交/推送，并支持一键部署至 **GitHub Pages、Vercel、Netlify**。
- **多模型 BYOK 与官方 MCP：** 支持 OpenAI、Claude、Gemini、DeepSeek、OpenRouter、Groq、Mistral、Together、Fireworks、Ollama、LM Studio 及自定义 OpenAI 兼容接口；内置多 Key 轮询与自动故障切换，以及 GitHub、Supabase、Vercel、Notion、Figma、Stripe、Context7 一键官方 MCP 目录。
- **语音编程 & 识图生成代码：** 支持语音输入转代码，以及直接上传 UI 截图/草图让 Agent 生成页面。
- **硬件级隐私安全：** 所有 API Key 与 Token 均使用 **Android Keystore (AES-256-GCM)** 加密存储，无自建服务器，内置严格 SSRF 防护与路径沙箱限制。

## 快速开始

1. 前往 [GitHub Releases](https://github.com/saqlenraza/codepilot-android/releases/latest) 下载最新 APK（支持 Android 7.0+ / `arm64-v8a`）。
2. 或从源码构建：
```bash
git clone https://github.com/saqlenraza/codepilot-android.git
cd codepilot-android
./gradlew assembleDebug
```

## 开源协议

本项目基于 **GNU Affero General Public License v3.0 (AGPL-3.0)** 协议开源，详见 [LICENSE](../LICENSE)。
