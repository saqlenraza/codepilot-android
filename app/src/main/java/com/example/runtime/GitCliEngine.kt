package com.example.runtime

import org.eclipse.jgit.api.Git
import java.io.File

/**
 * Connects CodePilot's embedded Eclipse JGit engine directly to the Shell execution engine,
 * so `git --version`, `git init`, `git status`, `git add`, `git commit`, `git log`, `git branch`,
 * `git checkout`, `git diff`, `git remote`, `git pull`, `git push`, and `git clone` work natively
 * in both the Shell tab and the AI coding agent without external Android binaries.
 */
class GitCliEngine(private val gitEngine: GitEngine) {

    suspend fun execute(
        args: List<String>,
        workingDir: File,
        onLine: (String, Boolean) -> Unit
    ): Int {
        if (args.isEmpty() || args.first() in setOf("-h", "--help")) {
            onLine("usage: git <command> [<args>] (Eclipse JGit embedded)", false)
            onLine("Supported commands: -v/--version, init, status, add, commit, log, branch, checkout, switch, diff, remote, pull, push, clone", false)
            return 0
        }

        val sub = args.first()
        if (sub == "--version" || sub == "-v") {
            val jgitVer = Git::class.java.`package`?.implementationVersion
                ?.takeIf { it.isNotBlank() }
                ?: "5.13.3"
            onLine("git version $jgitVer (Eclipse JGit embedded)", false)
            return 0
        }

        return try {
            when (sub) {
                "init" -> {
                    val target = args.getOrNull(1)?.takeIf { !it.startsWith("-") }
                        ?.let { File(workingDir, it).apply { mkdirs() } }
                        ?: workingDir
                    gitEngine.initRepo(target).fold(
                        onSuccess = { msg -> onLine(msg, false); 0 },
                        onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                    )
                }

                "status" -> {
                    val st = gitEngine.status(workingDir)
                    if (!st.isGitRepo) {
                        onLine("fatal: not a git repository (or any of the parent directories): .git", true)
                        return 128
                    }
                    val shortMode = "-s" in args || "--short" in args
                    if (shortMode) {
                        st.modified.forEach { onLine(" M $it", false) }
                        st.added.forEach { onLine("A  $it", false) }
                        st.removed.forEach { onLine(" D $it", false) }
                        st.untracked.forEach { onLine("?? $it", false) }
                    } else {
                        onLine("On branch ${st.branch}", false)
                        if (st.totalChanges == 0) {
                            onLine("nothing to commit, working tree clean", false)
                        } else {
                            if (st.added.isNotEmpty()) {
                                onLine("Changes to be committed:", false)
                                st.added.forEach { onLine("\tnew file:   $it", false) }
                            }
                            if (st.modified.isNotEmpty() || st.removed.isNotEmpty()) {
                                onLine("Changes not staged for commit:", false)
                                st.modified.forEach { onLine("\tmodified:   $it", false) }
                                st.removed.forEach { onLine("\tdeleted:    $it", false) }
                            }
                            if (st.untracked.isNotEmpty()) {
                                onLine("Untracked files:", false)
                                st.untracked.forEach { onLine("\t$it", false) }
                            }
                        }
                    }
                    0
                }

                "add" -> {
                    val patterns = args.drop(1).filter { !it.startsWith("-") }
                    if (patterns.isEmpty()) {
                        onLine("Nothing specified, nothing added. Try `git add .`", true)
                        return 1
                    }
                    Git.open(workingDir).use { git ->
                        val addCmd = git.add()
                        val updateCmd = git.add().setUpdate(true)
                        for (p in patterns) {
                            val clean = if (p == "." || p == "-A" || p == "--all") "." else p.removePrefix("./")
                            addCmd.addFilepattern(clean)
                            updateCmd.addFilepattern(clean)
                        }
                        addCmd.call()
                        updateCmd.call()
                    }
                    0
                }

                "commit" -> {
                    val mIdx = args.indexOfFirst { it == "-m" || it == "--message" }
                    val msg = if (mIdx >= 0) args.getOrNull(mIdx + 1) else null
                    if (msg.isNullOrBlank()) {
                        onLine("error: please provide a commit message with `-m \"...\"`", true)
                        return 1
                    }
                    gitEngine.commitAll(workingDir, msg).fold(
                        onSuccess = { out -> onLine(out, false); 0 },
                        onFailure = { err -> onLine("fatal: ${err.message}", true); 1 }
                    )
                }

                "log" -> {
                    val oneline = "--oneline" in args
                    val nIdx = args.indexOf("-n")
                    val limit = if (nIdx >= 0) args.getOrNull(nIdx + 1)?.toIntOrNull() ?: 20 else 20
                    gitEngine.log(workingDir, maxCount = limit).fold(
                        onSuccess = { commits ->
                            if (commits.isEmpty()) {
                                onLine("No commits yet.", false)
                            } else {
                                commits.forEach { c ->
                                    if (oneline) {
                                        onLine("${c.shortHash} ${c.message.lines().first()}", false)
                                    } else {
                                        onLine("commit ${c.fullHash}", false)
                                        onLine("Author: ${c.author}", false)
                                        onLine("    ${c.message}", false)
                                        onLine("", false)
                                    }
                                }
                            }
                            0
                        },
                        onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                    )
                }

                "branch" -> {
                    val newName = args.drop(1).firstOrNull { !it.startsWith("-") }
                    if (newName != null) {
                        gitEngine.createAndCheckoutBranch(workingDir, newName).fold(
                            onSuccess = { out -> onLine(out, false); 0 },
                            onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                        )
                    } else {
                        val st = gitEngine.status(workingDir)
                        gitEngine.listBranches(workingDir).fold(
                            onSuccess = { list ->
                                list.forEach { b ->
                                    val prefix = if (b == st.branch) "* " else "  "
                                    onLine("$prefix$b", false)
                                }
                                0
                            },
                            onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                        )
                    }
                }

                "checkout", "switch" -> {
                    val create = "-b" in args || "-c" in args
                    val targetBranch = args.drop(1).lastOrNull { !it.startsWith("-") }
                    if (targetBranch.isNullOrBlank()) {
                        onLine("error: missing branch name", true)
                        return 1
                    }
                    val res = if (create) {
                        gitEngine.createAndCheckoutBranch(workingDir, targetBranch)
                    } else {
                        gitEngine.checkoutBranch(workingDir, targetBranch)
                    }
                    res.fold(
                        onSuccess = { out -> onLine(out, false); 0 },
                        onFailure = { err -> onLine("error: ${err.message}", true); 1 }
                    )
                }

                "diff" -> {
                    gitEngine.diff(workingDir).fold(
                        onSuccess = { out ->
                            if (out.isNotBlank()) out.lines().forEach { onLine(it, false) }
                            0
                        },
                        onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                    )
                }

                "remote" -> {
                    val subAction = args.getOrNull(1)
                    when (subAction) {
                        null, "-v", "--verbose" -> {
                            Git.open(workingDir).use { git ->
                                val remotes = git.remoteList().call()
                                remotes.forEach { r ->
                                    val uri = r.urIs.firstOrNull()?.toString().orEmpty()
                                    if (subAction == "-v" || subAction == "--verbose") {
                                        onLine("${r.name}\t$uri (fetch)", false)
                                        onLine("${r.name}\t$uri (push)", false)
                                    } else {
                                        onLine(r.name, false)
                                    }
                                }
                            }
                            0
                        }
                        "add", "set-url" -> {
                            val url = args.getOrNull(3) ?: args.getOrNull(2)
                            if (url.isNullOrBlank()) {
                                onLine("usage: git remote $subAction origin <url>", true)
                                return 1
                            }
                            gitEngine.setRemoteOrigin(workingDir, url).fold(
                                onSuccess = { out -> onLine(out, false); 0 },
                                onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                            )
                        }
                        else -> {
                            onLine("git remote: unsupported subcommand '$subAction'", true)
                            1
                        }
                    }
                }

                "pull" -> {
                    gitEngine.pull(workingDir).fold(
                        onSuccess = { out -> onLine(out, false); 0 },
                        onFailure = { err -> onLine("error: ${err.message}", true); 1 }
                    )
                }

                "push" -> {
                    gitEngine.push(workingDir).fold(
                        onSuccess = { out -> onLine(out, false); 0 },
                        onFailure = { err -> onLine("error: ${err.message}", true); 1 }
                    )
                }

                "clone" -> {
                    val url = args.getOrNull(1)
                    if (url.isNullOrBlank()) {
                        onLine("usage: git clone <repository-url> [directory]", true)
                        return 1
                    }
                    val folderName = args.getOrNull(2)
                        ?: url.trimEnd('/').substringAfterLast('/').removeSuffix(".git").ifBlank { "repo" }
                    val dest = File(workingDir, folderName)
                    onLine("Cloning into '${dest.name}'...", false)
                    gitEngine.cloneRepo(url, dest).fold(
                        onSuccess = { out -> onLine(out, false); 0 },
                        onFailure = { err -> onLine("fatal: ${err.message}", true); 128 }
                    )
                }

                else -> {
                    onLine(
                        "git: '$sub' is not implemented in embedded JGit CLI. Supported: -v/--version, init, status, add, commit, log, branch, checkout, switch, diff, remote, pull, push, clone.",
                        true
                    )
                    1
                }
            }
        } catch (e: Exception) {
            onLine("git error: ${e.message}", true)
            128
        }
    }
}
