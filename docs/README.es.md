<div align="center">

# CodePilot Android

### Estación de Trabajo de Programación con IA Open-Source para Android

**Local-First · BYOK · 31 Herramientas de Agente · Node.js, Python 3.11 y Git en el Dispositivo · MCP Oficial · Sin Root · Sin Servidor**

[English](../README.md) · [简体中文](README.zh-CN.md) · [हिन्दी](README.hi.md) · **Español**

</div>

---

**CodePilot Android** es un IDE móvil nativo en Kotlin y Jetpack Compose con un agente autónomo de programación con IA. Crea, edita, ejecuta, previsualiza y despliega proyectos reales directamente desde tu teléfono o tablet Android.

## Características Principales

- **Agente Autónomo con 31 Herramientas:** Búsqueda de símbolos (`RepoMapEngine`), parches inteligentes, diffs en línea estilo Cursor (Aceptar/Rechazar por bloque), verificación automática e inspección visual de WebView.
- **Entorno Políglota en el Dispositivo:** Node.js compatible (QuickJS-NG), transpilador JSX/TSX integrado para React, Python 3.11 (Chaquopy) con cancelación cooperativa, Eclipse JGit y despliegue en 1 toque a **GitHub Pages, Vercel y Netlify**.
- **BYOK (12 Proveedores + Ollama) y MCP:** Soporte para OpenAI, Claude, Gemini, DeepSeek, OpenRouter, Groq, Ollama, LM Studio y endpoints personalizados, con rotación de claves, fallback automático y directorio oficial de servidores MCP.
- **Voz a Código y Visión a Código:** Dicta prompts o adjunta capturas de pantalla para generar interfaces al instante.
- **Seguridad Local:** Claves cifradas con **Android Keystore (AES-256-GCM)**, protección SSRF y confinamiento estricto de rutas.

## Inicio Rápido

```bash
git clone https://github.com/saqlenraza/codepilot-android.git
cd codepilot-android
./gradlew assembleDebug
```

## Licencia

Distribuido bajo licencia **AGPL-3.0**. Consulta [LICENSE](../LICENSE).
