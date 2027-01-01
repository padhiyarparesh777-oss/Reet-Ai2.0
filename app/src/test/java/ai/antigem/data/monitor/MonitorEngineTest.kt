package ai.antigem.data.monitor

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

class MonitorEngineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newStorage(): MonitorStorage = MonitorStorage(File(tempFolder.newFolder(), "monitor"))

    private fun newCollector(
        storage: MonitorStorage,
        nowRef: () -> Long = { 1_767_225_600_000L } // 2026-01-01T00:00:00Z
    ): MonitorEventCollector = MonitorEventCollector(
        storage = storage,
        packageName = "com.reet20",
        appVersion = "2.0.0 (200)",
        clock = nowRef
    )

    // 1. Event collection
    @Test
    fun `event collection stores event and updates health snapshot`() = runTest {
        val storage = newStorage()
        val collector = newCollector(storage)
        collector.loadInitial(true, false, MonitorRetentionPolicy(), 0L)

        val stored = collector.record(
            source = "AgyOkHttpClient",
            message = "HTTP 503 service unavailable",
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.API,
            context = mapOf("httpCode" to "503", "path" to "/api/status")
        )

        assertNotNull(stored)
        assertEquals(1, collector.events.value.size)
        assertEquals(1, collector.health.value.totalEvents)
        assertTrue(collector.health.value.isMonitoringActive)
        assertEquals("AgyOkHttpClient", collector.events.value.first().source)
    }

    // 2. Timestamp accuracy
    @Test
    fun `timestamp formatting includes timezone offset and matches exact wall clock`() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val ts = 1_767_225_600_000L // 2026-01-01T00:00:00.000Z == 05:30 IST
        val iso = MonitorTime.formatIso(ts, tz)
        assertTrue("Expected +05:30 in $iso", iso.endsWith("+05:30"))
        assertTrue("Expected 2026-01-01T05:30:00.000 in $iso", iso.startsWith("2026-01-01T05:30:00.000"))
    }

    // 3. Error classification
    @Test
    fun `rule engine classifies categories and severities accurately`() {
        val oomCat = MonitorRuleEngine.classifyCategory("App", "java.lang.OutOfMemoryError", "heap full")
        assertEquals(MonitorCategory.MEMORY, oomCat)
        assertEquals(MonitorSeverity.CRITICAL, MonitorRuleEngine.classifySeverity(oomCat, "java.lang.OutOfMemoryError", "heap full"))

        val timeoutCat = MonitorRuleEngine.classifyCategory("AgyOkHttpClient", "java.net.SocketTimeoutException", "Read timed out")
        assertEquals(MonitorCategory.TIMEOUT, timeoutCat)

        val voiceCat = MonitorRuleEngine.classifyCategory("AgyVoiceDiagnostics", null, "Microphone init failed")
        assertEquals(MonitorCategory.VOICE, voiceCat)

        val autoCat = MonitorRuleEngine.classifyCategory("AndroidAutomation", "ActivityNotFoundException", "No app can handle")
        assertEquals(MonitorCategory.AUTOMATION, autoCat)

        val crashCat = MonitorRuleEngine.classifyCategory("CrashHandler", "java.lang.IllegalStateException", "boom")
        assertEquals(MonitorCategory.CRASH, crashCat)
        assertEquals(MonitorSeverity.CRITICAL, MonitorRuleEngine.classifySeverity(crashCat, "java.lang.IllegalStateException", "boom"))
    }

    // 4. Duplicate detection
    @Test
    fun `duplicate errors within window increment occurrences instead of duplicating rows`() = runTest {
        var now = 1_767_225_600_000L
        val storage = newStorage()
        val collector = newCollector(storage) { now }
        collector.loadInitial(true, false, MonitorRetentionPolicy(), now)

        val first = collector.record(
            source = "AgyOkHttpClient",
            message = "SocketTimeoutException on request 123456",
            category = MonitorCategory.TIMEOUT,
            timestampMs = now
        )
        now += 3_000L
        val second = collector.record(
            source = "AgyOkHttpClient",
            message = "SocketTimeoutException on request 987654",
            category = MonitorCategory.TIMEOUT,
            timestampMs = now
        )

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(1, collector.events.value.size)
        assertEquals(2, collector.events.value.first().occurrences)
        assertEquals(first!!.id, second!!.id)
    }

    // 5. Storage recovery (corrupt JSONL line skipped cleanly)
    @Test
    fun `storage recovers valid events when corrupt JSONL lines exist`() = runTest {
        val dir = File(tempFolder.newFolder(), "monitor")
        val storage = MonitorStorage(dir)
        val valid = MonitorEvent(
            id = "ev-valid-1",
            source = "LocalServerManager",
            message = "Port busy",
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.BACKGROUND_SERVICE,
            fingerprint = "fp1"
        )
        storage.appendEvent(valid)
        File(dir, "events.jsonl").appendText("{corrupt json line\n\nnot-json-at-all\n")

        val reloaded = MonitorStorage(dir).loadEvents()
        assertEquals(1, reloaded.size)
        assertEquals("ev-valid-1", reloaded.first().id)
    }

    // 6. Retention limits & 8. Crash report preservation
    @Test
    fun `retention bounds event count and preserves critical crash reports`() {
        val now = 1_767_225_600_000L
        val oldCrash = MonitorEvent(
            id = "crash-old",
            timestampMs = now - 60L * 24 * 60 * 60 * 1000L, // 60 days old
            severity = MonitorSeverity.CRITICAL,
            category = MonitorCategory.CRASH,
            source = "CrashHandler",
            message = "Fatal NPE",
            isPreservedCrash = true,
            fingerprint = "fp-crash"
        )
        val warnings = (1..20).map { idx ->
            MonitorEvent(
                id = "warn-$idx",
                timestampMs = now - (21 - idx) * 60_000L,
                severity = MonitorSeverity.WARNING,
                category = MonitorCategory.IO_LAG,
                source = "AntiGemLiveDiagnostics",
                message = "Lag spike $idx",
                fingerprint = "fp-$idx"
            )
        }

        val pruned = MonitorRetention.apply(
            events = listOf(oldCrash) + warnings,
            nowMs = now,
            policy = MonitorRetentionPolicy(maxEvents = 5, maxDays = 7, minPreservedCrashes = 5)
        )

        assertEquals(5, pruned.size)
        assertTrue("Old preserved crash must survive retention pruning", pruned.any { it.id == "crash-old" })
    }

    // 7. Sensitive information scrubbing
    @Test
    fun `scrubber removes tokens api keys emails ips and app paths`() {
        val raw = MonitorEvent(
            source = "AgyOkHttpClient",
            message = "Failed auth Bearer supersecret123456 email=user@example.com api_key=sk-1234567890abcdef " +
                "ip=203.0.113.42 path=/data/user/0/com.reet20/files/home/secret.txt url=https://api.openai.com/v1?key=abc123",
            context = mapOf("api_key" to "sk-should-redact", "httpCode" to "401")
        )
        val scrubbed = MonitorScrubber.scrubEvent("com.reet20", raw)

        assertFalse(scrubbed.message.contains("supersecret123456"))
        assertFalse(scrubbed.message.contains("user@example.com"))
        assertFalse(scrubbed.message.contains("sk-1234567890abcdef"))
        assertFalse(scrubbed.message.contains("203.0.113.42"))
        assertFalse(scrubbed.message.contains("/data/user/0/com.reet20/files/home"))
        assertFalse(scrubbed.message.contains("abc123"))
        assertEquals("<redacted>", scrubbed.context["api_key"])
        assertEquals("401", scrubbed.context["httpCode"])
    }

    // 9. AI analysis consent, offline queuing, failure fallback, and retry success
    @Test
    fun `ai analyzer respects consent queues offline falls back and retries cleanly`() = runTest {
        var now = 1_767_225_600_000L
        var consent = false
        var online = false
        var lastReq = 0L
        var shouldFail = true
        var calls = 0

        val storage = newStorage()
        val collector = newCollector(storage) { now }
        collector.loadInitial(true, false, MonitorRetentionPolicy(), now)
        val ev = collector.record(
            source = "AgyOkHttpClient",
            message = "HTTP 502 bad gateway",
            severity = MonitorSeverity.ERROR,
            category = MonitorCategory.API,
            timestampMs = now
        )!!

        val fakeTransport = object : MonitorAiTransport {
            override val label = "TestModel"
            override val isConfigured = true
            override suspend fun complete(systemPrompt: String, userPrompt: String): Result<String> {
                calls++
                assertFalse("Prompt must never leak raw bearer tokens", userPrompt.contains("Bearer "))
                return if (shouldFail) Result.failure(RuntimeException("503 down"))
                else Result.success(
                    """{"title":"Gateway Down","rootCause":"Upstream proxy failed","explanation":"Bridge returned 502","suggestedSolution":"Restart bridge","confidence":0.91}"""
                )
            }
        }

        val analyzer = MonitorAiAnalyzer(
            collector = collector,
            packageName = "com.reet20",
            transport = fakeTransport,
            isOnline = { online },
            consentGiven = { consent },
            getLastRequestMs = { lastReq },
            setLastRequestMs = { lastReq = it },
            clock = { now },
            minIntervalMs = 30_000L
        )

        // Step A: No consent -> skipped locally with rule finding, 0 external calls
        val r1 = analyzer.analyzePending()
        assertEquals(0, calls)
        assertEquals(1, r1.skippedConsentGroups)
        assertEquals(AiAnalysisStatus.SKIPPED_CONSENT, collector.events.value.first().aiStatus)
        assertEquals(1, collector.findings.value.size)

        // Step B: Consent granted, offline -> queued as SKIPPED_OFFLINE, re-mark NONE to test offline queue
        consent = true
        collector.updateAnalysisResults(setOf(ev.id), AiAnalysisStatus.NONE)
        val r2 = analyzer.analyzePending()
        assertEquals(0, calls)
        assertEquals(1, r2.queuedOfflineGroups)
        assertEquals(AiAnalysisStatus.SKIPPED_OFFLINE, collector.events.value.first().aiStatus)

        // Step C: Online but AI fails -> FAILED + rule fallback preserved
        online = true
        val r3 = analyzer.analyzePending()
        assertEquals(1, calls)
        assertEquals(1, r3.ruleFallbackGroups)
        assertEquals(AiAnalysisStatus.FAILED, collector.events.value.first().aiStatus)

        // Step D: Within rate-limit window -> skipped external call
        now += 5_000L
        val r4 = analyzer.analyzePending()
        assertTrue(r4.rateLimited)
        assertEquals(1, calls)

        // Step E: After rate-limit window & AI healthy -> ANALYZED with parsed AI finding
        now += 40_000L
        shouldFail = false
        val r5 = analyzer.analyzePending()
        assertEquals(2, calls)
        assertEquals(1, r5.aiGroups)
        assertEquals(AiAnalysisStatus.ANALYZED, collector.events.value.first().aiStatus)
        val finding = collector.findings.value.first()
        assertTrue(finding.isAiGenerated)
        assertEquals("Gateway Down", finding.title)
        assertEquals(0.91f, finding.confidence, 0.01f)
    }

    // 10. Background lifecycle (pause/resume/disabled)
    @Test
    fun `paused and disabled monitoring drops regular events while preserving crashes`() = runTest {
        val storage = newStorage()
        val collector = newCollector(storage)
        collector.loadInitial(enabled = true, paused = true, MonitorRetentionPolicy(), 0L)

        assertEquals(MonitorHealthLevel.PAUSED, collector.health.value.level)
        assertNull(collector.record(source = "Test", message = "minor warning", severity = MonitorSeverity.WARNING))
        // Crashes MUST always persist even when paused.
        val crash = collector.record(source = "CrashHandler", message = "fatal crash", category = MonitorCategory.CRASH)
        assertNotNull(crash)
        assertEquals(1, collector.events.value.size)

        collector.updateLifecycle(enabled = false, paused = false)
        assertEquals(MonitorHealthLevel.DISABLED, collector.health.value.level)
        collector.updateLifecycle(enabled = true, paused = false)
        assertEquals(MonitorHealthLevel.CRITICAL, collector.health.value.level) // because crash is present
    }

    // 11. Concurrent event writes
    @Test
    fun `concurrent writes persist cleanly without losing events or corrupting JSONL`() = runTest {
        val storage = newStorage()
        val collector = newCollector(storage)
        collector.loadInitial(true, false, MonitorRetentionPolicy(maxEvents = 200), 0L)

        coroutineScope {
            (1..40).map { i ->
                async {
                    collector.record(
                        source = "Worker-$i",
                        message = "Distinct failure alpha-beta-$i",
                        severity = MonitorSeverity.ERROR,
                        category = MonitorCategory.API,
                        timestampMs = 1_767_225_600_000L + i * 100L
                    )
                }
            }.awaitAll()
        }

        val inMemory = collector.events.value
        val onDisk = storage.loadEvents()
        assertEquals(40, inMemory.size)
        assertEquals(40, onDisk.size)
        assertEquals(40, onDisk.map { it.id }.toSet().size)
    }
}
