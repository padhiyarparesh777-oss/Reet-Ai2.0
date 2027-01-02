package ai.antigem.data.teams.dev

import ai.antigem.data.teams.safety.Policy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Real workspace inspection, safety/destructive-action detection, concurrent file-conflict
 * tracking, and honest build/test verification. Never fakes pass results.
 */
object DevWorkspaceGuard {
    private const val MAX_SCAN_FILES = 160
    private const val CMD_TIMEOUT_SEC = 180L
    /** Gradle/Android builds can take minutes on a phone; allow them to finish instead of failing on a short timeout. */
    private const val GRADLE_TIMEOUT_SEC = 600L
    private const val MAX_OUTPUT_CHARS = 2_400

    private val skipDirs = setOf(
        ".git", "build", ".gradle", "node_modules", ".kotlin", ".idea", "dist", "out", "target", "__pycache__", ".dart_tool"
    )

    private val credentialPatterns = listOf(
        Regex("\\.env(\\b|\\.)", RegexOption.IGNORE_CASE),
        Regex("keystore|\\.jks|\\.p12|credentials\\.json|secrets?\\.(json|yaml|yml|xml|properties)", RegexOption.IGNORE_CASE),
        Regex("\\b(api[_-]?key|secret[_-]?key|access[_-]?token|private[_-]?key|password)\\s*[:=]\\s*['\"]?[A-Za-z0-9_\\-./+=]{8,}", RegexOption.IGNORE_CASE),
        Regex("\\b(sk|pk|rk)-[A-Za-z0-9_-]{16,}"),
        Regex("gh[pousr]_[A-Za-z0-9]{20,}"),
        Regex("AKIA[0-9A-Z]{16}")
    )

    private val irreversiblePatterns = listOf(
        Regex("\\bdrop\\s+(table|database|schema)\\b", RegexOption.IGNORE_CASE),
        Regex("\\btruncate\\s+table\\b", RegexOption.IGNORE_CASE),
        Regex("\\bgit\\s+push\\s+.*(--force|-f)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bgit\\s+reset\\s+--hard\\b", RegexOption.IGNORE_CASE),
        Regex("\\brm\\s+-rf\\s+(/|~|\\.|\\*|src|app)\\b"),
        Regex("\\b(firebase\\s+deploy|vercel\\s+--prod|fly\\s+deploy|npm\\s+publish|pnpm\\s+publish)\\b", RegexOption.IGNORE_CASE),
        Regex("\\bproduction\\s+(deploy|delete|drop|wipe|migrate)\\b", RegexOption.IGNORE_CASE)
    )

    /** path -> active claim (runId, agent, since). */
    private val fileLocks = ConcurrentHashMap<String, DevFileConflict>()

    // ------------------------------------------------------------------ safety checks

    /**
     * Checks a user request, plan, or command text for destructive operations, production deployments,
     * irreversible git/DB actions, or potential credential exposure. Returns a human reason or null.
     */
    fun safetyRiskReason(text: String): String? {
        if (text.isBlank()) return null
        if (Policy.isOutward("bash", text)) return "Contains an outward/deploy operation (git push, publish, deploy, or remote write)."
        if (Policy.isRisky(text)) return "Contains a risky system/destructive command (e.g. rm -rf, reset --hard, force flag)."
        if (irreversiblePatterns.any { it.containsMatchIn(text) }) return "Mentions an irreversible or production operation requiring explicit approval."
        if (credentialPatterns.any { it.containsMatchIn(text) }) return "Touches potential credentials, keys, tokens, or secret files."
        return null
    }

    // ------------------------------------------------------------------ file conflict detection

