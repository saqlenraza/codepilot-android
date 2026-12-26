package com.example.filesystem

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ProjectEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SafLargeFileStagingTest {

    private lateinit var context: Context
    private lateinit var safRootDir: File
    private lateinit var fileSystem: WorkspaceFileSystem
    private lateinit var safProject: ProjectEntity

    private class FileBackedSafAdapter(private val rootDir: File) : SafAdapter {
        override fun resolveRoot(uriString: String): DocumentFile = DocumentFile.fromFile(rootDir)

        override fun openInputStream(uri: Uri): InputStream? {
            val f = File(uri.path ?: return null)
            return if (f.exists()) FileInputStream(f) else null
        }

        override fun openOutputStream(uri: Uri, mode: String): OutputStream? {
            val f = File(uri.path ?: return null)
            f.parentFile?.mkdirs()
            return FileOutputStream(f, mode.contains("a"))
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        safRootDir = File(context.cacheDir, "test_saf_root_${System.nanoTime()}").apply { mkdirs() }
        fileSystem = WorkspaceFileSystem(
            context = context,
            safAdapter = FileBackedSafAdapter(safRootDir)
        )
        safProject = ProjectEntity(
            id = "proj_saf_${System.nanoTime()}",
            displayName = "SafApkProject",
            accessMode = WorkspaceFileSystem.ACCESS_SAF,
            locationUriOrPath = Uri.fromFile(safRootDir).toString(),
            projectType = "Generic",
            excludedDirsCsv = ".git,node_modules,build,.gradle"
        )
    }

    @After
    fun tearDown() {
        safRootDir.deleteRecursively()
        File(fileSystem.stagingRootDir(), safProject.id).deleteRecursively()
    }

    @Test
    fun safLargeFileFlow_20MbMirrored_60MbSkippedThenStaged_andNormalEditSyncsBack() = runBlocking {
        // 1. Populate SAF folder:
        //    - notes.txt (normal text file)
        //    - node_modules/ignored.bin (excluded dir -> must never be mirrored or staged)
        //    - medium.bin (20 MB -> eagerly mirrored and visible in ls)
        //    - MovieBox.apk (60 MB valid ZIP -> skipped with notice until stage_file)
        val notesFile = File(safRootDir, "notes.txt").apply {
            writeText("original content\n")
        }
        val excludedFile = File(safRootDir, "node_modules/ignored.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(1024) { 7 })
        }
        val mediumFile = File(safRootDir, "medium.bin")
        writeFixedSizeFile(mediumFile, 20L * 1024L * 1024L)

        val apkFile = File(safRootDir, "MovieBox.apk")
        writeStoredZipWithPayload(apkFile, payloadBytes = 60L * 1024L * 1024L)
        assertTrue("MovieBox.apk must be >= 60 MB", apkFile.length() >= 60L * 1024L * 1024L)

        // 2. First mirror walk: 20 MB appears in ls, 60 MB shows skipped notice, node_modules ignored
        val firstReport = fileSystem.ensurePosixWorkingDirWithReport(safProject).getOrThrow()
        assertFalse("First walk must not be from cache", firstReport.fromCache)

        val lsBefore = runHostCommand(firstReport.directory, "ls", "-1")
        assertTrue("20 MB file must appear in ls:\n$lsBefore", lsBefore.lines().contains("medium.bin"))
        assertTrue("Normal file must appear in ls:\n$lsBefore", lsBefore.lines().contains("notes.txt"))
        assertFalse("60 MB file must NOT be mirrored before stage_file:\n$lsBefore", lsBefore.lines().contains("MovieBox.apk"))
        assertFalse("Excluded node_modules must NOT be mirrored:\n$lsBefore", lsBefore.lines().contains("node_modules"))
        assertFalse(File(firstReport.directory, "node_modules/ignored.bin").exists())

        val notice = firstReport.formatSkippedNotice()
        assertNotNull("Skipped notice must be reported for 60 MB file", notice)
        assertTrue(
            "Skipped notice must mention MovieBox.apk and stage_file, got: $notice",
            notice!!.contains("Not mirrored (over limit): MovieBox.apk") && notice.contains("Use stage_file to import it.")
        )
        assertFalse("Excluded files must not appear in skipped notice", notice.contains("ignored.bin"))

        // 3. Second call uses cache (no re-walk)
        val cachedReport = fileSystem.ensurePosixWorkingDirWithReport(safProject).getOrThrow()
        assertTrue("Second mirror call must hit cache", cachedReport.fromCache)
        assertEquals(firstReport.skippedFiles, cachedReport.skippedFiles)

        // 4. Attempting to stage a file in excludedDirsCsv must fail
        val excludedStage = fileSystem.stageFile(safProject, "node_modules/ignored.bin")
        assertTrue("Staging excluded directory file must fail", excludedStage.isFailure)
        assertTrue(excludedFile.exists())

        // 5. stage_file("MovieBox.apk") streams with progress and exposes it to ls and unzip -l
        val progressSamples = mutableListOf<Long>()
        val staged = fileSystem.stageFile(safProject, "MovieBox.apk") { copied, _ ->
            progressSamples.add(copied)
        }.getOrThrow()
        assertEquals("MovieBox.apk", staged.relativePath)
        assertTrue("Expected progress updates while streaming 60 MB", progressSamples.isNotEmpty())
        assertEquals(apkFile.length(), staged.stagedFile.length())
        assertTrue(fileSystem.isFileStaged(safProject, "MovieBox.apk"))

        val lsAfter = runHostCommand(firstReport.directory, "ls", "-1")
        assertTrue("60 MB file must appear in ls after stage_file:\n$lsAfter", lsAfter.lines().contains("MovieBox.apk"))

        // Verify unzip -l (or ZipFile if unzip binary is absent in minimal container) lists AndroidManifest.xml
        val unzipCheck = runCatching { runHostCommand(firstReport.directory, "unzip", "-l", "MovieBox.apk") }.getOrNull()
        if (unzipCheck != null && unzipCheck.contains("AndroidManifest.xml")) {
            assertTrue(unzipCheck.contains("payload.bin"))
        } else {
            ZipFile(staged.stagedFile).use { zip ->
                assertNotNull("Zip must contain AndroidManifest.xml", zip.getEntry("AndroidManifest.xml"))
                assertNotNull("Zip must contain payload.bin", zip.getEntry("payload.bin"))
            }
        }

        // Skipped notice should now be clear since MovieBox.apk is staged
        val postStageReport = fileSystem.ensurePosixWorkingDirWithReport(safProject).getOrThrow()
        assertNull("After stage_file, MovieBox.apk should no longer be reported as skipped", postStageReport.formatSkippedNotice())

        // 6. Editing a normal file in staging and syncing back updates the original SAF folder
        //    without needlessly re-uploading untouched 20 MB / 60 MB binaries
        val stagedNotes = File(firstReport.directory, "notes.txt")
        val futureTs = System.currentTimeMillis() + 5_000L
        stagedNotes.writeText("edited in staging\n")
        stagedNotes.setLastModified(futureTs)

        val syncReport = fileSystem.syncStagingBackToSaf(safProject).getOrThrow()
        assertEquals("Only the edited normal file should be pushed back", 1, syncReport.pushedFiles)
        assertEquals("edited in staging\n", notesFile.readText())
    }

    private fun writeFixedSizeFile(target: File, totalBytes: Long) {
        val chunk = ByteArray(1024 * 1024) { 0x42 }
        BufferedOutputStream(FileOutputStream(target), 128 * 1024).use { out ->
            var remaining = totalBytes
            while (remaining > 0L) {
                val n = minOf(chunk.size.toLong(), remaining).toInt()
                out.write(chunk, 0, n)
                remaining -= n
            }
        }
    }

    private fun writeStoredZipWithPayload(target: File, payloadBytes: Long) {
        val manifestBytes = "<manifest package=\"com.example.moviebox\"/>".toByteArray()
        val chunk = ByteArray(1024 * 1024) { 0x5A }
        val payloadCrc = CRC32().apply {
            var rem = payloadBytes
            while (rem > 0L) {
                val n = minOf(chunk.size.toLong(), rem).toInt()
                update(chunk, 0, n)
                rem -= n
            }
        }.value

        ZipOutputStream(BufferedOutputStream(FileOutputStream(target), 128 * 1024)).use { zos ->
            val manifestEntry = ZipEntry("AndroidManifest.xml")
            zos.putNextEntry(manifestEntry)
            zos.write(manifestBytes)
            zos.closeEntry()

            val payloadEntry = ZipEntry("payload.bin").apply {
                method = ZipEntry.STORED
                size = payloadBytes
                compressedSize = payloadBytes
                crc = payloadCrc
            }
            zos.putNextEntry(payloadEntry)
            var rem = payloadBytes
            while (rem > 0L) {
                val n = minOf(chunk.size.toLong(), rem).toInt()
                zos.write(chunk, 0, n)
                rem -= n
            }
            zos.closeEntry()
        }
    }

    private fun runHostCommand(dir: File, vararg cmd: String): String {
        val proc = ProcessBuilder(*cmd)
            .directory(dir)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText()
        val exit = proc.waitFor()
        if (exit != 0) throw IllegalStateException("Command ${cmd.joinToString(" ")} failed ($exit): $output")
        return output
    }
}
