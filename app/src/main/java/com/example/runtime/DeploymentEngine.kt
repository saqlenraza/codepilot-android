package com.example.runtime

import android.util.Base64
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class DeployProvider(
    val id: String,
    val displayName: String,
    val tokenVaultAlias: String,
    val tokenHelpUrl: String,
    val tokenHint: String
) {
    GITHUB_PAGES(
        id = "github_pages",
        displayName = "GitHub Pages",
        tokenVaultAlias = GitEngine.GITHUB_PAT_ALIAS,
        tokenHelpUrl = "https://github.com/settings/tokens",
        tokenHint = "ghp_... (repo scope)"
    ),
    VERCEL(
        id = "vercel",
        displayName = "Vercel",
        tokenVaultAlias = "vercel_pat",
        tokenHelpUrl = "https://vercel.com/account/tokens",
        tokenHint = "Vercel personal token"
    ),
    NETLIFY(
        id = "netlify",
        displayName = "Netlify",
        tokenVaultAlias = "netlify_pat",
        tokenHelpUrl = "https://app.netlify.com/user/applications",
        tokenHint = "nfp_..."
    )
}

data class DeployRequest(
    val provider: DeployProvider,
    val projectDir: File,
    val siteName: String,
    val githubOwnerRepo: String = "", // e.g. "username/my-site" for GitHub Pages
    val gitBranch: String = "gh-pages"
)

data class DeployResult(
    val provider: DeployProvider,
    val liveUrl: String,
    val message: String,
    val deploymentId: String = ""
)

/**
 * One-tap deployment engine for static/web projects supporting GitHub Pages,
 * Vercel, and Netlify using personal access tokens stored strictly in [KeystoreVault].
 * All error messages are scrubbed through [SecretRedactor].
 */