    /**
     * Attempts to claim [paths] for [runId] / [agent]. Returns any conflicts held by another run.
     */
    fun claimFiles(runId: String, agent: String, paths: Collection<String>): List<DevFileConflict> {
        val now = System.currentTimeMillis()
        val conflicts = mutableListOf<DevFileConflict>()
        for (raw in paths) {
            val normalized = raw.trim().replace('\\', '/')
            if (normalized.isEmpty()) continue
            val claim = DevFileConflict(normalized, runId, agent, now)
            val existing = fileLocks.putIfAbsent(normalized, claim)
            if (existing != null && existing.heldByRunId != runId) {
                conflicts += existing
            }
        }
        return conflicts
    }

    fun releaseRunFiles(runId: String) {
        fileLocks.entries.removeIf { it.value.heldByRunId == runId }
    }

    fun activeConflicts(): List<DevFileConflict> = fileLocks.values.toList()

    // ------------------------------------------------------------------ codebase inspection

    suspend fun inspect(workspacePath: String): DevWorkspaceSnapshot = withContext(Dispatchers.IO) {
        val dir = File(workspacePath)
        if (!dir.exists() || !dir.isDirectory) {
            return@withContext DevWorkspaceSnapshot(
                rootPath = workspacePath,
                projectKind = "missing",
                fileCount = 0,
                topFiles = emptyList(),
                gitBranch = "",
                gitStatusShort = "",
                gitDiffStat = "",
                suggestedTestCommand = null,
                suggestedBuildCommand = null
            )
        }

        val files = ArrayList<String>(MAX_SCAN_FILES)
        walkBounded(dir, dir, files, depth = 0, maxDepth = 5)
        val projectKind = detectProjectKind(dir)
        val (testCmd, buildCmd) = detectVerificationCommands(dir, projectKind)

        val gitBranch = if (File(dir, ".git").exists()) runShell(dir, "git rev-parse --abbrev-ref HEAD", 10).outputTail.trim() else ""
        val gitStatus = if (File(dir, ".git").exists()) runShell(dir, "git status --short", 15).outputTail.trim() else ""
        val gitDiffStat = if (File(dir, ".git").exists()) runShell(dir, "git diff --stat", 15).outputTail.trim() else ""

        DevWorkspaceSnapshot(
            rootPath = dir.absolutePath,
            projectKind = projectKind,
            fileCount = files.size,
            topFiles = files,
            gitBranch = gitBranch,
            gitStatusShort = gitStatus,
            gitDiffStat = gitDiffStat,
            suggestedTestCommand = testCmd,
            suggestedBuildCommand = buildCmd
        )
    }

    suspend fun gitStatusFiles(workspacePath: String): Set<String> = withContext(Dispatchers.IO) {
        val dir = File(workspacePath)
        if (!File(dir, ".git").exists()) return@withContext emptySet()
        val out = runShell(dir, "git status --porcelain", 15).outputTail
        out.lineSequence()
            .map { it.trimEnd() }
            .filter { it.length > 3 }
            .map { line ->
                val raw = line.substring(3).trim()
                if (" -> " in raw) raw.substringAfter(" -> ").trim() else raw
            }
            .filter { it.isNotBlank() }
            .toSet()
    }

    suspend fun gitDiffSnippet(workspacePath: String, maxChars: Int = 6_000): String = withContext(Dispatchers.IO) {
        val dir = File(workspacePath)
        if (!File(dir, ".git").exists()) return@withContext ""
        val diff = runShellFull(dir, "git diff --no-color", 20, maxChars)
        val untracked = runShell(dir, "git ls-files --others --exclude-standard", 10).outputTail.trim()
        buildString {
            if (diff.isNotBlank()) appendLine(diff)
            if (untracked.isNotBlank()) {
                appendLine()
                appendLine("Untracked new files:")
                appendLine(untracked.take(1_000))
            }
        }.trim()
    }

    // ------------------------------------------------------------------ build & test verification

