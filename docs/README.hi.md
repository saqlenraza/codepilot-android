<div align="center">

# CodePilot Android

### Android के लिए ओपन-सोर्स AI कोडिंग वर्कस्टेशन

**Local-First · BYOK · 31 एजेंट टूल्स · ऑन-डिवाइस Node.js, Python 3.11 और Git · ऑफिशियल MCP · नो रूट · नो सर्वर**

[English](../README.md) · [简体中文](README.zh-CN.md) · **हिन्दी** · [Español](README.es.md)

</div>

---

**CodePilot Android** एक नेटिव Kotlin और Jetpack Compose आधारित मोबाइल AI IDE है, जिससे आप बिना लैपटॉप, बिना रूट और बिना किसी मंथली सब्सक्रिप्शन के सीधे अपने Android फोन या टैबलेट पर असली प्रोजेक्ट्स बना, रन, प्रिव्यू और डिप्लॉय कर सकते हैं।

## मुख्य फीचर्स

- **31 टूल्स वाला ऑटोनॉमस AI कोडिंग एजेंट:** फाइल एडिटिंग, `RepoMapEngine` सिंबल सर्च, Cursor-स्टाइल इनलाइन डिफ (हंक-बाय-हंक Accept/Reject), ऑटो-वेरिफिकेशन लूप और WebView विजुअल QA।
- **ऑन-डिवाइस रनटाइम:**
  - **Node.js & React/TSX:** QuickJS-NG रनटाइम + ऑन-डिवाइस JSX/TSX ट्रांसपाइलर और लोकल `127.0.0.1` लाइव प्रिव्यू।
  - **Python 3.11:** एम्बेडेड Chaquopy Python 3.11 + `pip`, सेफ कैंसलेशन और टाइमआउट सपोर्ट के साथ।
  - **Git व 1-Tap Deploy:** ऑन-डिवाइस Eclipse JGit और **GitHub Pages / Vercel / Netlify** पर एक टैप में डिप्लॉयमेंट।
- **BYOK (12 प्रोवाइडर्स + लोकल LLM) और MCP:** Gemini, OpenAI, Claude, DeepSeek, OpenRouter, Groq, Ollama, LM Studio और कस्टम OpenAI-compatible सर्वर्स के साथ मल्टी-की रोटेशन व ऑटो-फॉलबैक।
- **Voice-to-Code (English / Hindi / Hinglish) और Vision-to-Code:** बोलकर कोड लिखवाएं या UI का स्क्रीनशॉट अपलोड करके तुरंत ऐप बनवाएं।
- **हार्डवेयर-बैक्ड सिक्योरिटी:** सभी API keys और tokens **Android Keystore (AES-256-GCM)** में एन्क्रिप्ट रहते हैं।

## इंस्टॉल और बिल्ड कैसे करें

1. [GitHub Releases](https://github.com/saqlenraza/codepilot-android/releases/latest) से लेटेस्ट APK डाउनलोड करें।
2. या सोर्स कोड से बिल्ड करें:
```bash
git clone https://github.com/saqlenraza/codepilot-android.git
cd codepilot-android
./gradlew assembleDebug
```

## लाइसेंस

यह प्रोजेक्ट **AGPL-3.0** लाइसेंस के तहत ओपन-सोर्स है। अधिक जानकारी के लिए [LICENSE](../LICENSE) देखें।
