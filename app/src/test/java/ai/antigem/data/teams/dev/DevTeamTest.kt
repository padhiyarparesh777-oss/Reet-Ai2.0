package ai.antigem.data.teams.dev

import ai.antigem.data.teams.TeamJson
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for the Autonomous AI Software Development Team core logic. */
class DevTeamTest {

    @After
    fun tearDown() {
        DevWorkspaceGuard.releaseRunFiles("run-a")
        DevWorkspaceGuard.releaseRunFiles("run-b")
        DevModelRouter.clearCooldowns()
    }

    @Test
    fun safetyGateBlocksDestructiveAndCredentialActions() {
        assertNotNull(DevWorkspaceGuard.safetyRiskReason("git push --force origin main"))
        assertNotNull(DevWorkspaceGuard.safetyRiskReason("Please run DROP TABLE users"))
        assertNotNull(DevWorkspaceGuard.safetyRiskReason("firebase deploy --only functions"))
        assertNotNull(DevWorkspaceGuard.safetyRiskReason("rm -rf app"))
        assertNotNull(DevWorkspaceGuard.safetyRiskReason("Update api_key = 'sk_test_1234567890abcdef'"))
        assertNull(DevWorkspaceGuard.safetyRiskReason("Fix continuous listening bug in floating orb YouTube player"))
    }

    @Test
    fun fileClaimsDetectCrossRunConflictsAndReleaseCleanly() {
        assertTrue(DevWorkspaceGuard.claimFiles("run-a", "AGY", listOf("src/Main.kt", "src/Ui.kt")).isEmpty())
        // Re-claiming own files is allowed
        assertTrue(DevWorkspaceGuard.claimFiles("run-a", "AGY", listOf("src/Main.kt")).isEmpty())
        // Different run trying to touch same file reports conflict
        val conflicts = DevWorkspaceGuard.claimFiles("run-b", "AGY", listOf("src/Main.kt", "src/Other.kt"))
        assertEquals(1, conflicts.size)
        assertEquals("src/Main.kt", conflicts[0].path)
        assertEquals("run-a", conflicts[0].heldByRunId)
        // Releasing run-a clears the lock
        DevWorkspaceGuard.releaseRunFiles("run-a")
        assertTrue(DevWorkspaceGuard.claimFiles("run-b", "AGY", listOf("src/Main.kt")).isEmpty())
    }

    @Test
    fun modelCooldownRecordsAndClearsProperly() {
        DevModelRouter.recordFailure(AgentKind.OPENCODE, "model-x", "rate limit")
        assertEquals("rate limit", DevModelRouter.cooldownReason(AgentKind.OPENCODE, "model-x"))
        DevModelRouter.recordSuccess(AgentKind.OPENCODE, "model-x")
        assertNull(DevModelRouter.cooldownReason(AgentKind.OPENCODE, "model-x"))
    }

    @Test
    fun voiceReporterReflectsHonestVerificationStatus() {
        val passed = DevTaskRecord(
            runId = "dev_1",
            taskNum = 1,
            userRequest = "Fix floating orb YouTube integration",
            workspacePath = "/tmp/demo",
            stage = DevStage.COMPLETED,
            filesModified = listOf("a.kt", "b.kt", "c.kt", "d.kt"),
            verification = DevVerificationSummary(buildStatus = "PASSED", testStatus = "PASSED")
        )
        val msgPassed = DevVoiceReporter.buildCompletionMessage(passed)
        assertTrue(msgPassed.contains("Task complete!"))
        assertTrue(msgPassed.contains("4 files update hui hain"))
        assertTrue(msgPassed.contains("Build aur tests dono successful rahe"))

        val skipped = passed.copy(
            filesModified = listOf("a.kt"),
            verification = DevVerificationSummary(buildStatus = "SKIPPED", testStatus = "SKIPPED")
        )
        val msgSkipped = DevVoiceReporter.buildCompletionMessage(skipped)
        assertTrue(msgSkipped.contains("1 file update hui hai"))
        assertTrue(msgSkipped.contains("skip"))

        val failed = passed.copy(stage = DevStage.FAILED, errorMessage = "Compile error in Foo.kt")
        val msgFailed = DevVoiceReporter.buildCompletionMessage(failed)
        assertTrue(msgFailed.contains("fail"))
        assertTrue(msgFailed.contains("Compile error in Foo.kt"))

        val cancelled = passed.copy(stage = DevStage.CANCELLED)
        assertTrue(DevVoiceReporter.buildCompletionMessage(cancelled).contains("cancel"))
    }

    @Test
    fun devTaskRecordAndConfigSerializeRoundTrip() {
        val cfg = DevTeamConfig(
            leaderAgent = "CLAUDE",
            executorAgent = "AGY",
            routeChatboxToDevTeam = true,
            voiceReportEnabled = true,
            voiceSpeakProgress = false,
            maxCorrectionRetries = 4,
            roleModels = mapOf(DevRole.PLANNING.name to "opencode/model-pro")
        )
        val cfgJson = TeamJson.encodeToString(DevTeamConfig.serializer(), cfg)
        val decodedCfg = TeamJson.decodeFromString(DevTeamConfig.serializer(), cfgJson)
        assertEquals(cfg, decodedCfg)
        assertEquals("CLAUDE", decodedCfg.leaderAgent)
        assertEquals("AGY", decodedCfg.executorAgent)
        assertTrue(decodedCfg.routeChatboxToDevTeam)

        val record = DevTaskRecord(
            runId = "dev_abc",
            taskNum = 7,
            userRequest = "Refactor logger",
            workspacePath = "/home/user/app",
            stage = DevStage.COMPLETED,
            reviewVerdict = "PASS",
            reviewFindings = listOf("No regressions found"),
            filesModified = listOf("Logger.kt"),
            fileChanges = listOf(DevFileChange("Logger.kt", "AGY", DevStage.IMPLEMENTING.name, 1, 100L)),
            logs = listOf(DevLogEntry(1L, 100L, DevStage.COMPLETED.name, "SYSTEM", "", "OK", "Done"))
        )
        val recJson = TeamJson.encodeToString(DevTaskRecord.serializer(), record)
        val decodedRec = TeamJson.decodeFromString(DevTaskRecord.serializer(), recJson)
        assertEquals(record.runId, decodedRec.runId)
        assertEquals(record.taskNum, decodedRec.taskNum)
        assertEquals(record.reviewVerdict, decodedRec.reviewVerdict)
        assertEquals(record.filesModified, decodedRec.filesModified)
    }

    @Test
    fun workspaceInspectHandlesMissingFolderGracefully() = runBlocking {
        val snap = DevWorkspaceGuard.inspect("/nonexistent/path/that/does/not/exist")
        assertEquals("missing", snap.projectKind)
        assertEquals(0, snap.fileCount)
        assertNull(snap.suggestedTestCommand)
    }
}