    suspend fun verify(workspacePath: String, config: DevTeamConfig): DevVerificationSummary = withContext(Dispatchers.IO) {
        val dir = File(workspacePath)
        if (!dir.exists() || !dir.isDirectory) {
            return@withContext DevVerificationSummary("SKIPPED", "SKIPPED", emptyList(), "missing")
        }
        val kind = detectProjectKind(dir)
        val (testCmd, buildCmd) = detectVerificationCommands(dir, kind)
        val steps = mutableListOf<DevVerificationStep>()

        val testStatus = if (!config.autoVerifyTests) {
            "SKIPPED"
        } else if (testCmd == null) {
            steps += DevVerificationStep("TEST", "none detected", "SKIPPED", null, 0L, "No runnable test toolchain detected for $kind project.")
            "SKIPPED"
        } else {
            val res = runShell(dir, testCmd, timeoutFor(testCmd))
            val status = if (res.exitCode == 0) "PASSED" else "FAILED"
            steps += DevVerificationStep("TEST", testCmd, status, res.exitCode, res.durationMs, res.outputTail)
            status
        }

        val buildStatus = if (!config.autoVerifyBuild) {
            "SKIPPED"
        } else if (buildCmd == null) {
            steps += DevVerificationStep("BUILD", "none detected", "SKIPPED", null, 0L, "No runnable build toolchain detected for $kind project.")
            "SKIPPED"
        } else {
            val res = runShell(dir, buildCmd, timeoutFor(buildCmd))
            val status = if (res.exitCode == 0) "PASSED" else "FAILED"
            steps += DevVerificationStep("BUILD", buildCmd, status, res.exitCode, res.durationMs, res.outputTail)
            status
        }

        DevVerificationSummary(buildStatus = buildStatus, testStatus = testStatus, steps = steps, projectKind = kind)
    }

    private fun timeoutFor(command: String): Long =
        if (command.contains("gradlew") || command.contains("gradle ")) GRADLE_TIMEOUT_SEC else CMD_TIMEOUT_SEC

    private fun detectProjectKind(dir: File): String = when {
        File(dir, "gradlew").exists() || File(dir, "settings.gradle.kts").exists() || File(dir, "build.gradle.kts").exists() -> "gradle-kotlin"
        File(dir, "package.json").exists() && File(dir, "pnpm-lock.yaml").exists() -> "node-pnpm"
        File(dir, "package.json").exists() -> "node-npm"
        File(dir, "Cargo.toml").exists() -> "rust-cargo"
        File(dir, "go.mod").exists() -> "go"
        File(dir, "pyproject.toml").exists() || File(dir, "requirements.txt").exists() -> "python"
        else -> "generic"
    }

    private fun detectVerificationCommands(dir: File, kind: String): Pair<String?, String?> {
        fun hasBin(name: String): Boolean = runCatching {
            val p = ProcessBuilder("sh", "-c", "command -v $name >/dev/null 2>&1").start()
            p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
        }.getOrDefault(false)

        return when (kind) {
            "gradle-kotlin" -> {
                if (!File(dir, "gradlew").exists()) null to null
                else {
                    // On AntiGem's Android setup Java lives inside the Ubuntu container: `adev` runs the Gradle
                    // wrapper with the Android SDK/JDK on PATH. On a normal machine plain `java` is enough.
                    val prefix = when {
                        hasBin("java") -> ""
                        hasBin("adev") -> "adev "
                        else -> null
                    }
                    if (prefix == null) null to null
                    else if (prefix.isEmpty()) "./gradlew test --no-daemon" to "./gradlew compileDebugKotlin --no-daemon"
                    else "adev './gradlew test --no-daemon'" to "adev './gradlew compileDebugKotlin --no-daemon'"
                }
            }
            "node-pnpm" -> {
                if (!hasBin("pnpm")) null to null
                else {
                    val pkg = runCatching { File(dir, "package.json").readText() }.getOrDefault("")
                    val t = if (pkg.contains("\"test\"")) "pnpm test" else null
                    val b = if (pkg.contains("\"build\"")) "pnpm run build" else null
                    t to b
                }
            }
            "node-npm" -> {
                if (!hasBin("npm")) null to null
                else {
                    val pkg = runCatching { File(dir, "package.json").readText() }.getOrDefault("")
                    val t = if (pkg.contains("\"test\"")) "npm test" else null
                    val b = if (pkg.contains("\"build\"")) "npm run build" else null
                    t to b
                }
            }
            "rust-cargo" -> if (!hasBin("cargo")) null to null else "cargo test" to "cargo check"
            "go" -> if (!hasBin("go")) null to null else "go test ./..." to "go build ./..."
            "python" -> {
                val py = when {
                    hasBin("pytest") -> "pytest"
                    hasBin("python3") -> "python3 -m unittest"
                    else -> null
                }
                py to null
            }
            else -> null to null
        }
    }

