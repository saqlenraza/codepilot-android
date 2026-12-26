# CodePilot Release R8 / ProGuard Rules
# Keep line numbers for readable release stack traces
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault

# ---------------------------------------------------------------------------
# 1. Chaquopy Embedded CPython 3.11 (JNI + Python <-> Java bridge)
# ---------------------------------------------------------------------------
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**
# Python code (codepilot_runner.py & embedded http.server) invokes emit() by name via PyObject.fromJava()
-keep class com.example.runtime.PythonRuntimeEngine$PythonOutputEmitter { *; }

# ---------------------------------------------------------------------------
# 2. QuickJS-kt Embedded JavaScript Engine (JNI bindings)
# ---------------------------------------------------------------------------
-keep class com.dokar.quickjs.** { *; }
-keep class kotlin.UByteArray { *; }
-keep class kotlin.Unit { *; }
-dontwarn com.dokar.quickjs.**

# ---------------------------------------------------------------------------
# 3. Eclipse JGit + SLF4J (ResourceBundle reflection, SPI, Transport, SHA1, FS)
# ---------------------------------------------------------------------------
# TranslationBundle subclasses (JGitText, RepoText, DfsText, etc.) load .properties by exact class name
# and populate every public String field via reflection.
-keep class org.eclipse.jgit.nls.** { *; }
-keep class * extends org.eclipse.jgit.nls.TranslationBundle { *; }
-keep class org.eclipse.jgit.internal.JGitText { *; }

# SHA1 loads org/eclipse/jgit/util/sha1/SHA1.compress relative to its package
-keep class org.eclipse.jgit.util.sha1.** { *; }

# Filesystem & POSIX adapters detected dynamically at runtime
-keep class org.eclipse.jgit.util.FS { *; }
-keep class org.eclipse.jgit.util.FS$* { *; }
-keep class * extends org.eclipse.jgit.util.FS { *; }

# Git transports, protocols, HTTP connection factories, and credentials
-keep class org.eclipse.jgit.transport.Transport { *; }
-keep class * extends org.eclipse.jgit.transport.Transport { *; }
-keep class * extends org.eclipse.jgit.transport.TransportProtocol { *; }
-keep class org.eclipse.jgit.transport.http.** { *; }
-keep class * implements org.eclipse.jgit.transport.http.HttpConnectionFactory { *; }
-keep class org.eclipse.jgit.transport.CredentialsProvider { *; }
-keep class * extends org.eclipse.jgit.transport.CredentialsProvider { *; }
-keep class org.eclipse.jgit.transport.SshSessionFactory { *; }

# JGit Config SectionParsers & GPG/Merge reflection hooks
-keep class * implements org.eclipse.jgit.lib.Config$SectionParser { *; }
-keep class org.eclipse.jgit.lib.GpgSigner { *; }
-keep class org.eclipse.jgit.lib.GpgSignatureVerifierFactory { *; }

# SLF4J looks up org.slf4j.impl.StaticLoggerBinder by exact class name
-keep class org.slf4j.impl.StaticLoggerBinder { *; }
-keep class org.slf4j.impl.StaticMarkerBinder { *; }
-keep class org.slf4j.impl.StaticMDCBinder { *; }
-keep class org.slf4j.helpers.** { *; }

# JGit references optional desktop JDK / Kerberos / JMX / SSH classes absent on Android
-dontwarn org.ietf.jgss.**
-dontwarn javax.naming.**
-dontwarn javax.management.**
-dontwarn java.lang.management.**
-dontwarn java.awt.**
-dontwarn org.eclipse.jgit.util.GSSManagerFactory**
-dontwarn org.eclipse.jgit.transport.SshTransport
-dontwarn org.eclipse.jgit.transport.sshd.**
-dontwarn org.slf4j.impl.**

# ---------------------------------------------------------------------------
# 4. kotlinx.serialization, JSON Models, Room Entities/DAOs
# ---------------------------------------------------------------------------
-keepattributes *Annotation*
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.example.**$$serializer { *; }
-keepclassmembers class com.example.** {
    *** Companion;
}
-keepclasseswithmembers class com.example.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room Database, DAOs, and Entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep class com.example.data.local.** { *; }

# ---------------------------------------------------------------------------
# 5. MCP Client, OAuth, Skills, AI Providers & API Key Models
# ---------------------------------------------------------------------------
-keep class com.example.agent.McpClient { *; }
-keep class com.example.agent.McpClient$* { *; }
-keep class com.example.agent.McpToolInfo { *; }
-keep class com.example.agent.McpDiscoveryResult { *; }
-keep class com.example.agent.McpAuthRequiredException { *; }
-keep class com.example.agent.McpOAuthManager { *; }
-keep class com.example.agent.McpOAuthManager$* { *; }
-keep class com.example.agent.SkillManager { *; }
-keep class com.example.agent.SkillManager$* { *; }
-keep class com.example.agent.SkillValidationReport { *; }
-keep class com.example.agent.GitHubRawSkillCoordinates { *; }
-keep class com.example.ai.ProviderType { *; }
-keep class com.example.ai.ProviderCatalog { *; }
-keep class com.example.ai.ApiKeyPoolManager { *; }
-keep class com.example.ai.ApiKeyPoolManager$* { *; }
-keep class com.example.ai.FallbackRouter { *; }
-keep class com.example.ai.FallbackRouter$* { *; }
-keep class com.example.ai.ProviderClient$* { *; }
-keep class com.example.data.prefs.AppPreferences { *; }
-keep class com.example.data.prefs.ApprovalMode { *; }

# ---------------------------------------------------------------------------
# 6. OkHttp / Okio / Coroutines optional platform references
# ---------------------------------------------------------------------------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn kotlin.jvm.internal.**
