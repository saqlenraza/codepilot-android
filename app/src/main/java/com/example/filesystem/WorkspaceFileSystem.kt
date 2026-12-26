package com.example.filesystem

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.example.data.local.ProjectEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class WorkspaceNode(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val isHidden: Boolean = name.startsWith("."),
    val gitStatus: String? = null
)

data class SearchMatch(
    val relativePath: String,
    val lineNumber: Int,
    val linePreview: String
)

sealed class LocalPathValidation {
    data class Accessible(val canonicalPath: String, val folderName: String, val projectType: String) : LocalPathValidation()
    data class PermissionDenied(val path: String, val reason: String) : LocalPathValidation()
    data class NotFound(val path: String) : LocalPathValidation()
    data class NotDirectory(val path: String) : LocalPathValidation()
    data class EmptyInput(val reason: String) : LocalPathValidation()
}

data class SyncReport(
    val pushedFiles: Int,
    val conflicts: List<String>,
    val stagingPath: String
)

data class SkippedMirrorFile(
    val relativePath: String,
    val sizeBytes: Long,
    val reason: String
)

data class PosixWorkingDirResult(
    val directory: File,
    val skippedFiles: List<SkippedMirrorFile> = emptyList(),
    val fromCache: Boolean = false
) {
    fun formatSkippedNotice(): String? {
        if (skippedFiles.isEmpty()) return null
        return skippedFiles.joinToString("\n") { skipped ->
            val sizeLabel = WorkspaceFileSystem.formatSizeMb(skipped.sizeBytes)
            if (skipped.sizeBytes <= WorkspaceFileSystem.MAX_STAGE_FILE_BYTES) {
                "Not mirrored (${skipped.reason}): ${skipped.relativePath} ($sizeLabel). Use stage_file to import it."
            } else {
                "Not mirrored (${skipped.reason}): ${skipped.relativePath} ($sizeLabel)."
            }
        }
    }
}

data class StageFileResult(
    val relativePath: String,
    val stagedFile: File,
    val sizeBytes: Long
)

internal interface SafAdapter {
    fun resolveRoot(uriString: String): DocumentFile?
    fun openInputStream(uri: Uri): InputStream?
    fun openOutputStream(uri: Uri, mode: String): OutputStream?
}

internal class AndroidSafAdapter(private val context: Context) : SafAdapter {
    override fun resolveRoot(uriString: String): DocumentFile? {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        return DocumentFile.fromTreeUri(context, uri)
    }

    override fun openInputStream(uri: Uri): InputStream? =
        context.contentResolver.openInputStream(uri)

    override fun openOutputStream(uri: Uri, mode: String): OutputStream? =
        context.contentResolver.openOutputStream(uri, mode)
}

enum class ProjectTemplate(
    val label: String,
    val stack: String,
    val description: String,
    val isRunnableOnDevice: Boolean = true
) {
    WEB_STARTER("HTML / CSS / JS App", "Web HTML/CSS/JS", "Responsive web app with live preview on-device"),
    REACT_VITE("React + Vite Starter", "React / TypeScript", "Modern TypeScript component layout with live preview"),
    PYTHON_APP("Python Script & Tests", "Python", "Runs locally with embedded CPython 3.11 and unit tests"),
    KOTLIN_LIB("Kotlin Console Project", "Kotlin", "Source-only Kotlin structure (requires desktop JDK/Gradle)", isRunnableOnDevice = false),
    NODE_API("Node.js REST API", "Node.js / JS", "Runs locally with embedded QuickJS-NG Node APIs"),
    EMPTY("Empty Workspace", "Generic", "Blank directory ready for any language")
}

/**
 * Unified local-first filesystem adapter supporting direct POSIX local paths, Android SAF DocumentFile trees,
 * and app-local workspaces with strict canonical path confinement.
 */
