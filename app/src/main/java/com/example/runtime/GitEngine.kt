package com.example.runtime

import com.example.core.security.KeystoreVault
import com.example.core.security.SecretRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.URIish
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

data class GitStatusSummary(
    val isGitRepo: Boolean,
    val branch: String,
    val modified: List<String>,
    val added: List<String>,
    val untracked: List<String>,
    val removed: List<String>,
    val remoteUrl: String?
) {
    val totalChanges: Int get() = modified.size + added.size + untracked.size + removed.size
}

data class GitCommitItem(
    val shortHash: String,
    val fullHash: String,
    val message: String,
    val author: String,
    val timestampMs: Long
)

/**
 * Pure on-device Git & GitHub engine powered by Eclipse JGit + OkHttp GitHub REST API.
 * Supports init, clone (with URL normalization & public fallback), remote origin setup,
 * GitHub repo creation, status, unified diff, commit, branch create/switch, pull, push,
 * commit history, and revert.
 */
class GitEngine(
    private val vault: KeystoreVault,
    homeDir: File? = null
) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    init {
        // Ensure JGit on Android has a writable user.home so global config lookups never fail
        if (homeDir != null) {
            val currentHome = System.getProperty("user.home")
            if (currentHome.isNullOrBlank() || currentHome == "/" || !File(currentHome).canWrite()) {
                runCatching {
                    val gitHome = File(homeDir, "git_home").apply { mkdirs() }
                    System.setProperty("user.home", gitHome.absolutePath)
                }
            }
        }
    }

    fun hasGitHubToken(): Boolean = vault.hasSecret(GITHUB_PAT_ALIAS)

    fun getGitHubUsername(): String = vault.getSecret(GITHUB_USER_ALIAS).orEmpty()

    fun saveGitHubCredentials(username: String, token: String) {
        if (username.isNotBlank()) {
            vault.storeSecret(GITHUB_USER_ALIAS, username.trim())
        }
        if (token.isNotBlank()) {
            vault.storeSecret(GITHUB_PAT_ALIAS, token.trim())
        }
    }

    fun clearGitHubCredentials() {
        vault.deleteSecret(GITHUB_USER_ALIAS)
        vault.deleteSecret(GITHUB_PAT_ALIAS)
    }

    private fun credentialsProvider(): UsernamePasswordCredentialsProvider? {
        val token = vault.getSecret(GITHUB_PAT_ALIAS)?.takeIf { it.isNotBlank() } ?: return null
        val user = vault.getSecret(GITHUB_USER_ALIAS).orEmpty().ifBlank { "x-access-token" }
        return UsernamePasswordCredentialsProvider(user, token)
    }

    fun normalizeGitUrl(rawUrl: String): String {
        var cleaned = rawUrl.trim()
        if (cleaned.isEmpty()) return ""

        // Convert SSH syntax git@github.com:user/repo(.git) -> https://github.com/user/repo.git
        val sshMatch = Regex("^git@([^:]+):(.+)$").find(cleaned)
        if (sshMatch != null) {
            val host = sshMatch.groupValues[1]
            val path = sshMatch.groupValues[2].trimStart('/')
            cleaned = "https://$host/$path"
        }

        // Convert GitHub shorthand "owner/repo" -> https://github.com/owner/repo.git
        if (!cleaned.contains("://") && Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+(\\.git)?$").matches(cleaned)) {
            cleaned = "https://github.com/$cleaned"
        } else if (!cleaned.startsWith("http://", ignoreCase = true) && !cleaned.startsWith("https://", ignoreCase = true)) {
            if (cleaned.startsWith("github.com/", ignoreCase = true) ||
                cleaned.startsWith("gitlab.com/", ignoreCase = true) ||
                cleaned.startsWith("bitbucket.org/", ignoreCase = true)
            ) {
                cleaned = "https://$cleaned"
            }
        }

        // Strip GitHub browser suffixes like /tree/main or /blob/main/...
        cleaned = cleaned.replace(Regex("/(tree|blob)/.*$"), "")
        cleaned = cleaned.trimEnd('/')

        if ((cleaned.contains("github.com/", ignoreCase = true) || cleaned.contains("gitlab.com/", ignoreCase = true)) &&
            !cleaned.endsWith(".git", ignoreCase = true)
        ) {
            cleaned = "$cleaned.git"
        }
        return cleaned
    }

    suspend fun initRepo(dir: File): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Git.init().setDirectory(dir).call().use { git ->
                "Initialized Git repository on branch '${git.repository.branch}'"
            }
        }
    }

    suspend fun cloneRepo(remoteUrl: String, destDir: File): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeGitUrl(remoteUrl)
            require(normalized.startsWith("https://") || normalized.startsWith("http://")) {
                "Enter a valid GitHub repo (e.g. https://github.com/user/repo or user/repo)."
            }
            require(!normalized.equals("https://github.com", ignoreCase = true) &&
                !normalized.equals("https://github.com.git", ignoreCase = true) &&
                normalized.removePrefix("https://").removePrefix("http://").count { it == '/' } >= 2
            ) {
                "Enter the full repository URL including owner and repo name (e.g. https://github.com/owner/repo)."
            }

            destDir.parentFile?.mkdirs()
            if (destDir.exists() && destDir.listFiles().isNullOrEmpty()) {
                destDir.delete()
            }

            val creds = credentialsProvider()
            val token = vault.getSecret(GITHUB_PAT_ALIAS)

            fun runClone(useCreds: Boolean): String {
                val cmd = Git.cloneRepository()
                    .setURI(normalized)
                    .setDirectory(destDir)
                    .setTimeout(45)
                if (useCreds && creds != null) {
                    cmd.setCredentialsProvider(creds)
                }
                return cmd.call().use { git ->
                    "Cloned into ${destDir.name} (branch ${git.repository.branch})"
                }
            }

            try {
                runClone(useCreds = creds != null)
            } catch (firstErr: Exception) {
                // Clean partial directory before retry or failure
                runCatching { destDir.deleteRecursively() }
                val msg = firstErr.message.orEmpty()
                val looksLikeAuthError = msg.contains("not authorized", ignoreCase = true) ||
                    msg.contains("401", ignoreCase = true) ||
                    msg.contains("authentication", ignoreCase = true) ||
                    msg.contains("credentials", ignoreCase = true)
                // If user had a stale token saved and tried cloning a public repo, retry anonymously
                if (creds != null && looksLikeAuthError) {
                    try {
                        runClone(useCreds = false)
                    } catch (retryErr: Exception) {
                        runCatching { destDir.deleteRecursively() }
                        val safeMsg = SecretRedactor.redact(retryErr.message ?: "Clone failed", listOfNotNull(token))
                        throw IllegalStateException("Clone failed (check URL or GitHub token for private repos): $safeMsg", retryErr)
                    }
                } else {
                    val safeMsg = SecretRedactor.redact(firstErr.message ?: "Clone failed", listOfNotNull(token))
                    throw IllegalStateException(safeMsg, firstErr)
                }
            }
        }
    }

    suspend fun setRemoteOrigin(dir: File, rawUrl: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeGitUrl(rawUrl)
            require(normalized.startsWith("https://") || normalized.startsWith("http://")) {
                "Enter a valid GitHub URL (e.g. https://github.com/user/repo or user/repo)."
            }
            Git.open(dir).use { git ->
                val existingRemotes = git.remoteList().call().map { it.name }
                if ("origin" in existingRemotes) {
                    git.remoteSetUrl()
                        .setRemoteName("origin")
                        .setRemoteUri(URIish(normalized))
                        .call()
                } else {
                    git.remoteAdd()
                        .setName("origin")
                        .setUri(URIish(normalized))
                        .call()
                }
                val cfg = git.repository.config
                val branch = git.repository.branch
                if (!branch.isNullOrBlank()) {
                    cfg.setString("branch", branch, "remote", "origin")
                    cfg.setString("branch", branch, "merge", "refs/heads/$branch")
                }
                cfg.save()
                "Linked remote origin -> $normalized"
            }
        }
    }

    suspend fun createGitHubRepository(
        repoName: String,
        description: String = "",
        isPrivate: Boolean = false
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val token = vault.getSecret(GITHUB_PAT_ALIAS)?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException(
                    if (vault.hasDecryptionError(GITHUB_PAT_ALIAS)) {
                        "Your saved GitHub token could not be decrypted because Android Keystore was reset. Please re-enter your GitHub PAT in Settings."
                    } else {
                        "Connect your GitHub account (Personal Access Token) first."
                    }
                )
            val cleanName = repoName.trim().replace(Regex("[^A-Za-z0-9._-]"), "-")
            require(cleanName.isNotBlank()) { "Repository name cannot be empty." }

            val bodyJson = JSONObject()
                .put("name", cleanName)
                .put("description", description.trim())
                .put("private", isPrivate)
                .put("auto_init", false)

            val request = Request.Builder()
                .url("https://api.github.com/user/repos")
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "CodePilot-Android")
                .build()

            httpClient.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optString("message") }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: "HTTP ${resp.code}"
                    throw IllegalStateException(
                        SecretRedactor.redact("GitHub API error: $errMsg", listOf(token))
                    )
                }
                val root = JSONObject(raw)
                // Also capture GitHub login if username wasn't saved yet
                val ownerLogin = root.optJSONObject("owner")?.optString("login").orEmpty()
                if (ownerLogin.isNotBlank() && getGitHubUsername().isBlank()) {
                    vault.storeSecret(GITHUB_USER_ALIAS, ownerLogin)
                }
                root.optString("clone_url").ifBlank {
                    throw IllegalStateException("GitHub did not return a clone URL.")
                }
            }
        }
    }

    suspend fun verifyGitHubToken(token: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanToken = token.trim()
            require(cleanToken.isNotBlank()) { "Token cannot be empty." }
            val request = Request.Builder()
                .url("https://api.github.com/user")
                .get()
                .header("Authorization", "Bearer $cleanToken")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "CodePilot-Android")
                .build()
            httpClient.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("GitHub token rejected (HTTP ${resp.code}).")
                }
                JSONObject(raw).optString("login").ifBlank { "github-user" }
            }
        }
    }

    suspend fun status(dir: File): GitStatusSummary = withContext(Dispatchers.IO) {
        val gitDir = File(dir, ".git")
        if (!gitDir.exists()) {
            return@withContext GitStatusSummary(
                isGitRepo = false,
                branch = "Not initialized",
                modified = emptyList(),
                added = emptyList(),
                untracked = emptyList(),
                removed = emptyList(),
                remoteUrl = null
            )
        }
        runCatching {
            Git.open(dir).use { git ->
                val st = git.status().call()
                val remote = git.repository.config.getString("remote", "origin", "url")
                GitStatusSummary(
                    isGitRepo = true,
                    branch = git.repository.branch ?: "HEAD",
                    modified = (st.modified + st.changed).distinct().sorted(),
                    added = st.added.sorted(),
                    untracked = st.untracked.sorted(),
                    removed = (st.removed + st.missing).distinct().sorted(),
                    remoteUrl = remote
                )
            }
        }.getOrElse {
            GitStatusSummary(false, "Error", emptyList(), emptyList(), emptyList(), emptyList(), null)
        }
    }

    suspend fun diff(dir: File): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Git.open(dir).use { git ->
                val out = ByteArrayOutputStream()
                git.diff()
                    .setOutputStream(out)
                    .call()
                val text = out.toString(Charsets.UTF_8.name())
                text.ifBlank { "Working tree matches index (no unstaged tracked diffs)." }
            }
        }
    }

    suspend fun commitAll(
        dir: File,
        message: String,
        authorName: String? = null,
        authorEmail: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            require(message.isNotBlank()) { "Commit message cannot be empty." }
            val savedUser = getGitHubUsername()
            val finalName = authorName?.takeIf { it.isNotBlank() } ?: savedUser.ifBlank { "CodePilot User" }
            val finalEmail = authorEmail?.takeIf { it.isNotBlank() }
                ?: if (savedUser.isNotBlank()) "$savedUser@users.noreply.github.com" else "dev@codepilot.local"

            Git.open(dir).use { git ->
                git.add().addFilepattern(".").call()
                git.add().setUpdate(true).addFilepattern(".").call()
                val rev = git.commit()
                    .setMessage(message.trim())
                    .setAuthor(PersonIdent(finalName, finalEmail))
                    .setCommitter(PersonIdent(finalName, finalEmail))
                    .call()
                "Committed ${rev.name.take(7)}: ${rev.shortMessage}"
            }
        }
    }

    suspend fun listBranches(dir: File): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            Git.open(dir).use { git ->
                git.branchList().call().map { it.name.removePrefix("refs/heads/") }.sorted()
            }
        }
    }

    suspend fun createAndCheckoutBranch(dir: File, branchName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = branchName.trim().replace(" ", "-")
            require(clean.isNotBlank()) { "Branch name cannot be empty." }
            Git.open(dir).use { git ->
                git.checkout().setCreateBranch(true).setName(clean).call()
                "Switched to new branch '$clean'"
            }
        }
    }

    suspend fun checkoutBranch(dir: File, branchName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Git.open(dir).use { git ->
                git.checkout().setName(branchName.trim()).call()
                "Switched to branch '$branchName'"
            }
        }
    }

    suspend fun log(dir: File, maxCount: Int = 25): Result<List<GitCommitItem>> = withContext(Dispatchers.IO) {
        runCatching {
            Git.open(dir).use { git ->
                git.log().setMaxCount(maxCount).call().map { rev ->
                    GitCommitItem(
                        shortHash = rev.name.take(7),
                        fullHash = rev.name,
                        message = rev.shortMessage,
                        author = rev.authorIdent?.name ?: "Unknown",
                        timestampMs = rev.commitTime.toLong() * 1000L
                    )
                }
            }
        }
    }

    suspend fun pull(dir: File): Result<String> = withContext(Dispatchers.IO) {
        val token = vault.getSecret(GITHUB_PAT_ALIAS)
        runCatching {
            Git.open(dir).use { git ->
                val remoteUrl = git.repository.config.getString("remote", "origin", "url")
                require(!remoteUrl.isNullOrBlank()) {
                    "No GitHub remote linked yet. Tap 'Link Repo' first."
                }
                val branch = git.repository.branch ?: "main"
                val cmd = git.pull()
                    .setRemote("origin")
                    .setRemoteBranchName(branch)
                    .setTimeout(45)
                val creds = credentialsProvider()
                if (creds == null && vault.hasDecryptionError(GITHUB_PAT_ALIAS)) {
                    throw IllegalStateException(
                        "Your saved GitHub token could not be decrypted because Android Keystore was reset. Please re-enter your GitHub PAT in Settings."
                    )
                }
                creds?.let { cmd.setCredentialsProvider(it) }
                val res = cmd.call()
                if (res.isSuccessful) "Pulled '$branch' from origin." else "Pull finished with conflicts or warnings."
            }
        }.recoverCatching { err ->
            val safeMsg = SecretRedactor.redact(err.message ?: "Git pull failed.", listOfNotNull(token))
            throw IllegalStateException(safeMsg)
        }
    }

    suspend fun push(dir: File): Result<String> = withContext(Dispatchers.IO) {
        val token = vault.getSecret(GITHUB_PAT_ALIAS)
        runCatching {
            Git.open(dir).use { git ->
                val remoteUrl = git.repository.config.getString("remote", "origin", "url")
                require(!remoteUrl.isNullOrBlank()) {
                    "No GitHub remote linked yet. Tap 'Link Repo' or 'New Repo' first."
                }
                val branch = git.repository.branch ?: "main"
                val cmd = git.push()
                    .setRemote("origin")
                    .setRefSpecs(RefSpec("refs/heads/$branch:refs/heads/$branch"))
                    .setTimeout(45)
                val creds = credentialsProvider()
                if (creds == null && vault.hasDecryptionError(GITHUB_PAT_ALIAS)) {
                    throw IllegalStateException(
                        "Your saved GitHub token could not be decrypted because Android Keystore was reset. Please re-enter your GitHub PAT in Settings."
                    )
                }
                creds?.let { cmd.setCredentialsProvider(it) }
                val results = cmd.call()
                val rejected = results.flatMap { it.remoteUpdates }.filter { upd ->
                    upd.status != RemoteRefUpdate.Status.OK && upd.status != RemoteRefUpdate.Status.UP_TO_DATE
                }
                if (rejected.isNotEmpty()) {
                    val details = rejected.joinToString("; ") { "${it.status}: ${it.message.orEmpty()}" }
                    throw IllegalStateException("Push rejected ($details)")
                }
                // Save upstream tracking after successful push
                val cfg = git.repository.config
                cfg.setString("branch", branch, "remote", "origin")
                cfg.setString("branch", branch, "merge", "refs/heads/$branch")
                cfg.save()
                "Pushed '$branch' to GitHub successfully."
            }
        }.recoverCatching { err ->
            val safeMsg = SecretRedactor.redact(err.message ?: "Git push failed.", listOfNotNull(token))
            throw IllegalStateException(safeMsg)
        }
    }

    suspend fun revertCommit(dir: File, commitHash: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Git.open(dir).use { git ->
                val objId = git.repository.resolve(commitHash)
                    ?: throw IllegalArgumentException("Commit '$commitHash' not found.")
                val rev = git.revert().include(objId).call()
                if (rev != null) "Reverted commit ${commitHash.take(7)} (new commit ${rev.name.take(7)})."
                else "Revert stopped due to merge conflict."
            }
        }
    }

    suspend fun discardWorkingChanges(dir: File): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            Git.open(dir).use { git ->
                git.checkout().setAllPaths(true).call()
                "Discarded unstaged working tree changes."
            }
        }
    }

    companion object {
        const val GITHUB_USER_ALIAS = "git_github_username"
        const val GITHUB_PAT_ALIAS = "git_github_pat"
    }
}