class DeploymentEngine(
    private val vault: KeystoreVault
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun hasToken(provider: DeployProvider): Boolean = vault.hasSecret(provider.tokenVaultAlias)

    fun saveToken(provider: DeployProvider, rawToken: String) {
        val cleaned = rawToken.trim()
        if (cleaned.isNotEmpty()) {
            vault.storeSecret(provider.tokenVaultAlias, cleaned)
        }
    }

    fun clearToken(provider: DeployProvider) {
        vault.deleteSecret(provider.tokenVaultAlias)
    }

    suspend fun deploy(
        request: DeployRequest,
        onProgress: (String) -> Unit = {}
    ): Result<DeployResult> = withContext(Dispatchers.IO) {
        val token = vault.getSecret(request.provider.tokenVaultAlias)?.trim().orEmpty()
        if (token.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Add your ${request.provider.displayName} personal access token first.")
            )
        }
        val staticDir = resolveStaticRoot(request.projectDir)
        if (!staticDir.exists() || !staticDir.isDirectory) {
            return@withContext Result.failure(
                IllegalStateException("Project directory does not exist.")
            )
        }

        val outcome = when (request.provider) {
            DeployProvider.VERCEL -> deployToVercel(staticDir, request.siteName, token, onProgress)
            DeployProvider.NETLIFY -> deployToNetlify(staticDir, request.siteName, token, onProgress)
            DeployProvider.GITHUB_PAGES -> deployToGitHubPages(
                staticDir = staticDir,
                ownerRepo = request.githubOwnerRepo,
                branch = request.gitBranch.ifBlank { "gh-pages" },
                token = token,
                onProgress = onProgress
            )
        }

        outcome.recoverCatching { err ->
            throw IllegalStateException(SecretRedactor.redact(err.message ?: "Deployment failed."))
        }
    }

    internal fun resolveStaticRoot(projectDir: File): File {
        val candidates = listOf("dist", "build", "out", "public")
        for (name in candidates) {
            val dir = File(projectDir, name)
            if (dir.isDirectory && File(dir, "index.html").exists()) {
                return dir
            }
        }
        return projectDir
    }

    internal fun collectDeployFiles(rootDir: File, maxFiles: Int = 200, maxTotalBytes: Long = 8L * 1024L * 1024L): List<Pair<String, ByteArray>> {
        val excludedDirs = setOf(".git", "node_modules", ".gradle", "__pycache__", ".pypackages", ".codepilot")
        val canonicalRoot = rootDir.canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar
        val collected = mutableListOf<Pair<String, ByteArray>>()
        var totalBytes = 0L

        fun walk(dir: File) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                if (collected.size >= maxFiles) return
                val canon = runCatching { child.canonicalFile }.getOrNull() ?: continue
                if (!canon.path.startsWith(rootPrefix)) continue
                if (child.isDirectory) {
                    if (child.name !in excludedDirs) walk(child)
                } else if (child.isFile) {
                    val size = child.length()
                    if (size <= 2L * 1024L * 1024L && totalBytes + size <= maxTotalBytes) {
                        val rel = canon.path.removePrefix(rootPrefix).replace(File.separatorChar, '/')
                        val bytes = runCatching { child.readBytes() }.getOrNull() ?: continue
                        collected.add(rel to bytes)
                        totalBytes += size
                    }
                }
            }
        }

        walk(canonicalRoot)
        return collected
    }

    private fun deployToVercel(
        staticDir: File,
        rawName: String,
        token: String,
        onProgress: (String) -> Unit
    ): Result<DeployResult> = runCatching {
        onProgress("Packaging static files for Vercel...")
        val files = collectDeployFiles(staticDir)
        require(files.isNotEmpty()) { "No deployable files found in project." }

        val slug = sanitizeSlug(rawName).ifBlank { "codepilot-site" }
        val filesArray = JSONArray()
        for ((relPath, bytes) in files) {
            filesArray.put(
                JSONObject()
                    .put("file", relPath)
                    .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .put("encoding", "base64")
            )
        }

        val payload = JSONObject()
            .put("name", slug)
            .put("files", filesArray)
            .put("projectSettings", JSONObject().put("framework", JSONObject.NULL))

        onProgress("Uploading ${files.size} file(s) to Vercel...")
        val req = Request.Builder()
            .url("https://api.vercel.com/v13/deployments")
            .header("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(bodyStr).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty().ifBlank { "HTTP ${resp.code}" }
                throw IllegalStateException("Vercel deploy failed: ${SecretRedactor.redact(errMsg)}")
            }
            val json = JSONObject(bodyStr)
            val id = json.optString("id")
            val rawUrl = json.optString("url")
            val liveUrl = when {
                rawUrl.startsWith("http") -> rawUrl
                rawUrl.isNotBlank() -> "https://$rawUrl"
                else -> "https://vercel.com/dashboard"
            }
            DeployResult(
                provider = DeployProvider.VERCEL,
                liveUrl = liveUrl,
                message = "Deployed ${files.size} file(s) to Vercel.",
                deploymentId = id
            )
        }
    }

    private fun deployToNetlify(
        staticDir: File,
        rawName: String,
        token: String,
        onProgress: (String) -> Unit
    ): Result<DeployResult> = runCatching {
        onProgress("Zipping project for Netlify...")
        val files = collectDeployFiles(staticDir)
        require(files.isNotEmpty()) { "No deployable files found in project." }

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                for ((relPath, bytes) in files) {
                    zos.putNextEntry(ZipEntry(relPath))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
            baos.toByteArray()
        }

        val siteSlug = sanitizeSlug(rawName)
        onProgress("Creating Netlify site...")
        val createBody = if (siteSlug.isNotBlank()) {
            JSONObject().put("name", "$siteSlug-${System.currentTimeMillis() % 10_000}")
        } else {
            JSONObject()
        }
        val createReq = Request.Builder()
            .url("https://api.netlify.com/api/v1/sites")
            .header("Authorization", "Bearer $token")
            .post(createBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val (siteId, defaultUrl) = httpClient.newCall(createReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Netlify site creation failed: HTTP ${resp.code}")
            }
            val json = JSONObject(bodyStr)
            json.getString("id") to json.optString("ssl_url").ifBlank { json.optString("url") }
        }

        onProgress("Uploading ${files.size} file(s) to Netlify...")
        val deployReq = Request.Builder()
            .url("https://api.netlify.com/api/v1/sites/$siteId/deploys")
            .header("Authorization", "Bearer $token")
            .post(zipBytes.toRequestBody(ZIP_MEDIA_TYPE))
            .build()

        httpClient.newCall(deployReq).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Netlify upload failed: HTTP ${resp.code}")
            }
            val json = JSONObject(bodyStr)
            val liveUrl = json.optString("ssl_url")
                .ifBlank { json.optString("url") }
                .ifBlank { defaultUrl }
            DeployResult(
                provider = DeployProvider.NETLIFY,
                liveUrl = liveUrl,
                message = "Deployed ${files.size} file(s) to Netlify.",
                deploymentId = json.optString("id")
            )
        }
    }

    private fun deployToGitHubPages(
        staticDir: File,
        ownerRepo: String,
        branch: String,
        token: String,
        onProgress: (String) -> Unit
    ): Result<DeployResult> = runCatching {
        val cleanRepo = ownerRepo.trim().removePrefix("https://github.com/").removeSuffix(".git").trim('/')
        require(cleanRepo.contains('/') && cleanRepo.split('/').size == 2) {
            "Enter GitHub repository as owner/repo (e.g. alice/my-site)."
        }
        val (owner, repo) = cleanRepo.split('/')
        val files = collectDeployFiles(staticDir)
        require(files.isNotEmpty()) { "No deployable files found in project." }

        onProgress("Publishing files to $cleanRepo ($branch)...")
        val targetBranch = branch.ifBlank { "gh-pages" }

        // Ensure branch exists or fetch current HEAD SHA
        val existingRefSha = fetchBranchSha(owner, repo, targetBranch, token)
        if (existingRefSha == null) {
            val defaultBranch = fetchDefaultBranch(owner, repo, token)
            val baseSha = fetchBranchSha(owner, repo, defaultBranch, token)
                ?: throw IllegalStateException("Could not read base branch '$defaultBranch' on $cleanRepo.")
            createBranch(owner, repo, targetBranch, baseSha, token)
        }

        // Upload each file via GitHub Contents API (clean, pure HTTPS, zero temp disk clutter)
        val limitedFiles = files.take(50)
        for ((index, pair) in limitedFiles.withIndex()) {
            val (relPath, bytes) = pair
            onProgress("Uploading ${index + 1}/${limitedFiles.size}: $relPath")
            upsertGitHubFile(owner, repo, targetBranch, relPath, bytes, token)
        }

        // Best-effort enable GitHub Pages on target branch
        onProgress("Enabling GitHub Pages...")
        enableGitHubPages(owner, repo, targetBranch, token)

        val liveUrl = "https://${owner.lowercase()}.github.io/$repo/"
        DeployResult(
            provider = DeployProvider.GITHUB_PAGES,
            liveUrl = liveUrl,
            message = "Published ${limitedFiles.size} file(s) to $cleanRepo ($targetBranch). Pages may take ~60s to propagate."
        )
    }

    private fun fetchDefaultBranch(owner: String, repo: String, token: String): String {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("GitHub repo lookup failed: HTTP ${resp.code}")
            JSONObject(body).optString("default_branch", "main").ifBlank { "main" }
        }
    }

    private fun fetchBranchSha(owner: String, repo: String, branch: String, token: String): String? {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/git/ref/heads/$branch")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string().orEmpty()
            runCatching { JSONObject(body).getJSONObject("object").getString("sha") }.getOrNull()
        }
    }

    private fun createBranch(owner: String, repo: String, branch: String, sha: String, token: String) {
        val payload = JSONObject()
            .put("ref", "refs/heads/$branch")
            .put("sha", sha)
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/git/refs")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 422) {
                throw IllegalStateException("Failed to create branch '$branch': HTTP ${resp.code}")
            }
        }
    }

    private fun upsertGitHubFile(
        owner: String,
        repo: String,
        branch: String,
        relPath: String,
        bytes: ByteArray,
        token: String
    ) {
        val url = "https://api.github.com/repos/$owner/$repo/contents/$relPath"
        val getReq = Request.Builder()
            .url("$url?ref=$branch")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .get()
            .build()
        val existingSha = httpClient.newCall(getReq).execute().use { resp ->
            if (!resp.isSuccessful) null
            else runCatching { JSONObject(resp.body?.string().orEmpty()).optString("sha").takeIf { it.isNotBlank() } }.getOrNull()
        }
        val putPayload = JSONObject()
            .put("message", "Deploy $relPath via CodePilot")
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("branch", branch)
        if (existingSha != null) {
            putPayload.put("sha", existingSha)
        }
        val putReq = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .put(putPayload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(putReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Upload failed for $relPath: HTTP ${resp.code}")
            }
        }
    }

    private fun enableGitHubPages(owner: String, repo: String, branch: String, token: String) {
        val payload = JSONObject().put(
            "source",
            JSONObject().put("branch", branch).put("path", "/")
        )
        val req = Request.Builder()
            .url("https://api.github.com/repos/$owner/$repo/pages")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        // 409 means Pages is already enabled on this repository
        runCatching { httpClient.newCall(req).execute().close() }
    }

    internal fun sanitizeSlug(raw: String): String =
        raw.lowercase()
            .replace(Regex("[^a-z0-9-]+"), "-")
            .trim('-')
            .take(48)

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val ZIP_MEDIA_TYPE = "application/zip".toMediaType()
    }
}