class WorkspaceFileSystem internal constructor(
    private val context: Context,
    private val safAdapter: SafAdapter,
    internal val eagerMirrorLimitBytes: Long = DEFAULT_EAGER_MIRROR_LIMIT_BYTES,
    internal val maxStageFileBytes: Long = MAX_STAGE_FILE_BYTES
) {

    constructor(context: Context) : this(
        context = context,
        safAdapter = AndroidSafAdapter(context),
        eagerMirrorLimitBytes = DEFAULT_EAGER_MIRROR_LIMIT_BYTES,
        maxStageFileBytes = MAX_STAGE_FILE_BYTES
    )

    private data class MirrorCacheEntry(
        val directory: File,
        val rootLastModified: Long,
        val exclusions: Set<String>,
        val skippedFiles: List<SkippedMirrorFile>,
        val cachedAtMs: Long
    )

    private data class SafTreeCacheEntry(
        val rootUri: String,
        val rootLastModified: Long,
        val includeHidden: Boolean,
        val maxEntries: Int,
        val exclusions: Set<String>,
        val nodes: List<WorkspaceNode>,
        val cachedAtMs: Long
    )

    private val mirrorCache = ConcurrentHashMap<String, MirrorCacheEntry>()
    private val safTreeCache = ConcurrentHashMap<String, SafTreeCacheEntry>()

    fun workspacesRootDir(): File = File(context.filesDir, "workspaces").apply { mkdirs() }
    fun stagingRootDir(): File = File(context.filesDir, "saf_staging").apply { mkdirs() }

    fun invalidateMirrorCache(projectId: String) {
        mirrorCache.remove(projectId)
        safTreeCache.remove(projectId)
    }

    fun getLastSkippedMirrorFiles(projectId: String): List<SkippedMirrorFile> =
        mirrorCache[projectId]?.skippedFiles.orEmpty()

    fun isFileStaged(project: ProjectEntity, relativePath: String): Boolean {
        if (project.accessMode != ACCESS_SAF) return true
        val clean = runCatching { normalizeRelativePath(relativePath) }.getOrNull() ?: return false
        val stagingDir = File(stagingRootDir(), project.id)
        if (!stagingDir.exists()) return false
        val target = runCatching { resolveSafeChild(stagingDir, clean) }.getOrNull() ?: return false
        return target.exists() && target.isFile
    }

    /**
     * Validates a pasted local directory path strictly without ever substituting another folder.
     */
    suspend fun validateLocalPath(rawPath: String): LocalPathValidation = withContext(Dispatchers.IO) {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) {
            return@withContext LocalPathValidation.EmptyInput("Paste an absolute folder path such as /storage/emulated/0/Download/MyProject.")
        }
        val file = File(trimmed)
        if (!file.exists()) {
            val parentReadable = file.parentFile?.canRead() == true
            return@withContext if (!parentReadable && trimmed.startsWith("/storage/")) {
                LocalPathValidation.PermissionDenied(
                    trimmed,
                    "Android Scoped Storage blocks direct path inspection here. Use the System Folder Picker (SAF) to authorize this folder."
                )
            } else {
                LocalPathValidation.NotFound(trimmed)
            }
        }
        if (!file.isDirectory) {
            return@withContext LocalPathValidation.NotDirectory(trimmed)
        }
        if (!file.canRead() || !file.canWrite()) {
            return@withContext LocalPathValidation.PermissionDenied(
                file.absolutePath,
                "Read/write permission is restricted by Android Scoped Storage for this path. Tap 'Browse with Folder Picker' to grant persistent SAF access."
            )
        }
        val probe = runCatching { file.listFiles() }.getOrNull()
        if (probe == null) {
            return@withContext LocalPathValidation.PermissionDenied(
                file.absolutePath,
                "Directory listing was denied by the OS. Grant access using Android's Folder Picker (SAF)."
            )
        }
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val projectType = detectProjectTypeFromFiles(probe.map { it.name })
        LocalPathValidation.Accessible(
            canonicalPath = canonical,
            folderName = file.name.ifBlank { "Project" },
            projectType = projectType
        )
    }

    suspend fun inspectSafTree(treeUri: Uri): Pair<String, String>? = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromTreeUri(context, treeUri) ?: return@withContext null
        if (!doc.exists() || !doc.isDirectory || !doc.canRead()) return@withContext null
        val names = runCatching { doc.listFiles().mapNotNull { it.name } }.getOrDefault(emptyList())
        val folderName = doc.name?.ifBlank { "SAF Project" } ?: "SAF Project"
        folderName to detectProjectTypeFromFiles(names)
    }

    fun isSafPermissionValid(uriString: String): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        val persisted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!persisted) return false
        val doc = DocumentFile.fromTreeUri(context, uri)
        return doc != null && doc.exists() && doc.canRead()
    }

    /**
     * Resolves a relative path strictly inside [rootDir], blocking `../` traversal escapes.
     */
    fun resolveSafeChild(rootDir: File, relativePath: String): File {
        val clean = normalizeRelativePath(relativePath)
        val canonicalRoot = rootDir.canonicalFile
        val target = if (clean.isEmpty()) canonicalRoot else File(canonicalRoot, clean).canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar
        if (target.path != canonicalRoot.path && !target.path.startsWith(rootPrefix)) {
            throw SecurityException("Path traversal blocked: '$relativePath' escapes project root.")
        }
        return target
    }

    fun normalizeRelativePath(relativePath: String): String {
        val normalized = relativePath
            .replace('\\', '/')
            .trim()
            .trimStart('/')
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) {
            throw SecurityException("Relative parent traversal '..' is prohibited.")
        }
        return segments.joinToString("/")
    }

    suspend fun listTree(
        project: ProjectEntity,
        includeHidden: Boolean = false,
        maxEntries: Int = 600
    ): Result<List<WorkspaceNode>> = withContext(Dispatchers.IO) {
        runCatching {
            val exclusions = project.excludedDirsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            val results = mutableListOf<WorkspaceNode>()
            if (project.accessMode == ACCESS_SAF) {
                val root = resolveSafRoot(project)
                val rootMod = root.lastModified()
                val now = System.currentTimeMillis()
                val cached = safTreeCache[project.id]
                if (cached != null &&
                    cached.rootUri == project.locationUriOrPath &&
                    cached.includeHidden == includeHidden &&
                    cached.maxEntries >= maxEntries &&
                    cached.exclusions == exclusions &&
                    (cached.rootLastModified == rootMod || now - cached.cachedAtMs <= SAF_TREE_CACHE_TTL_MS)
                ) {
                    return@runCatching cached.nodes.take(maxEntries)
                }
                walkSaf(root, "", exclusions, includeHidden, maxEntries, results)
                val sorted = results.sortedWith(compareBy<WorkspaceNode>({ !it.isDirectory }, { it.relativePath.lowercase() }))
                safTreeCache[project.id] = SafTreeCacheEntry(
                    rootUri = project.locationUriOrPath,
                    rootLastModified = rootMod,
                    includeHidden = includeHidden,
                    maxEntries = maxEntries,
                    exclusions = exclusions,
                    nodes = sorted,
                    cachedAtMs = now
                )
                return@runCatching sorted
            } else {
                val root = resolvePosixRoot(project)
                walkPosix(root, root, exclusions, includeHidden, maxEntries, results)
            }
            results.sortedWith(compareBy<WorkspaceNode>({ !it.isDirectory }, { it.relativePath.lowercase() }))
        }
    }

    suspend fun readFile(project: ProjectEntity, relativePath: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            if (project.accessMode == ACCESS_SAF) {
                val doc = findSafDocument(resolveSafRoot(project), clean)
                    ?: throw IllegalArgumentException("File not found: $clean")
                safAdapter.openInputStream(doc.uri)?.use { stream ->
                    val bytes = stream.readBytes()
                    if (isBinaryContent(bytes)) {
                        throw IllegalStateException("Binary file cannot be edited as text ($clean, ${bytes.size} bytes).")
                    }
                    String(bytes, Charsets.UTF_8)
                } ?: throw IllegalStateException("Unable to open SAF input stream for $clean")
            } else {
                val file = resolveSafeChild(resolvePosixRoot(project), clean)
                if (!file.exists() || !file.isFile) throw IllegalArgumentException("File not found: $clean")
                val bytes = file.readBytes()
                if (isBinaryContent(bytes)) {
                    throw IllegalStateException("Binary file cannot be edited as text ($clean, ${bytes.size} bytes).")
                }
                String(bytes, Charsets.UTF_8)
            }
        }
    }

    suspend fun readFileBytes(
        project: ProjectEntity,
        relativePath: String,
        maxBytes: Int = 4_000_000
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            if (project.accessMode == ACCESS_SAF) {
                val doc = findSafDocument(resolveSafRoot(project), clean)
                    ?: throw IllegalArgumentException("File not found: $clean")
                safAdapter.openInputStream(doc.uri)?.use { stream ->
                    readBoundedBytes(stream, maxBytes)
                } ?: throw IllegalStateException("Unable to open SAF input stream for $clean")
            } else {
                val file = resolveSafeChild(resolvePosixRoot(project), clean)
                if (!file.exists() || !file.isFile) throw IllegalArgumentException("File not found: $clean")
                file.inputStream().use { stream -> readBoundedBytes(stream, maxBytes) }
            }
        }
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalStateException("File exceeds maximum size limit (${maxBytes / (1024 * 1024)} MB).")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    suspend fun writeFile(project: ProjectEntity, relativePath: String, content: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            require(clean.isNotEmpty()) { "Target file path cannot be empty." }
            if (project.accessMode == ACCESS_SAF) {
                val root = resolveSafRoot(project)
                val target = createOrFindSafFile(root, clean)
                safAdapter.openOutputStream(target.uri, "wt")?.use { out ->
                    out.write(content.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: throw IllegalStateException("Unable to open SAF output stream for $clean")
                invalidateMirrorCache(project.id)
            } else {
                val file = resolveSafeChild(resolvePosixRoot(project), clean)
                file.parentFile?.mkdirs()
                file.writeText(content, Charsets.UTF_8)
            }
        }
    }

    suspend fun createDirectory(project: ProjectEntity, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            require(clean.isNotEmpty()) { "Directory path cannot be empty." }
            if (project.accessMode == ACCESS_SAF) {
                val root = resolveSafRoot(project)
                ensureSafDirectory(root, clean.split("/"))
                invalidateMirrorCache(project.id)
            } else {
                val dir = resolveSafeChild(resolvePosixRoot(project), clean)
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IllegalStateException("Failed to create directory: $clean")
                }
            }
            Unit
        }
    }

    suspend fun renamePath(project: ProjectEntity, relativePath: String, newName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            val safeNewName = newName.trim()
            require(safeNewName.isNotEmpty() && !safeNewName.contains("/") && !safeNewName.contains("\\") && safeNewName != "..") {
                "Invalid file or folder name."
            }
            val parent = clean.substringBeforeLast('/', "")
            val newRelative = if (parent.isEmpty()) safeNewName else "$parent/$safeNewName"
            if (project.accessMode == ACCESS_SAF) {
                val doc = findSafDocument(resolveSafRoot(project), clean)
                    ?: throw IllegalArgumentException("Target not found: $clean")
                if (!doc.renameTo(safeNewName)) {
                    throw IllegalStateException("SAF provider refused rename for $clean")
                }
                invalidateMirrorCache(project.id)
            } else {
                val root = resolvePosixRoot(project)
                val src = resolveSafeChild(root, clean)
                val dst = resolveSafeChild(root, newRelative)
                if (!src.renameTo(dst)) {
                    throw IllegalStateException("Failed to rename $clean to $newRelative")
                }
            }
            newRelative
        }
    }

    suspend fun deletePath(project: ProjectEntity, relativePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            require(clean.isNotEmpty()) { "Refusing to delete project root directory." }
            if (project.accessMode == ACCESS_SAF) {
                val doc = findSafDocument(resolveSafRoot(project), clean)
                    ?: throw IllegalArgumentException("Target not found: $clean")
                if (!doc.delete()) throw IllegalStateException("SAF delete failed for $clean")
                invalidateMirrorCache(project.id)
            } else {
                val target = resolveSafeChild(resolvePosixRoot(project), clean)
                if (!target.exists()) throw IllegalArgumentException("Target not found: $clean")
                val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
                if (!deleted) throw IllegalStateException("Unable to delete $clean")
            }
        }
    }

    suspend fun searchFiles(
        project: ProjectEntity,
        query: String,
        maxMatches: Int = 80
    ): Result<List<SearchMatch>> = withContext(Dispatchers.IO) {
        runCatching {
            val needle = query.trim()
            if (needle.isEmpty()) return@runCatching emptyList()
            val nodes = listTree(project, includeHidden = false).getOrThrow().filter { !it.isDirectory }
            val matches = mutableListOf<SearchMatch>()
            for (node in nodes) {
                if (matches.size >= maxMatches) break
                if (node.sizeBytes > 512_000L) continue
                val text = readFile(project, node.relativePath).getOrNull() ?: continue
                text.lineSequence().forEachIndexed { idx, line ->
                    if (matches.size < maxMatches && line.contains(needle, ignoreCase = true)) {
                        matches.add(SearchMatch(node.relativePath, idx + 1, line.trim().take(140)))
                    }
                }
            }
            matches
        }
    }

    /**
     * Ensures a POSIX working directory exists for JGit / shell tools.
     * For direct local paths, returns the real folder directly.
     * For SAF-only folders, mirrors into a clearly disclosed staging directory for POSIX tools
     * with per-project caching so we only re-walk when the SAF folder changed or after writes.
     */
    suspend fun ensurePosixWorkingDir(project: ProjectEntity): Result<File> =
        ensurePosixWorkingDirWithReport(project).map { it.directory }

    suspend fun ensurePosixWorkingDirWithReport(
        project: ProjectEntity,
        forceRefresh: Boolean = false
    ): Result<PosixWorkingDirResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (project.accessMode != ACCESS_SAF) {
                return@runCatching PosixWorkingDirResult(directory = resolvePosixRoot(project))
            }
            val stagingDir = File(stagingRootDir(), project.id).apply { mkdirs() }
            val rootDoc = resolveSafRoot(project)
            val exclusions = parseExclusions(project)
            val rootLastModified = runCatching { rootDoc.lastModified() }.getOrDefault(0L)
            val now = System.currentTimeMillis()
            val cached = mirrorCache[project.id]
            if (cached != null &&
                !forceRefresh &&
                cached.directory.exists() &&
                cached.exclusions == exclusions &&
                if (rootLastModified > 0L) {
                    cached.rootLastModified == rootLastModified
                } else {
                    (now - cached.cachedAtMs) < SAF_ZERO_MTIME_CACHE_TTL_MS
                }
            ) {
                return@runCatching PosixWorkingDirResult(
                    directory = cached.directory,
                    skippedFiles = cached.skippedFiles,
                    fromCache = true
                )
            }

            val skipped = mutableListOf<SkippedMirrorFile>()
            mirrorSafToPosix(
                docDir = rootDoc,
                destDir = stagingDir,
                prefix = "",
                exclusions = exclusions,
                skipped = skipped
            )
            val skippedSnapshot = skipped.toList()
            mirrorCache[project.id] = MirrorCacheEntry(
                directory = stagingDir,
                rootLastModified = rootLastModified,
                exclusions = exclusions,
                skippedFiles = skippedSnapshot,
                cachedAtMs = now
            )
            PosixWorkingDirResult(
                directory = stagingDir,
                skippedFiles = skippedSnapshot,
                fromCache = false
            )
        }
    }

    /**
     * Lazily stages one named file (up to [maxStageFileBytes], default 200 MB) from a SAF project
     * into the local staging directory using bounded streaming and a free-space check.
     */
    suspend fun stageFile(
        project: ProjectEntity,
        relativePath: String,
        onProgress: (copiedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<StageFileResult> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeRelativePath(relativePath)
            require(clean.isNotEmpty()) { "File path cannot be empty." }

            val exclusions = parseExclusions(project)
            val parentSegments = clean.split('/').dropLast(1)
            val blockedDir = parentSegments.firstOrNull { it in exclusions }
            if (blockedDir != null) {
                throw IllegalArgumentException(
                    "Refused to stage '$clean' because directory '$blockedDir' is in excludedDirsCsv."
                )
            }

            if (project.accessMode != ACCESS_SAF) {
                val realFile = resolveSafeChild(resolvePosixRoot(project), clean)
                if (!realFile.exists() || !realFile.isFile) {
                    throw IllegalArgumentException("File not found: $clean")
                }
                return@runCatching StageFileResult(
                    relativePath = clean,
                    stagedFile = realFile,
                    sizeBytes = realFile.length()
                )
            }

            val rootDoc = resolveSafRoot(project)
            val doc = findSafDocument(rootDoc, clean)
                ?: throw IllegalArgumentException("File not found in SAF folder: $clean")
            if (!doc.isFile) {
                throw IllegalArgumentException("Target path is not a file: $clean")
            }

            val declaredSize = doc.length().coerceAtLeast(0L)
            if (declaredSize > maxStageFileBytes) {
                throw IllegalStateException(
                    "File '$clean' (${formatSizeMb(declaredSize)}) exceeds the ${formatSizeMb(maxStageFileBytes)} staging limit."
                )
            }

            val stagingDir = File(stagingRootDir(), project.id).apply { mkdirs() }
            val usableSpace = stagingDir.usableSpace
            if (usableSpace > 0L && declaredSize > 0L && usableSpace < declaredSize + FREE_SPACE_HEADROOM_BYTES) {
                throw IllegalStateException(
                    "Not enough free storage to stage '$clean' (need ${formatSizeMb(declaredSize + FREE_SPACE_HEADROOM_BYTES)}, available ${formatSizeMb(usableSpace)})."
                )
            }

            val target = resolveSafeChild(stagingDir, clean)
            target.parentFile?.mkdirs()
            val tempFile = File(target.parentFile, "${target.name}.staging.${UUID.randomUUID().toString().take(8)}.tmp")

            var totalCopied = 0L
            try {
                safAdapter.openInputStream(doc.uri)?.use { input ->
                    tempFile.outputStream().use { out ->
                        val buffer = ByteArray(STAGE_STREAM_BUFFER_BYTES)
                        var lastReported = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            totalCopied += read
                            if (totalCopied > maxStageFileBytes) {
                                throw IllegalStateException(
                                    "File '$clean' exceeded the ${formatSizeMb(maxStageFileBytes)} staging limit while copying."
                                )
                            }
                            out.write(buffer, 0, read)
                            if (totalCopied - lastReported >= 1_048_576L || (declaredSize > 0L && totalCopied >= declaredSize)) {
                                lastReported = totalCopied
                                onProgress(totalCopied, declaredSize)
                            }
                        }
                        out.flush()
                    }
                } ?: throw IllegalStateException("Unable to open SAF input stream for $clean")

                if (target.exists() && !target.delete()) {
                    throw IllegalStateException("Could not replace existing staged file: $clean")
                }
                if (!tempFile.renameTo(target)) {
                    tempFile.copyTo(target, overwrite = true)
                    tempFile.delete()
                }
                val docMtime = doc.lastModified()
                if (docMtime > 0L) {
                    target.setLastModified(docMtime)
                }
                onProgress(totalCopied, if (declaredSize > 0L) declaredSize else totalCopied)
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }

            // Update cache entry so this file is no longer listed as skipped
            mirrorCache[project.id]?.let { existingCache ->
                mirrorCache[project.id] = existingCache.copy(
                    skippedFiles = existingCache.skippedFiles.filterNot { it.relativePath == clean }
                )
            }

            StageFileResult(
                relativePath = clean,
                stagedFile = target,
                sizeBytes = totalCopied
            )
        }
    }

    /**
     * Pushes modified files from a SAF staging directory back into the original user-selected SAF folder,
     * reporting any conflicts where the original file changed more recently than staging.
     * Unchanged staged files (including lazily staged large binaries) are skipped to avoid redundant writes.
     */
    suspend fun syncStagingBackToSaf(project: ProjectEntity): Result<SyncReport> = withContext(Dispatchers.IO) {
        runCatching {
            require(project.accessMode == ACCESS_SAF) { "Direct local projects do not require SAF staging sync." }
            val stagingDir = File(stagingRootDir(), project.id)
            require(stagingDir.exists()) { "No staging workspace found for ${project.displayName}." }
            val rootDoc = resolveSafRoot(project)
            val exclusions = parseExclusions(project)
            val conflicts = mutableListOf<String>()
            var pushed = 0

            stagingDir.walkTopDown()
                .onEnter { dir -> dir == stagingDir || (dir.name != ".git" && dir.name !in exclusions) }
                .filter { it.isFile && !it.name.endsWith(".tmp") }
                .forEach { file ->
                    val rel = file.relativeTo(stagingDir).path.replace('\\', '/')
                    val existing = findSafDocument(rootDoc, rel)
                    if (existing != null && existing.lastModified() > file.lastModified() + 2000L) {
                        conflicts.add(rel)
                    } else if (existing != null &&
                        existing.length() == file.length() &&
                        kotlin.math.abs(existing.lastModified() - file.lastModified()) <= 2000L
                    ) {
                        // File unchanged since staging; skip redundant copy back to SAF.
                    } else {
                        val target = existing ?: createOrFindSafFile(rootDoc, rel)
                        safAdapter.openOutputStream(target.uri, "wt")?.use { out ->
                            file.inputStream().use { input -> input.copyTo(out) }
                            out.flush()
                        } ?: throw IllegalStateException("Unable to open SAF output stream for $rel")
                        val updatedMtime = target.lastModified()
                        if (updatedMtime > 0L) {
                            file.setLastModified(updatedMtime)
                        }
                        pushed++
                    }
                }
            invalidateMirrorCache(project.id)
            SyncReport(pushedFiles = pushed, conflicts = conflicts, stagingPath = stagingDir.absolutePath)
        }
    }

    fun allocateUniqueWorkspaceDir(baseSlug: String): File {
        val root = workspacesRootDir()
        val cleanSlug = baseSlug.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "project_${System.currentTimeMillis()}" }
        var candidate = File(root, cleanSlug)
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(root, "${cleanSlug}_$suffix")
            suffix++
        }
        candidate.mkdirs()
        return candidate
    }

    suspend fun createStarterProject(name: String, template: ProjectTemplate): Result<ProjectEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val slug = name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "project_${System.currentTimeMillis()}" }
            val dir = allocateUniqueWorkspaceDir(slug)
            when (template) {
                ProjectTemplate.WEB_STARTER -> {
                    File(dir, "index.html").writeText(
                        """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>$name</title>
  <link rel="stylesheet" href="styles.css" />
</head>
<body>
  <main class="card">
    <span class="badge">CodePilot Workspace</span>
    <h1>$name</h1>
    <p>Edit this project with CodePilot AI agents and preview live locally.</p>
    <button id="counterBtn">Clicked 0 times</button>
  </main>
  <script src="app.js"></script>
</body>
</html>
""".trimIndent()
                    )
                    File(dir, "styles.css").writeText(
                        """body {
  margin: 0;
  min-height: 100vh;
  display: grid;
  place-items: center;
  background: #0b0f14;
  color: #e6edf3;
  font-family: system-ui, -apple-system, sans-serif;
}
.card {
  max-width: 420px;
  padding: 2rem;
  border-radius: 16px;
  background: #111820;
  border: 1px solid #263445;
}
.badge {
  color: #10b981;
  font-size: 0.75rem;
  text-transform: uppercase;
  letter-spacing: 0.08em;
}
button {
  margin-top: 1rem;
  padding: 0.75rem 1.25rem;
  border: none;
  border-radius: 10px;
  background: #10b981;
  color: #0b0f14;
  font-weight: 700;
  cursor: pointer;
}
""".trimIndent()
                    )
                    File(dir, "app.js").writeText(
                        """let clicks = 0;
const btn = document.getElementById('counterBtn');
btn.addEventListener('click', () => {
  clicks += 1;
  btn.textContent = `Clicked ${'$'}{clicks} times`;
  console.log('Button click count:', clicks);
});
""".trimIndent()
                    )
                }
                ProjectTemplate.REACT_VITE -> {
                    File(dir, "package.json").writeText(
                        """{
  "name": "${slug.lowercase()}",
  "private": true,
  "version": "0.1.0",
  "type": "module",
  "scripts": {
    "dev": "vite",
    "build": "vite build"
  },
  "dependencies": {
    "react": "^18.3.1",
    "react-dom": "^18.3.1"
  },
  "devDependencies": {
    "typescript": "^5.6.0",
    "vite": "^5.4.0"
  }
}
""".trimIndent()
                    )
                    File(dir, "src").mkdirs()
                    File(dir, "src/App.tsx").writeText(
                        """import React, { useState } from 'react';

export function App() {
  const [count, setCount] = useState(0);
  return (
    <section>
      <h1>$name</h1>
      <button onClick={() => setCount(c => c + 1)}>Count: {count}</button>
    </section>
  );
}
""".trimIndent()
                    )
                    File(dir, "index.html").writeText("<!doctype html><html><body><div id=\"root\"></div><script type=\"module\" src=\"/src/App.tsx\"></script></body></html>\n")
                }
                ProjectTemplate.PYTHON_APP -> {
                    File(dir, "main.py").writeText(
                        """def greet(name: str) -> str:
    return f"Hello from {name}!"

if __name__ == "__main__":
    print(greet("$name"))
""".trimIndent()
                    )
                    File(dir, "test_main.py").writeText(
                        """from main import greet

def test_greet():
    assert "Hello" in greet("CodePilot")
""".trimIndent()
                    )
                }
                ProjectTemplate.KOTLIN_LIB -> {
                    File(dir, "src").mkdirs()
                    File(dir, "src/Main.kt").writeText(
                        """fun main() {
    println("Hello from $name on CodePilot Android")
}
""".trimIndent()
                    )
                }
                ProjectTemplate.NODE_API -> {
                    File(dir, "package.json").writeText("{\"name\":\"${slug.lowercase()}\",\"version\":\"1.0.0\",\"main\":\"server.js\"}\n")
                    File(dir, "server.js").writeText(
                        """const http = require('http');
const server = http.createServer((req, res) => {
  res.writeHead(200, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ service: '$name', status: 'ok' }));
});
server.listen(3000, () => console.log('Listening on :3000'));
""".trimIndent()
                    )
                }
                ProjectTemplate.EMPTY -> {
                    // Truly empty workspace: 0 files created on disk
                }
            }
            ProjectEntity(
                id = UUID.randomUUID().toString(),
                displayName = name.trim().ifBlank { dir.name },
                accessMode = ACCESS_APP_LOCAL,
                locationUriOrPath = dir.canonicalPath,
                projectType = template.stack,
                lastOpenedAt = System.currentTimeMillis()
            )
        }
    }

    suspend fun importZipToNewProject(zipUri: Uri, projectName: String): Result<ProjectEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val slug = projectName.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "imported_${System.currentTimeMillis()}" }
            val destDir = allocateUniqueWorkspaceDir(slug)
            val canonicalDest = destDir.canonicalFile
            val destPrefix = canonicalDest.path.trimEnd(File.separatorChar) + File.separatorChar

            context.contentResolver.openInputStream(zipUri)?.use { raw ->
                ZipInputStream(raw).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val outFile = File(canonicalDest, entry.name).canonicalFile
                        if (!outFile.path.startsWith(destPrefix)) {
                            throw SecurityException("Blocked unsafe ZIP path traversal entry: ${entry.name}")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out -> zis.copyTo(out) }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } ?: throw IllegalStateException("Unable to read ZIP archive stream.")

            val names = destDir.listFiles()?.map { it.name }.orEmpty()
            ProjectEntity(
                id = UUID.randomUUID().toString(),
                displayName = projectName.trim().ifBlank { destDir.name },
                accessMode = ACCESS_APP_LOCAL,
                locationUriOrPath = destDir.canonicalPath,
                projectType = detectProjectTypeFromFiles(names),
                lastOpenedAt = System.currentTimeMillis()
            )
        }
    }

    suspend fun importSingleFile(
        project: ProjectEntity,
        sourceUri: Uri,
        fileName: String,
        targetSubfolder: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = fileName.replace(Regex("[/\\\\]"), "_").ifBlank { "imported_file.txt" }
            val cleanFolder = targetSubfolder.trim().trim('/').replace(Regex("\\.\\."), "")
            val relativePath = if (cleanFolder.isEmpty()) safeName else "$cleanFolder/$safeName"
            val content = context.contentResolver.openInputStream(sourceUri)?.use(InputStream::readBytes)
                ?: throw IllegalStateException("Could not open source file stream.")
            if (project.accessMode == ACCESS_SAF) {
                val target = createOrFindSafFile(resolveSafRoot(project), relativePath)
                safAdapter.openOutputStream(target.uri, "wt")?.use { it.write(content) }
                invalidateMirrorCache(project.id)
            } else {
                val target = resolveSafeChild(resolvePosixRoot(project), relativePath)
                target.parentFile?.mkdirs()
                target.writeBytes(content)
            }
            relativePath
        }
    }

    suspend fun exportProjectToZip(project: ProjectEntity, destUri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val outStream = context.contentResolver.openOutputStream(destUri)
                ?: throw IllegalStateException("Unable to open destination ZIP file for writing.")
            var exportedCount = 0
            ZipOutputStream(BufferedOutputStream(outStream)).use { zos ->
                if (project.accessMode == ACCESS_SAF) {
                    val rootDoc = resolveSafRoot(project)
                    exportedCount = zipSafDir(rootDoc, "", zos)
                } else {
                    val rootDir = resolvePosixRoot(project)
                    exportedCount = zipPosixDir(rootDir, rootDir, zos)
                }
            }
            exportedCount
        }
    }

    private fun zipPosixDir(root: File, current: File, zos: ZipOutputStream): Int {
        var count = 0
        val children = current.listFiles() ?: return 0
        for (child in children) {
            if (child.isDirectory && child.name == ".git") continue
            val rel = child.relativeTo(root).path.replace('\\', '/')
            if (child.isDirectory) {
                count += zipPosixDir(root, child, zos)
            } else if (child.isFile) {
                zos.putNextEntry(ZipEntry(rel))
                child.inputStream().use { input -> input.copyTo(zos) }
                zos.closeEntry()
                count++
            }
        }
        return count
    }

    private fun zipSafDir(current: DocumentFile, prefix: String, zos: ZipOutputStream): Int {
        var count = 0
        val children = runCatching { current.listFiles() }.getOrDefault(emptyArray())
        for (child in children) {
            val name = child.name ?: continue
            if (child.isDirectory && name == ".git") continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                count += zipSafDir(child, rel, zos)
            } else if (child.isFile) {
                zos.putNextEntry(ZipEntry(rel))
                safAdapter.openInputStream(child.uri)?.use { input -> input.copyTo(zos) }
                zos.closeEntry()
                count++
            }
        }
        return count
    }

    fun detectProjectTypeFromFiles(fileNames: List<String>): String {
        val set = fileNames.map { it.lowercase() }.toSet()
        return when {
            "build.gradle.kts" in set || "build.gradle" in set -> "Kotlin / Android"
            "tsconfig.json" in set -> "TypeScript"
            "vite.config.ts" in set || "vite.config.js" in set -> "React / Vite"
            "package.json" in set -> "Node.js / JS"
            "pyproject.toml" in set || "requirements.txt" in set || fileNames.any { it.endsWith(".py") } -> "Python"
            "cargo.toml" in set -> "Rust"
            "go.mod" in set -> "Go"
            "pom.xml" in set -> "Java"
            "index.html" in set -> "Web HTML/CSS/JS"
            else -> "Generic"
        }
    }

    private fun resolvePosixRoot(project: ProjectEntity): File {
        val dir = File(project.locationUriOrPath)
        if (!dir.exists() || !dir.isDirectory) {
            throw IllegalStateException("Project folder is no longer accessible at ${project.locationUriOrPath}")
        }
        return dir
    }

    private fun resolveSafRoot(project: ProjectEntity): DocumentFile {
        val doc = safAdapter.resolveRoot(project.locationUriOrPath)
        if (doc == null || !doc.exists() || !doc.canRead()) {
            throw SecurityException("SAF folder permission expired or revoked for ${project.displayName}. Please reauthorize.")
        }
        return doc
    }

    private fun parseExclusions(project: ProjectEntity): Set<String> =
        project.excludedDirsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun walkPosix(
        root: File,
        current: File,
        exclusions: Set<String>,
        includeHidden: Boolean,
        maxEntries: Int,
        out: MutableList<WorkspaceNode>
    ) {
        val children = current.listFiles() ?: return
        for (child in children) {
            if (out.size >= maxEntries) return
            val name = child.name
            if (!includeHidden && name.startsWith(".")) continue
            if (child.isDirectory && name in exclusions) continue
            val rel = child.relativeTo(root).path.replace('\\', '/')
            out.add(
                WorkspaceNode(
                    relativePath = rel,
                    name = name,
                    isDirectory = child.isDirectory,
                    sizeBytes = if (child.isFile) child.length() else 0L,
                    lastModified = child.lastModified()
                )
            )
            if (child.isDirectory) {
                walkPosix(root, child, exclusions, includeHidden, maxEntries, out)
            }
        }
    }

    private fun walkSaf(
        current: DocumentFile,
        prefix: String,
        exclusions: Set<String>,
        includeHidden: Boolean,
        maxEntries: Int,
        out: MutableList<WorkspaceNode>
    ) {
        val children = runCatching { current.listFiles() }.getOrDefault(emptyArray())
        for (child in children) {
            if (out.size >= maxEntries) return
            val name = child.name ?: continue
            if (!includeHidden && name.startsWith(".")) continue
            if (child.isDirectory && name in exclusions) continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            out.add(
                WorkspaceNode(
                    relativePath = rel,
                    name = name,
                    isDirectory = child.isDirectory,
                    sizeBytes = if (child.isFile) child.length() else 0L,
                    lastModified = child.lastModified()
                )
            )
            if (child.isDirectory) {
                walkSaf(child, rel, exclusions, includeHidden, maxEntries, out)
            }
        }
    }

    private fun findSafDocument(root: DocumentFile, relativePath: String): DocumentFile? {
        if (relativePath.isEmpty()) return root
        var current: DocumentFile? = root
        for (segment in relativePath.split('/')) {
            current = current?.findFile(segment) ?: return null
        }
        return current
    }

    private fun ensureSafDirectory(root: DocumentFile, segments: List<String>): DocumentFile {
        var current = root
        for (segment in segments) {
            val next = current.findFile(segment) ?: current.createDirectory(segment)
                ?: throw IllegalStateException("Could not create SAF directory '$segment'")
            current = next
        }
        return current
    }

    private fun createOrFindSafFile(root: DocumentFile, relativePath: String): DocumentFile {
        val parts = relativePath.split('/')
        val parent = if (parts.size > 1) ensureSafDirectory(root, parts.dropLast(1)) else root
        val fileName = parts.last()
        parent.findFile(fileName)?.let { return it }
        val ext = fileName.substringAfterLast('.', "")
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "text/plain"
        return parent.createFile(mime, fileName)
            ?: throw IllegalStateException("Could not create SAF file '$relativePath'")
    }

    private fun mirrorSafToPosix(
        docDir: DocumentFile,
        destDir: File,
        prefix: String,
        exclusions: Set<String>,
        skipped: MutableList<SkippedMirrorFile>
    ) {
        destDir.mkdirs()
        for (child in docDir.listFiles()) {
            val name = child.name ?: continue
            if (child.isDirectory && name in exclusions) continue
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            val target = File(destDir, name)
            if (child.isDirectory) {
                mirrorSafToPosix(child, target, rel, exclusions, skipped)
            } else if (child.isFile) {
                val size = child.length().coerceAtLeast(0L)
                if (size <= eagerMirrorLimitBytes) {
                    val needsCopy = !target.exists() ||
                        target.lastModified() < child.lastModified() ||
                        (size > 0L && target.length() != size)
                    if (needsCopy) {
                        safAdapter.openInputStream(child.uri)?.use { input ->
                            target.outputStream().use { out -> input.copyTo(out) }
                        }
                        val mtime = child.lastModified()
                        if (mtime > 0L) {
                            target.setLastModified(mtime)
                        }
                    }
                } else {
                    // Large file (> eagerMirrorLimitBytes): keep if already lazily staged,
                    // otherwise record explicitly instead of silently skipping.
                    val alreadyStaged = target.exists() &&
                        target.isFile &&
                        (size == 0L || target.length() == size)
                    if (!alreadyStaged) {
                        val reason = if (size > maxStageFileBytes) {
                            "exceeds ${formatSizeMb(maxStageFileBytes)} limit"
                        } else {
                            "over limit"
                        }
                        skipped.add(
                            SkippedMirrorFile(
                                relativePath = rel,
                                sizeBytes = size,
                                reason = reason
                            )
                        )
                    }
                }
            }
        }
    }

    private fun isBinaryContent(bytes: ByteArray): Boolean {
        val sampleSize = minOf(bytes.size, 1024)
        for (i in 0 until sampleSize) {
            if (bytes[i].toInt() == 0) return true
        }
        return false
    }

    companion object {
        const val ACCESS_LOCAL_PATH = "LOCAL_PATH"
        const val ACCESS_SAF = "SAF_URI"
        const val ACCESS_APP_LOCAL = "APP_LOCAL"

        const val DEFAULT_EAGER_MIRROR_LIMIT_BYTES = 25L * 1024L * 1024L // 25 MB eager mirror
        const val MAX_STAGE_FILE_BYTES = 200L * 1024L * 1024L // 200 MB per-file lazy staging limit
        const val FREE_SPACE_HEADROOM_BYTES = 16L * 1024L * 1024L
        private const val STAGE_STREAM_BUFFER_BYTES = 64 * 1024
        private const val SAF_ZERO_MTIME_CACHE_TTL_MS = 5_000L
        private const val SAF_TREE_CACHE_TTL_MS = 15_000L

        fun formatSizeMb(bytes: Long): String {
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return if (mb >= 100.0) {
                String.format(Locale.US, "%.0f MB", mb)
            } else {
                String.format(Locale.US, "%.1f MB", mb)
            }
        }
    }
}
