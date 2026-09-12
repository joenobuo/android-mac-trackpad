package dev.eikichi.mactrackpad.wake

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeControllerTest {
    /** Scripted ops: probe answers come from [probeAnswers] in order (last one repeats). */
    private class FakeOps(
        private val probeAnswers: List<Boolean>,
        private val discovered: String? = null,
        private val probeCostMs: Long = 0,
    ) : WakeOps {
        var magicSends = 0
        val probedHosts = mutableListOf<String>()
        var discoverCalls = 0
        val hostUpdates = mutableListOf<String>()
        private var i = 0
        override suspend fun sendMagicPackets() { magicSends++ }
        override suspend fun probe(host: String, port: Int, timeoutMs: Long): ProbeResult {
            probedHosts += host
            if (probeCostMs > 0) delay(probeCostMs)
            val a = probeAnswers[minOf(i, probeAnswers.lastIndex)]; i++
            return if (a) ProbeResult.Ready else ProbeResult.Failed
        }
        override suspend fun discoverHost(timeoutMs: Long): String? { discoverCalls++; return discovered }
        override suspend fun hostUpdated(host: String) { hostUpdates += host }
    }

    private fun TestScope.controller(ops: WakeOps) = WakeController(ops, clock = { testScheduler.currentTime })

    @Test
    fun succeedsOnFirstProbeAfterThreeMagicBursts() = runTest {
        val ops = FakeOps(listOf(true))
        val r = controller(ops).wake("10.0.0.5", 47800)
        assertEquals(WakeResult.Success, r)
        assertEquals(3, ops.magicSends)
        assertEquals(listOf("10.0.0.5"), ops.probedHosts)
        assertEquals(0, ops.discoverCalls)
    }

    @Test
    fun retriesEverySecondUntilSuccess() = runTest {
        val ops = FakeOps(listOf(false, false, true))
        val progress = mutableListOf<Long>()
        val r = controller(ops).wake("10.0.0.5", 47800) { progress += it }
        assertEquals(WakeResult.Success, r)
        assertEquals(3, ops.probedHosts.size)
        assertEquals(listOf(0L, 1000L, 2000L), progress)
    }

    @Test
    fun failsWithMessageAfterThirtySeconds() = runTest {
        val ops = FakeOps(listOf(false))
        val r = controller(ops).wake("10.0.0.5", 47800)
        assertEquals(WakeResult.Failed(WakeController.FAIL_MESSAGE), r)
        assertEquals(30, ops.probedHosts.size)
        assertEquals(30_000L, testScheduler.currentTime - 400)   // 3 bursts = 2 gaps of 200ms before the loop
    }

    @Test
    fun rediscoversAfterFiveFailuresAndSwitchesHost() = runTest {
        val ops = FakeOps(listOf(false, false, false, false, false, true), discovered = "10.0.0.9")
        val r = controller(ops).wake("10.0.0.5", 47800)
        assertEquals(WakeResult.Success, r)
        assertEquals(1, ops.discoverCalls)
        assertEquals(listOf("10.0.0.9"), ops.hostUpdates)
        assertEquals("10.0.0.9", ops.probedHosts.last())
        assertEquals(4, ops.magicSends)   // 3 initial + 1 resend after discovery
    }

    @Test
    fun discoveryReturningSameHostDoesNotUpdate() = runTest {
        val ops = FakeOps(listOf(false, false, false, false, false, true), discovered = "10.0.0.5")
        controller(ops).wake("10.0.0.5", 47800)
        assertTrue(ops.hostUpdates.isEmpty())
    }

    @Test
    fun discoveryReturningNullKeepsPolling() = runTest {
        val ops = FakeOps(listOf(false, false, false, false, false, false, true), discovered = null)
        val r = controller(ops).wake("10.0.0.5", 47800)
        assertEquals(WakeResult.Success, r)
        assertEquals(1, ops.discoverCalls)
        assertTrue(ops.probedHosts.all { it == "10.0.0.5" })
    }

    @Test
    fun fatalProbeAbortsImmediately() = runTest {
        val fatalMessage = "ペアリングが無効です。ペアリングし直してください"
        var discoverCalls = 0
        var probeCalls = 0
        val ops = object : WakeOps {
            override suspend fun sendMagicPackets() {}
            override suspend fun probe(host: String, port: Int, timeoutMs: Long): ProbeResult {
                probeCalls++
                return ProbeResult.Fatal(fatalMessage)
            }
            override suspend fun discoverHost(timeoutMs: Long): String? { discoverCalls++; return null }
            override suspend fun hostUpdated(host: String) {}
        }
        val r = controller(ops).wake("10.0.0.5", 47800)
        assertEquals(WakeResult.Failed(fatalMessage), r)
        assertEquals(1, probeCalls)
        assertEquals(0, discoverCalls)
    }

    @Test
    fun slowProbesStillRespectTotalBudget() = runTest {
        val ops = FakeOps(listOf(false), probeCostMs = 1000)   // each probe burns its full timeout
        controller(ops).wake("10.0.0.5", 47800)
        assertTrue("probes=${ops.probedHosts.size}", ops.probedHosts.size in 14..16)   // ~2s per iteration
    }
}
