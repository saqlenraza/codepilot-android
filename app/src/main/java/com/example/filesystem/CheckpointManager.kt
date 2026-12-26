package com.example.filesystem

import android.content.Context
import com.example.data.local.CheckpointDao
import com.example.data.local.CheckpointEntity
import com.example.data.local.ProjectEntity
import com.example.editor.DiffEngine
import com.example.editor.DiffLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class CheckpointFileDiff(
    val relativePath: String,
    val lines: List<DiffLine>,
    val addedCount: Int,
    val removedCount: Int
)

data class CheckpointRestoreSummary(
    val restoredFiles: List<String>,
    val deletedFiles: List<String>
) {
    val totalCount: Int get() = restoredFiles.size + deletedFiles.size
}

/**
 * Captures pre-edit project file snapshots locally so developers can inspect diffs,
 * restore prior checkpoints, or undo AI agent operations safely.
 */
class CheckpointManager(
    private val context: Context,
    private val fileSystem: WorkspaceFileSystem,
    private val checkpointDao: CheckpointDao
) {
    private fun snapshotsRoot(): File = File(context.filesDir, "checkpoints").apply { mkdirs() }

    private fun normalizeRelPath(raw: String): String {
        val clean = raw.trim()
            .replace('\\', '/')
            .removePrefix("./")
            .trimStart('/')
        if (clean.isBlank()) return ""
        val segments = clean.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.any { it == ".." }) return ""
        return segments.joinToString("/")
    }

    private fun resolveSafeSnapshotFile(snapDir: File, relativeName: String): File? {
        val baseCanonical = snapDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val target = File(snapDir, relativeName).canonicalFile
        return if (target.path.startsWith(baseCanonical)) target else null
    }

    suspend fun createCheckpoint(
        project: ProjectEntity,
        label: String,
        summary: String,
        targetFiles: List<String> = emptyList(),
        sessionId: String? = null,
        gitCommitHash: String? = null
    ): Result<CheckpointEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val id = UUID.randomUUID().toString()
            val dir = File(snapshotsRoot(), id).apply { mkdirs() }
            val filesToSave = if (targetFiles.isNotEmpty()) {
                targetFiles.map(::normalizeRelPath).filter { it.isNotBlank() }.distinct()
            } else {
                fileSystem.listTree(project, includeHidden = false, maxEntries = 150)
                    .getOrDefault(emptyList())
                    .filter { !it.isDirectory && it.sizeBytes <= 512_000L }
                    .map { normalizeRelPath(it.relativePath) }
                    .filter { it.isNotBlank() }
                    .distinct()
            }

            val savedPaths = mutableListOf<String>()
            for (cleanRel in filesToSave) {
                snapshotSingleFile(dir, project, cleanRel)
                savedPaths.add(cleanRel)
            }

            val entity = CheckpointEntity(
                id = id,
                projectId = project.id,
                sessionId = sessionId,
                label = label,
                summary = summary,
                gitCommitHash = gitCommitHash,
                modifiedFilesCsv = savedPaths.distinct().joinToString(","),
                snapshotDirPath = dir.absolutePath,
                createdAt = System.currentTimeMillis()
            )
            checkpointDao.upsert(entity)
            pruneExcessCheckpointsForProject(project.id)
            entity
        }
    }

    /**
     * Appends an additional file to an existing turn checkpoint before it is mutated,
     * preserving the original pre-turn content (or absent marker) if not already recorded.
     */
    suspend fun recordFileBeforeMutation(
        checkpoint: CheckpointEntity,
        project: ProjectEntity,
        relativePath: String
    ): CheckpointEntity = withContext(Dispatchers.IO) {
        val cleanRel = normalizeRelPath(relativePath)
        if (cleanRel.isBlank()) return@withContext checkpoint
        val existingPaths = checkpoint.modifiedFilesCsv
            .split(",")
            .map(::normalizeRelPath)
            .filter { it.isNotBlank() }
            .toMutableList()
        if (cleanRel in existingPaths) {
            return@withContext checkpoint
        }
        val dir = File(checkpoint.snapshotDirPath).apply { mkdirs() }
        snapshotSingleFile(dir, project, cleanRel)
        existingPaths.add(cleanRel)
        val updated = checkpoint.copy(modifiedFilesCsv = existingPaths.distinct().joinToString(","))
        checkpointDao.upsert(updated)
        updated
    }

    private suspend fun snapshotSingleFile(dir: File, project: ProjectEntity, cleanRel: String) {
        val content = fileSystem.readFile(project, cleanRel).getOrNull()
        if (content != null) {
            val snapshotFile = resolveSafeSnapshotFile(dir, cleanRel) ?: return
            snapshotFile.parentFile?.mkdirs()
            snapshotFile.writeText(content, Charsets.UTF_8)
        } else {
            val absentFile = resolveSafeSnapshotFile(dir, "$cleanRel.__absent__") ?: return
            absentFile.parentFile?.mkdirs()
            absentFile.writeText("ABSENT", Charsets.UTF_8)
        }
    }

    suspend fun compareWithCurrent(
        project: ProjectEntity,
        checkpoint: CheckpointEntity
    ): List<CheckpointFileDiff> = withContext(Dispatchers.IO) {
        val snapDir = File(checkpoint.snapshotDirPath)
        if (!snapDir.exists()) return@withContext emptyList()
        val paths = checkpoint.modifiedFilesCsv.split(",").map(::normalizeRelPath).filter { it.isNotBlank() }
        paths.mapNotNull { rel ->
            val absentMarker = resolveSafeSnapshotFile(snapDir, "$rel.__absent__")
            val oldText = if (absentMarker != null && absentMarker.exists()) {
                ""
            } else {
                resolveSafeSnapshotFile(snapDir, rel)?.takeIf { it.exists() }?.readText(Charsets.UTF_8) ?: ""
            }
            val currentText = fileSystem.readFile(project, rel).getOrDefault("")
            if (oldText == currentText) return@mapNotNull null
            val lines = DiffEngine.computeUnifiedDiff(oldText, currentText)
            CheckpointFileDiff(
                relativePath = rel,
                lines = lines,
                addedCount = lines.count { it.type == com.example.editor.DiffLineType.ADDED },
                removedCount = lines.count { it.type == com.example.editor.DiffLineType.REMOVED }
            )
        }
    }

    suspend fun restoreCheckpoint(
        project: ProjectEntity,
        checkpoint: CheckpointEntity
    ): Result<Int> = restoreCheckpointDetailed(project, checkpoint).map { it.totalCount }

    suspend fun restoreCheckpointDetailed(
        project: ProjectEntity,
        checkpoint: CheckpointEntity
    ): Result<CheckpointRestoreSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val snapDir = File(checkpoint.snapshotDirPath)
            require(snapDir.exists()) { "Snapshot files are no longer on disk." }
            val paths = checkpoint.modifiedFilesCsv
                .split(",")
                .map(::normalizeRelPath)
                .filter { it.isNotBlank() }
                .distinct()

            val restoredFiles = mutableListOf<String>()
            val deletedFiles = mutableListOf<String>()

            for (rel in paths) {
                val absentMarker = resolveSafeSnapshotFile(snapDir, "$rel.__absent__")
                if (absentMarker != null && absentMarker.exists()) {
                    val delRes = fileSystem.deletePath(project, rel)
                    // Treat already-absent file as cleanly undone too
                    if (delRes.isSuccess || delRes.exceptionOrNull()?.message?.contains("not found", ignoreCase = true) == true) {
                        deletedFiles.add(rel)
                        pruneEmptyParentDirsIfPosix(project, rel)
                    }
                } else {
                    val snapFile = resolveSafeSnapshotFile(snapDir, rel)
                    if (snapFile != null && snapFile.exists()) {
                        fileSystem.writeFile(project, rel, snapFile.readText(Charsets.UTF_8)).getOrThrow()
                        restoredFiles.add(rel)
                    }
                }
            }
            CheckpointRestoreSummary(restoredFiles = restoredFiles, deletedFiles = deletedFiles)
        }
    }

    private fun pruneEmptyParentDirsIfPosix(project: ProjectEntity, relPath: String) {
        if (project.accessMode == WorkspaceFileSystem.ACCESS_SAF) return
        val root = runCatching { File(project.locationUriOrPath).canonicalFile }.getOrNull() ?: return
        var parent = runCatching { File(root, relPath).canonicalFile.parentFile }.getOrNull() ?: return
        val rootPath = root.path.trimEnd(File.separatorChar) + File.separatorChar
        while (parent.path.startsWith(rootPath) && parent != root) {
            val children = parent.listFiles()
            if (children != null && children.isEmpty()) {
                if (!parent.delete()) break
                parent = parent.parentFile ?: break
            } else {
                break
            }
        }
    }

    suspend fun deleteCheckpoint(checkpoint: CheckpointEntity) = withContext(Dispatchers.IO) {
        File(checkpoint.snapshotDirPath).deleteRecursively()
        checkpointDao.deleteById(checkpoint.id)
    }

    suspend fun deleteAllForProject(projectId: String) = withContext(Dispatchers.IO) {
        val existing = checkpointDao.getByProject(projectId)
        for (cp in existing) {
            runCatching { File(cp.snapshotDirPath).deleteRecursively() }
        }
        checkpointDao.deleteByProject(projectId)
    }

    private suspend fun pruneExcessCheckpointsForProject(projectId: String) {
        runCatching {
            val all = checkpointDao.getByProject(projectId)
            if (all.size > MAX_CHECKPOINTS_PER_PROJECT) {
                all.drop(MAX_CHECKPOINTS_PER_PROJECT).forEach { stale ->
                    runCatching { File(stale.snapshotDirPath).deleteRecursively() }
                    checkpointDao.deleteById(stale.id)
                }
            }
        }
    }

    suspend fun clearAllCheckpoints() = withContext(Dispatchers.IO) {
        snapshotsRoot().deleteRecursively()
        snapshotsRoot().mkdirs()
        checkpointDao.deleteAll()
    }

    companion object {
        internal const val MAX_CHECKPOINTS_PER_PROJECT = 25
    }
}
