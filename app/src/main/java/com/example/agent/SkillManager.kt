package com.example.agent

import com.example.core.security.KeystoreVault
import com.example.data.local.SkillEntity
import com.example.runtime.GitEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SkillValidationReport(
    val isValid: Boolean,
    val parsedName: String,
    val parsedDescription: String,
    val notes: String
)

data class GitHubRawSkillCoordinates(
    val owner: String,
    val repo: String,
    val branch: String,
    val skillFilePath: String
) {
    val skillFolderPath: String
        get() = skillFilePath.substringBeforeLast('/', "")
}

/**
 * Validates, downloads (from GitHub repos/folders/raw files, skills.sh, npx skills add commands,
 * or direct Markdown URLs), bundles companion skill files (references/, rules/, templates/, scripts/),
 * and composes SKILL.md playbooks.
 * Strictly rejects raw HTML webpages and confines all local skill file reads/writes inside skillsStorageDir.
 */
class SkillManager(
    private val vault: KeystoreVault? = null,
    private val skillsStorageDir: File? = null
) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun isHtmlDocument(content: String): Boolean {
        val sample = content.trimStart().take(1500).lowercase()
        if (sample.isEmpty()) return false
        return sample.startsWith("<!doctype html") ||
            sample.startsWith("<html") ||
            (sample.contains("<head>") && (sample.contains("<meta") || sample.contains("<link") || sample.contains("<script"))) ||
            (sample.contains("<html") && sample.contains("</html>"))
    }

    fun validateSkillMarkdown(markdown: String, fallbackName: String = "Untitled Skill"): SkillValidationReport {
        val trimmed = markdown.trim()
        if (trimmed.isEmpty()) {
            return SkillValidationReport(false, fallbackName, "", "SKILL.md content is empty.")
        }
        if (isHtmlDocument(trimmed)) {
            return SkillValidationReport(
                isValid = false,
                parsedName = fallbackName,
                parsedDescription = "",
                notes = "Fetched content is an HTML webpage, not a Markdown SKILL.md file."
            )
        }

        var name = fallbackName
        var description = ""
        val warnings = mutableListOf<String>()

        if (trimmed.startsWith("---")) {
            val endIdx = trimmed.indexOf("---", startIndex = 3)
            if (endIdx > 3) {
                val frontmatter = trimmed.substring(3, endIdx)
                frontmatter.lines().forEach { line ->
                    val clean = line.trim()
                    if (clean.startsWith("name:", ignoreCase = true)) {
                        val v = clean.substringAfter(":").trim().trim('"', '\'')
                        if (v.isNotBlank()) name = v
                    } else if (clean.startsWith("description:", ignoreCase = true)) {
                        val v = clean.substringAfter(":").trim().trim('"', '\'')
                        if (v.isNotBlank()) description = v
                    }
                }
            } else {
                warnings.add("Unclosed YAML frontmatter delimiter '---'.")
            }
        } else {
            val heading = trimmed.lines().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
            if (!heading.isNullOrBlank()) name = heading
        }

        if (description.isBlank()) {
            description = trimmed.lines()
                .firstOrNull { it.isNotBlank() && !it.startsWith("---") && !it.startsWith("#") && !it.contains(":") }
                ?.take(140) ?: "Custom SKILL.md instructions"
        }

        val hasShellFences = Regex("```(bash|sh|shell|zsh)", RegexOption.IGNORE_CASE).containsMatchIn(trimmed)
        if (hasShellFences) {
            warnings.add("Contains shell snippets (strictly passive — never auto-executed by CodePilot).")
        }

        val valid = name.isNotBlank() && trimmed.length >= 4
        val note = if (!valid) {
            "Skill requires a valid name and instructions."
        } else if (warnings.isEmpty()) {
            "Valid SKILL.md frontmatter and Markdown instructions."
        } else {
            warnings.joinToString(" ")
        }

        return SkillValidationReport(
            isValid = valid,
            parsedName = name.ifBlank { fallbackName },
            parsedDescription = description,
            notes = note
        )
    }

    /**
     * Imports one or more real SKILL.md playbooks (plus their companion reference/rule/template files
     * when hosted in a GitHub repository) from any supported format:
     * - Direct raw URL: https://raw.githubusercontent.com/owner/repo/main/path/SKILL.md
     * - GitHub blob URL: https://github.com/owner/repo/blob/main/path/SKILL.md
     * - GitHub folder URL: https://github.com/owner/repo/tree/main/skills/my-skill
     * - GitHub repo URL or shorthand: https://github.com/owner/repo or owner/repo
     * - skills.sh URL: https://skills.sh/owner/repo[/skill-name]
     * - CLI snippet: npx skills add owner/repo [--skill name]
     */
    suspend fun importSkillsFromSource(
        rawInput: String,
        scope: String = "GLOBAL",
        projectId: String? = null,
        skillNameFilter: String? = null
    ): Result<List<SkillEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = parseSkillSourceInput(rawInput, skillNameFilter)
            val resolvedSkills = mutableListOf<SkillEntity>()

            when (parsed) {
                is ParsedSkillSource.DirectFileUrl -> {
                    val body = fetchTextStrictMarkdown(parsed.url)
                    val fallback = parsed.url.substringAfterLast('/').removeSuffix(".md").ifBlank { "Imported Skill" }
                    val entity = buildValidatedSkillEntity(body, fallback, parsed.url, scope, projectId)
                    parseGitHubRawCoordinates(parsed.url)?.let { coords ->
                        runCatching { downloadCompanionFilesForSkill(entity.id, coords) }
                    }
                    resolvedSkills.add(entity)
                }

                is ParsedSkillSource.GitHubRepo -> {
                    val owner = parsed.owner
                    val repo = parsed.repo
                    val branch = parsed.branch ?: fetchDefaultBranch(owner, repo)
                    val subPath = parsed.subPath.trim('/')
                    val filter = parsed.skillFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

                    var selectedSkillPath: String? = null
                    var cachedTreePaths: List<String>? = null

                    // 1. If user pointed to a specific folder (e.g. /tree/main/skills/react), try SKILL.md directly first
                    if (subPath.isNotEmpty()) {
                        val directCandidates = listOf(
                            "$subPath/SKILL.md",
                            "$subPath/skill.md",
                            "$subPath/README.md"
                        )
                        for (relPath in directCandidates) {
                            val rawUrl = buildRawGitHubUrl(owner, repo, branch, relPath)
                            val body = runCatching { fetchTextStrictMarkdown(rawUrl) }.getOrNull()
                            if (body != null) {
                                val folderFallback = subPath.substringAfterLast('/').ifBlank { repo }
                                resolvedSkills.add(buildValidatedSkillEntity(body, folderFallback, rawUrl, scope, projectId))
                                selectedSkillPath = relPath
                                break
                            }
                        }
                    }

                    // 2. When importing a repo root URL without a filter, check root SKILL.md FIRST so we import ONLY the primary skill
                    if (resolvedSkills.isEmpty() && subPath.isEmpty() && filter == null) {
                        for (rootCandidate in listOf("SKILL.md", "skill.md")) {
                            val rawUrl = buildRawGitHubUrl(owner, repo, branch, rootCandidate)
                            val body = runCatching { fetchTextStrictMarkdown(rawUrl) }.getOrNull()
                            if (body != null) {
                                resolvedSkills.add(buildValidatedSkillEntity(body, repo, rawUrl, scope, projectId))
                                selectedSkillPath = rootCandidate
                                break
                            }
                        }
                    }

                    // 3. Otherwise discover SKILL.md paths in the repo and pick the single best primary match
                    if (resolvedSkills.isEmpty()) {
                        val allRepoBlobs = fetchRepoBlobPaths(owner, repo, branch)
                        cachedTreePaths = allRepoBlobs
                        val discoveredPaths = filterSkillMarkdownPaths(allRepoBlobs, subPath, filter)
                        val selectedPath = selectPrimarySkillPath(discoveredPaths, repo, filter)
                        if (selectedPath == null) {
                            val fallbackPaths = buildList {
                                if (filter != null) {
                                    add("skills/$filter/SKILL.md")
                                    add("$filter/SKILL.md")
                                    add(".claude/skills/$filter/SKILL.md")
                                }
                                add("skills/$repo/SKILL.md")
                                add("SKILL.md")
                                add("skill.md")
                            }
                            for (relPath in fallbackPaths) {
                                val rawUrl = buildRawGitHubUrl(owner, repo, branch, relPath)
                                val body = runCatching { fetchTextStrictMarkdown(rawUrl) }.getOrNull()
                                if (body != null) {
                                    val fallbackName = relPath.substringBeforeLast('/', repo).substringAfterLast('/').ifBlank { repo }
                                    resolvedSkills.add(buildValidatedSkillEntity(body, fallbackName, rawUrl, scope, projectId))
                                    selectedSkillPath = relPath
                                    break
                                }
                            }
                        } else {
                            val rawUrl = buildRawGitHubUrl(owner, repo, branch, selectedPath)
                            val body = runCatching { fetchTextStrictMarkdown(rawUrl) }.getOrNull()
                            if (body != null) {
                                val parentFolder = selectedPath.substringBeforeLast('/', "")
                                val fallbackName = parentFolder.substringAfterLast('/').ifBlank { repo }
                                resolvedSkills.add(buildValidatedSkillEntity(body, fallbackName, rawUrl, scope, projectId))
                                selectedSkillPath = selectedPath
                            }
                        }
                    }

                    if (resolvedSkills.isEmpty()) {
                        val hint = if (filter != null) " matching '$filter'" else ""
                        throw IllegalStateException(
                            "No valid SKILL.md file found in $owner/$repo$hint. Make sure the repository is public (or connect GitHub in Settings) and contains a SKILL.md file."
                        )
                    }

                    // Bundle companion files (references/, rules/, templates/, docs/, scripts/, etc.) from the skill's folder
                    val primaryEntity = resolvedSkills.first()
                    val resolvedRelPath = selectedSkillPath
                    if (resolvedRelPath != null) {
                        runCatching {
                            downloadCompanionFilesForSkill(
                                skillId = primaryEntity.id,
                                coords = GitHubRawSkillCoordinates(owner, repo, branch, resolvedRelPath),
                                preloadedRepoBlobs = cachedTreePaths
                            )
                        }
                    }
                }
            }

            resolvedSkills.distinctBy { it.name.trim().lowercase() }
        }
    }

    /**
     * For skills installed prior to companion-file bundling (or when re-syncing),
     * automatically downloads sibling/subfolder companion files once from the skill's GitHub source repo.
     */
    suspend fun hydrateCompanionFilesIfNeeded(skill: SkillEntity): List<String> = withContext(Dispatchers.IO) {
        val baseDir = skillBundleDir(skill.id) ?: return@withContext emptyList()
        val marker = File(baseDir, HYDRATED_MARKER)
        if (!marker.exists()) {
            val coords = parseGitHubRawCoordinates(skill.sourceLabel)
            if (coords != null) {
                runCatching { downloadCompanionFilesForSkill(skill.id, coords) }
            }
        }
        listSkillFiles(skill)
    }

    fun listSkillFiles(skill: SkillEntity): List<String> {
        val baseDir = skillBundleDir(skill.id) ?: return emptyList()
        if (!baseDir.exists() || !baseDir.isDirectory) return emptyList()
        val rootCanonical = baseDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        return baseDir.walkTopDown()
            .filter { it.isFile && it.name != HYDRATED_MARKER }
            .mapNotNull { file ->
                val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return@mapNotNull null
                if (!canonical.startsWith(rootCanonical)) return@mapNotNull null
                canonical.removePrefix(rootCanonical).replace(File.separatorChar, '/')
            }
            .sorted()
            .toList()
    }

    /**
     * Reads SKILL.md (full, untruncated) or any companion file referenced by a Skill.
     * Checks local bundled files first; if not yet cached locally and the Skill originated from a GitHub repo,
     * safely fetches the referenced file from that same GitHub repository (skill folder first, then repo root)
     * and caches it locally inside the skill bundle directory.
     */
    suspend fun readSkillFile(skill: SkillEntity, requestedPath: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanReq = sanitizeRelativeSkillPath(requestedPath)
            if (cleanReq.isEmpty() || cleanReq.equals("SKILL.md", ignoreCase = true) || cleanReq.equals("skill.md", ignoreCase = true)) {
                return@runCatching skill.markdownContent
            }

            // 1. Exact local match inside confined skill bundle directory
            val baseDir = skillBundleDir(skill.id)
            if (baseDir != null && baseDir.exists()) {
                resolveConfinedSkillFile(baseDir, cleanReq)?.takeIf { it.exists() && it.isFile }?.let { file ->
                    return@runCatching file.readText()
                }
                // Case-insensitive or suffix match among bundled files
                val localFiles = listSkillFiles(skill)
                val fuzzy = localFiles.firstOrNull { it.equals(cleanReq, ignoreCase = true) }
                    ?: localFiles.firstOrNull { it.endsWith("/$cleanReq", ignoreCase = true) }
                if (fuzzy != null) {
                    resolveConfinedSkillFile(baseDir, fuzzy)?.takeIf { it.exists() && it.isFile }?.let { file ->
                        return@runCatching file.readText()
                    }
                }
            }

            // 2. Live-fetch from the skill's own GitHub source repository (confined to the skill's origin repo)
            val coords = parseGitHubRawCoordinates(skill.sourceLabel)
            if (coords != null) {
                val repoCandidates = buildList {
                    if (coords.skillFolderPath.isNotEmpty()) {
                        add("${coords.skillFolderPath}/$cleanReq")
                    }
                    add(cleanReq)
                }.distinct()

                for (repoRelPath in repoCandidates) {
                    val rawUrl = buildRawGitHubUrl(coords.owner, coords.repo, coords.branch, repoRelPath)
                    val fetched = runCatching { fetchTextStrictMarkdown(rawUrl) }.getOrNull()
                    if (fetched != null) {
                        if (baseDir != null) {
                            runCatching {
                                val cacheTarget = resolveConfinedSkillFile(baseDir, cleanReq)
                                if (cacheTarget != null) {
                                    cacheTarget.parentFile?.mkdirs()
                                    cacheTarget.writeText(fetched)
                                }
                            }
                        }
                        return@runCatching fetched
                    }
                }
            }

            throw IllegalStateException(
                "Skill file '$cleanReq' was not found in skill '${skill.name}'${if (coords != null) " or its source repo (${coords.owner}/${coords.repo})" else ""}."
            )
        }
    }

    fun migrateCompanionFiles(fromSkillId: String, toSkillId: String) {
        if (fromSkillId == toSkillId) return
        val fromDir = skillBundleDir(fromSkillId) ?: return
        val toDir = skillBundleDir(toSkillId) ?: return
        if (!fromDir.exists()) return
        runCatching {
            if (toDir.exists()) toDir.deleteRecursively()
            toDir.parentFile?.mkdirs()
            if (!fromDir.renameTo(toDir)) {
                fromDir.copyRecursively(toDir, overwrite = true)
                fromDir.deleteRecursively()
            }
        }
    }

    fun deleteCompanionFiles(skillId: String) {
        val dir = skillBundleDir(skillId) ?: return
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
        }
    }

    internal fun parseGitHubRawCoordinates(sourceUrl: String): GitHubRawSkillCoordinates? {
        val normalized = normalizeGitHubRawUrl(McpOAuthManager.sanitizeEndpointUrl(sourceUrl))
        val regex = Regex(
            "^https://raw\\.githubusercontent\\.com/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)/([^/]+)/(.+)$",
            RegexOption.IGNORE_CASE
        )
        val m = regex.matchEntire(normalized) ?: return null
        return GitHubRawSkillCoordinates(
            owner = m.groupValues[1],
            repo = m.groupValues[2],
            branch = m.groupValues[3],
            skillFilePath = m.groupValues[4].trim('/')
        )
    }

    private fun downloadCompanionFilesForSkill(
        skillId: String,
        coords: GitHubRawSkillCoordinates,
        preloadedRepoBlobs: List<String>? = null
    ) {
        val baseDir = skillBundleDir(skillId) ?: return
        baseDir.mkdirs()

        val skillFolder = coords.skillFolderPath
        val repoBlobs = preloadedRepoBlobs ?: fetchRepoBlobPaths(coords.owner, coords.repo, coords.branch)

        val candidateRelPaths = if (skillFolder.isNotEmpty()) {
            val prefix = "$skillFolder/"
            repoBlobs.filter { path ->
                path.startsWith(prefix, ignoreCase = true) &&
                    !path.equals(coords.skillFilePath, ignoreCase = true) &&
                    isCompanionTextFile(path)
            }.map { it.substring(prefix.length) to it }
        } else {
            // Root-level skill: bundle standard companion directories only (references/, rules/, docs/, templates/, scripts/, examples/, schemas/)
            val rootCompanionDirs = setOf("references", "rules", "docs", "templates", "scripts", "examples", "schemas", "resources", "prompts")
            repoBlobs.filter { path ->
                val topDir = path.substringBefore('/', "").lowercase()
                topDir in rootCompanionDirs && isCompanionTextFile(path)
            }.map { it to it }
        }.take(MAX_COMPANION_FILES)

        for ((localRel, repoPath) in candidateRelPaths) {
            val cleanLocal = sanitizeRelativeSkillPath(localRel)
            if (cleanLocal.isEmpty()) continue
            val target = resolveConfinedSkillFile(baseDir, cleanLocal) ?: continue
            val rawUrl = buildRawGitHubUrl(coords.owner, coords.repo, coords.branch, repoPath)
            val content = runCatching { fetchTextStrictMarkdown(rawUrl) }.getOrNull() ?: continue
            if (content.length <= MAX_COMPANION_FILE_CHARS) {
                target.parentFile?.mkdirs()
                target.writeText(content)
            }
        }

        runCatching { File(baseDir, HYDRATED_MARKER).writeText(System.currentTimeMillis().toString()) }
    }

    private fun isCompanionTextFile(path: String): Boolean {
        val lower = path.lowercase()
        val segments = lower.split('/')
        if (segments.any { it in setOf("node_modules", ".git", "dist", "build", "target", "__pycache__") }) return false
        val ext = lower.substringAfterLast('.', "")
        return ext in COMPANION_TEXT_EXTENSIONS
    }

    private fun skillBundleDir(skillId: String): File? {
        val root = skillsStorageDir ?: return null
        val safeId = skillId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { return null }
        val dir = File(root, safeId)
        val rootCanonical = root.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return null
        if (!dirCanonical.startsWith(rootCanonical)) return null
        return dir
    }

    private fun resolveConfinedSkillFile(baseDir: File, sanitizedRelPath: String): File? {
        if (sanitizedRelPath.isEmpty()) return null
        val target = File(baseDir, sanitizedRelPath)
        val baseCanonical = baseDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val targetCanonical = runCatching { target.canonicalPath }.getOrNull() ?: return null
        if (!targetCanonical.startsWith(baseCanonical)) return null
        return target
    }

    internal fun sanitizeRelativeSkillPath(rawPath: String): String {
        val normalized = rawPath.trim()
            .replace('\\', '/')
            .removePrefix("./")
            .trimStart('/')
        if (normalized.isEmpty() || normalized.contains('\u0000')) return ""
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) {
            throw IllegalArgumentException("Invalid relative skill path: '$rawPath'")
        }
        return segments.joinToString("/")
    }

    internal fun selectPrimarySkillPath(
        discoveredPaths: List<String>,
        repoName: String,
        filter: String?
    ): String? {
        if (discoveredPaths.isEmpty()) return null
        val cleanFilter = filter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val cleanRepo = repoName.trim().lowercase()

        fun isInternalPath(path: String): Boolean {
            val segments = path.lowercase().split('/')
            return segments.any { seg ->
                seg.startsWith(".") || seg == "test" || seg == "tests" || seg == "__tests__" || seg == "fixtures"
            }
        }

        val publicPaths = discoveredPaths.filterNot(::isInternalPath)
        val pool = if (cleanFilter != null) {
            val exactPublic = publicPaths.filter {
                val parent = it.substringBeforeLast('/', "").substringAfterLast('/').lowercase()
                parent == cleanFilter
            }
            val exactAny = discoveredPaths.filter {
                val parent = it.substringBeforeLast('/', "").substringAfterLast('/').lowercase()
                parent == cleanFilter
            }
            val partialPublic = publicPaths.filter { it.lowercase().contains(cleanFilter) }
            val partialAny = discoveredPaths.filter { it.lowercase().contains(cleanFilter) }
            exactPublic.ifEmpty { exactAny }.ifEmpty { partialPublic }.ifEmpty { partialAny }
        } else {
            publicPaths.ifEmpty { discoveredPaths }
        }

        if (pool.isEmpty()) return null

        pool.firstOrNull { !it.contains('/') }?.let { return it }
        pool.firstOrNull {
            val parent = it.substringBeforeLast('/', "").substringAfterLast('/').lowercase()
            parent == cleanRepo
        }?.let { return it }

        return pool.sortedWith(compareBy<String>({ it.count { ch -> ch == '/' } }, { it.length })).first()
    }

    suspend fun importFromGitHubUrl(rawOrRepoUrl: String, scope: String, projectId: String?): Result<SkillEntity> =
        importSkillsFromSource(rawOrRepoUrl, scope, projectId).map { it.first() }

    private sealed class ParsedSkillSource {
        data class DirectFileUrl(val url: String) : ParsedSkillSource()
        data class GitHubRepo(
            val owner: String,
            val repo: String,
            val branch: String? = null,
            val subPath: String = "",
            val skillFilter: String? = null
        ) : ParsedSkillSource()
    }

    private fun parseSkillSourceInput(rawInput: String, extraFilter: String?): ParsedSkillSource {
        var cleaned = rawInput.trim()
        var inlineFilter = extraFilter?.trim()?.takeIf { it.isNotEmpty() }

        // Unwrap Markdown links such as [https://github.com/owner/repo](https://github.com/owner/repo)
        Regex("""\[[^\]]*]\((https?://[^)\s]+)\)""", RegexOption.IGNORE_CASE).find(cleaned)?.groupValues?.getOrNull(1)?.let {
            cleaned = it.trim()
        }

        // Handle pasted CLI commands such as:
        // "npx skills add vercel-labs/agent-skills --skill vercel-react-best-practices"
        if (cleaned.startsWith("npx ", ignoreCase = true) || cleaned.startsWith("skills ", ignoreCase = true)) {
            val tokens = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
            val skillFlagIdx = tokens.indexOfFirst { it == "--skill" || it == "-s" }
            if (skillFlagIdx >= 0 && skillFlagIdx + 1 < tokens.size) {
                inlineFilter = tokens[skillFlagIdx + 1].trim('"', '\'')
            }
            val candidateToken = tokens.firstOrNull { tok ->
                !tok.startsWith("-") &&
                    !tok.equals("npx", true) &&
                    !tok.equals("skills", true) &&
                    !tok.equals("add", true) &&
                    !tok.equals("install", true) &&
                    !tok.equals("-y", true) &&
                    (tok.contains("/") || tok.startsWith("http"))
            }
            if (candidateToken != null) {
                cleaned = candidateToken.trim('"', '\'')
            }
        }

        cleaned = cleaned.trim().trim('<', '>', '"', '\'', '`').trimEnd('.', ',', ';', ')', ']')

        if (cleaned.startsWith("https://raw.githubusercontent.com/", ignoreCase = true)) {
            return ParsedSkillSource.DirectFileUrl(cleaned)
        }

        if (cleaned.startsWith("https://github.com/", ignoreCase = true) && cleaned.contains("/blob/")) {
            return ParsedSkillSource.DirectFileUrl(normalizeGitHubRawUrl(cleaned))
        }

        val skillsShRegex = Regex("^https?://(?:www\\.)?skills\\.sh/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)(?:/([A-Za-z0-9._/-]+))?/?$", RegexOption.IGNORE_CASE)
        skillsShRegex.matchEntire(cleaned)?.let { m ->
            val owner = m.groupValues[1]
            val repo = m.groupValues[2].removeSuffix(".git")
            val skillSlug = m.groupValues[3].trim('/').ifBlank { null }
            return ParsedSkillSource.GitHubRepo(
                owner = owner,
                repo = repo,
                branch = null,
                subPath = "",
                skillFilter = inlineFilter ?: skillSlug
            )
        }

        val ghTreeRegex = Regex("^https?://(?:www\\.)?github\\.com/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)/tree/([^/]+)(?:/(.*))?$", RegexOption.IGNORE_CASE)
        ghTreeRegex.matchEntire(cleaned)?.let { m ->
            return ParsedSkillSource.GitHubRepo(
                owner = m.groupValues[1],
                repo = m.groupValues[2].removeSuffix(".git"),
                branch = m.groupValues[3],
                subPath = m.groupValues[4].trim('/'),
                skillFilter = inlineFilter
            )
        }

        val ghRepoRegex = Regex("^https?://(?:www\\.)?github\\.com/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)(?:\\.git)?/?$", RegexOption.IGNORE_CASE)
        ghRepoRegex.matchEntire(cleaned)?.let { m ->
            return ParsedSkillSource.GitHubRepo(
                owner = m.groupValues[1],
                repo = m.groupValues[2].removeSuffix(".git"),
                branch = null,
                subPath = "",
                skillFilter = inlineFilter
            )
        }

        val shorthandRegex = Regex("^([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)(?:/(.+))?$")
        if (!cleaned.startsWith("http://", true) && !cleaned.startsWith("https://", true)) {
            shorthandRegex.matchEntire(cleaned)?.let { m ->
                return ParsedSkillSource.GitHubRepo(
                    owner = m.groupValues[1],
                    repo = m.groupValues[2].removeSuffix(".git"),
                    branch = null,
                    subPath = m.groupValues[3].trim('/'),
                    skillFilter = inlineFilter
                )
            }
        }

        require(cleaned.startsWith("https://", ignoreCase = true)) {
            "Enter a GitHub repository (owner/repo or https://github.com/owner/repo), skills.sh URL, or raw SKILL.md HTTPS link."
        }
        return ParsedSkillSource.DirectFileUrl(cleaned)
    }

    private fun buildRawGitHubUrl(owner: String, repo: String, branch: String, relativePath: String): String {
        val encodedPath = relativePath.trim('/').split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        return "https://raw.githubusercontent.com/$owner/$repo/$branch/$encodedPath"
    }

    private fun fetchDefaultBranch(owner: String, repo: String): String {
        val req = buildGitHubApiRequest("https://api.github.com/repos/$owner/$repo")
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val json = JSONObject(resp.body?.string().orEmpty())
                    json.optString("default_branch").ifBlank { "main" }
                } else {
                    "main"
                }
            }
        }.getOrDefault("main")
    }

    private fun fetchRepoBlobPaths(owner: String, repo: String, branch: String): List<String> {
        val req = buildGitHubApiRequest("https://api.github.com/repos/$owner/$repo/git/trees/$branch?recursive=1")
        val allBlobs = mutableListOf<String>()
        runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val json = JSONObject(resp.body?.string().orEmpty())
                val tree = json.optJSONArray("tree") ?: JSONArray()
                for (i in 0 until tree.length()) {
                    val item = tree.optJSONObject(i) ?: continue
                    if (item.optString("type") != "blob") continue
                    val path = item.optString("path")
                    if (path.isNotBlank()) allBlobs.add(path)
                }
            }
        }
        return allBlobs
    }

    private fun filterSkillMarkdownPaths(
        allBlobs: List<String>,
        subPath: String,
        filter: String?
    ): List<String> {
        val allPaths = allBlobs.filter { path ->
            val inSub = subPath.isEmpty() ||
                path.startsWith("$subPath/", ignoreCase = true) ||
                path.equals(subPath, ignoreCase = true)
            inSub && path.substringAfterLast('/').equals("SKILL.md", ignoreCase = true)
        }
        if (allPaths.isEmpty()) return emptyList()
        if (filter.isNullOrBlank()) return allPaths

        val exactOrFolderMatches = allPaths.filter { path ->
            val lower = path.lowercase()
            val parentFolder = path.substringBeforeLast('/', "").substringAfterLast('/').lowercase()
            parentFolder == filter || parentFolder.contains(filter) || lower.contains(filter)
        }
        return exactOrFolderMatches.ifEmpty { allPaths }
    }

    private fun fetchTextStrictMarkdown(url: String): String {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "CodePilot-Android")
            .header("Accept", "text/plain, text/markdown, */*")
        val token = vault?.getSecret(GitEngine.GITHUB_PAT_ALIAS)
        if (!token.isNullOrBlank() && (url.contains("githubusercontent.com") || url.contains("api.github.com"))) {
            reqBuilder.header("Authorization", "Bearer $token")
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Download failed (HTTP ${resp.code}) for $url")
            }
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val body = resp.body?.string().orEmpty()
            if (contentType.contains("text/html") || isHtmlDocument(body)) {
                throw IllegalStateException(
                    "URL returned a webpage (HTML) instead of a raw SKILL.md Markdown file. Use a GitHub repo URL, skills.sh link, or raw .md link."
                )
            }
            return body
        }
    }

    private fun buildGitHubApiRequest(url: String): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "CodePilot-Android")
            .header("Accept", "application/vnd.github+json")
        val token = vault?.getSecret(GitEngine.GITHUB_PAT_ALIAS)
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        return builder.build()
    }

    private fun buildValidatedSkillEntity(
        markdown: String,
        fallbackName: String,
        sourceUrl: String,
        scope: String,
        projectId: String?
    ): SkillEntity {
        val report = validateSkillMarkdown(markdown, fallbackName = fallbackName)
        if (!report.isValid) {
            throw IllegalStateException(report.notes)
        }
        return SkillEntity(
            id = UUID.randomUUID().toString(),
            name = report.parsedName,
            description = report.parsedDescription,
            scope = scope,
            projectId = if (scope == "PROJECT") projectId else null,
            sourceLabel = sourceUrl,
            markdownContent = markdown,
            isValid = true,
            validationNotes = report.notes,
            isEnabled = false
        )
    }

    fun normalizeGitHubRawUrl(url: String): String {
        if (url.startsWith("https://raw.githubusercontent.com/")) return url
        if (url.startsWith("https://github.com/") && url.contains("/blob/")) {
            return url.replace("https://github.com/", "https://raw.githubusercontent.com/")
                .replace("/blob/", "/")
        }
        return url
    }

    fun buildExplicitSkillPromptSection(explicitSkills: List<SkillEntity>): String {
        if (explicitSkills.isEmpty()) return ""
        val ordered = explicitSkills.sortedWith(compareBy<SkillEntity>({ it.name.lowercase() }, { it.id }))
        return buildString {
            appendLine("\n## EXPLICITLY INVOKED SKILLS FOR THIS REQUEST (FOLLOW STRICTLY)")
            appendLine("The user explicitly attached the following skill(s) in chat for this task. Apply every rule, workflow, pattern, and methodology directly to the user's current project workspace.")
            appendLine("If a skill references companion docs/rules/templates/contracts/scripts, call `read_skill_file(skill_name, path)` (or `list_skill_files(skill_name)`) to read them automatically — CodePilot can read both locally bundled skill files AND files from the skill's source GitHub repository!")
            ordered.forEach { skill ->
                appendLine("### Invoked Skill: ${skill.name}")
                val coords = parseGitHubRawCoordinates(skill.sourceLabel)
                if (coords != null) {
                    appendLine("Source GitHub repo: ${coords.owner}/${coords.repo} (branch: ${coords.branch}, path: ${coords.skillFilePath})")
                }
                val companionFiles = listSkillFiles(skill).sorted()
                if (companionFiles.isNotEmpty()) {
                    appendLine("Bundled companion files (readable via `read_skill_file`): ${companionFiles.take(25).joinToString(", ")}")
                }
                appendLine(skill.markdownContent.take(16_000))
                if (skill.markdownContent.length > 16_000) {
                    appendLine("...[truncated — call `read_skill_file(skill_name=\"${skill.name}\", path=\"SKILL.md\")` for full text]...")
                }
                appendLine()
            }
        }
    }

    fun buildPromptSection(activeSkills: List<SkillEntity>): String {
        if (activeSkills.isEmpty()) return ""
        val ordered = activeSkills.sortedWith(compareBy<SkillEntity>({ it.name.lowercase() }, { it.id }))
        return buildString {
            appendLine("\n## Active Skills (Always-On Playbooks)")
            ordered.forEach { skill ->
                appendLine("### Skill: ${skill.name}")
                val companionFiles = listSkillFiles(skill).sorted()
                if (companionFiles.isNotEmpty()) {
                    appendLine("Bundled companion files (readable via `read_skill_file`): ${companionFiles.take(15).joinToString(", ")}")
                }
                appendLine(skill.markdownContent.take(8_000))
                appendLine()
            }
        }
    }

    companion object {
        private const val HYDRATED_MARKER = ".hydrated"
        private const val MAX_COMPANION_FILES = 30
        private const val MAX_COMPANION_FILE_CHARS = 200_000
        private val COMPANION_TEXT_EXTENSIONS = setOf(
            "md", "txt", "json", "yaml", "yml", "toml", "xml", "csv",
            "ts", "tsx", "js", "jsx", "mjs", "cjs", "py", "kt", "kts",
            "java", "sh", "bash", "sql", "graphql", "html", "css", "scss", "go", "rs"
        )

        fun defaultStarterSkills(): List<SkillEntity> = listOf(
            SkillEntity(
                id = "skill_clean_code_diffs",
                name = "Minimal Focused Diffs",
                description = "Keep edits surgical, preserve formatting, and verify changes before finishing.",
                scope = "GLOBAL",
                sourceLabel = "Built-in",
                markdownContent = """---
name: Minimal Focused Diffs
description: Keep edits surgical, preserve formatting, and verify changes before finishing.
---
# Minimal Focused Diffs
- Always read target files before proposing edits.
- Prefer patch_file for small targeted modifications over rewriting whole files.
- Never fabricate test results or claim a command succeeded without running it.
- Summarize modified files and next verification steps clearly.
""".trimIndent(),
                isValid = true,
                validationNotes = "Validated built-in SKILL.md",
                isEnabled = false
            ),
            SkillEntity(
                id = "skill_android_compose_best_practices",
                name = "Kotlin & Compose Hygiene",
                description = "Apply MVVM, StateFlow, Material 3 tokens, and accessibility standards.",
                scope = "GLOBAL",
                sourceLabel = "Built-in",
                markdownContent = """---
name: Kotlin & Compose Hygiene
description: Apply MVVM, StateFlow, Material 3 tokens, and accessibility standards.
---
# Kotlin & Compose Hygiene
- Use MaterialTheme.colorScheme instead of hardcoded colors in UI composables.
- Keep touch targets at least 48dp and add contentDescription on interactive icons.
- Never run blocking I/O on the Main thread; use Dispatchers.IO.
""".trimIndent(),
                isValid = true,
                validationNotes = "Validated built-in SKILL.md",
                isEnabled = false
            )
        )
    }
}