    private fun walkBounded(root: File, cur: File, out: MutableList<String>, depth: Int, maxDepth: Int) {
        if (depth > maxDepth || out.size >= MAX_SCAN_FILES) return
        val entries = cur.listFiles()?.sortedBy { it.name } ?: return
        for (f in entries) {
            if (out.size >= MAX_SCAN_FILES) return
            if (f.name in skipDirs) continue
            if (f.isDirectory) {
                walkBounded(root, f, out, depth + 1, maxDepth)
            } else {
                val rel = f.relativeTo(root).path.replace('\\', '/')
                out += rel
            }
        }
    }

    private data class ShellOut(val exitCode: Int, val durationMs: Long, val outputTail: String)

    private fun runShell(dir: File, command: String, timeoutSec: Long): ShellOut {
        val started = System.currentTimeMillis()
        var proc: Process? = null
        return try {
            proc = ProcessBuilder("sh", "-c", command).directory(dir).redirectErrorStream(true).start()
            val tailBuf = StringBuilder()
            val maxKeep = MAX_OUTPUT_CHARS * 4
            val reader = Thread {
                runCatching {
                    proc!!.inputStream.bufferedReader().use { r ->
                        val chunk = CharArray(2048)
                        while (true) {
                            val n = r.read(chunk)
                            if (n <= 0) break
                            synchronized(tailBuf) {
                                tailBuf.append(chunk, 0, n)
                                if (tailBuf.length > maxKeep) {
                                    tailBuf.delete(0, tailBuf.length - maxKeep)
                                }
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                reader.join(2_000L)
                val text = synchronized(tailBuf) { tailBuf.toString().takeLast(MAX_OUTPUT_CHARS) }
                ShellOut(-1, System.currentTimeMillis() - started, "Command timed out after ${timeoutSec}s.\n$text")
            } else {
                reader.join(2_000L)
                val text = synchronized(tailBuf) { tailBuf.toString().takeLast(MAX_OUTPUT_CHARS) }
                ShellOut(proc.exitValue(), System.currentTimeMillis() - started, text)
            }
        } catch (t: Throwable) {
            proc?.destroyForcibly()
            ShellOut(-1, System.currentTimeMillis() - started, "Execution error: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun runShellFull(dir: File, command: String, timeoutSec: Long, maxChars: Int): String {
        var proc: Process? = null
        return try {
            proc = ProcessBuilder("sh", "-c", command).directory(dir).redirectErrorStream(true).start()
            val headBuf = StringBuilder()
            val reader = Thread {
                runCatching {
                    proc!!.inputStream.bufferedReader().use { r ->
                        val chunk = CharArray(2048)
                        while (true) {
                            val n = r.read(chunk)
                            if (n <= 0) break
                            synchronized(headBuf) {
                                if (headBuf.length < maxChars) {
                                    val take = minOf(n, maxChars - headBuf.length)
                                    headBuf.append(chunk, 0, take)
                                }
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) proc.destroyForcibly()
            reader.join(2_000L)
            synchronized(headBuf) { headBuf.toString().take(maxChars) }
        } catch (_: Throwable) {
            proc?.destroyForcibly()
            ""
        }
    }
}
