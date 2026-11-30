package br.com.fieldcompanion.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only the latest probe on the active network publishes; stale results are dropped. */
class ReachabilityProbesTest {
    private data class Net(val name: String)

    @Test fun aManualFailureFromTheOldWifiDoesNotUndoTheNewNetworksSuccess() = runTest {
        val answers = ArrayDeque<CompletableDeferred<Boolean>>()
        val probes = ReachabilityProbes<Net>(appScope()) { CompletableDeferred<Boolean>().also { answers += it }.await() }
        probes.networkChanged(Net("wifi"))
        val manual = async { probes.check() }   // tap on the Wi-Fi
        runCurrent()
        probes.networkChanged(Net("mobile"))    // switch to mobile data mid-check
        val auto = async { probes.check() }     // the monitor probes the new network
        runCurrent()
        answers[1].complete(true)
        runCurrent()
        assertTrue(probes.reachable.value)
        answers[0].complete(false)              // the Wi-Fi check fails late
        runCurrent()
        assertTrue(probes.reachable.value)      // dropped: still online
        assertTrue(manual.await())              // the tap reports what is current
        assertTrue(auto.await())
    }

    @Test fun aLateSuccessAfterTheNetworkWasLostIsDropped() = runTest {
        val answer = CompletableDeferred<Boolean>()
        val probes = ReachabilityProbes<Net>(appScope()) { answer.await() }
        probes.networkChanged(Net("wifi"))
        val manual = async { probes.check() }
        runCurrent()
        probes.networkChanged(null)             // onLost
        assertFalse(probes.reachable.value)
        answer.complete(true)
        runCurrent()
        assertFalse(probes.reachable.value)     // the old success can't put the app online
        assertFalse(manual.await())
    }

    @Test fun aTapDuringAnAutomaticProbeJoinsItInsteadOfSendingAnother() = runTest {
        var sent = 0
        val answer = CompletableDeferred<Boolean>()
        val probes = ReachabilityProbes<Net>(appScope()) { sent++; answer.await() }
        probes.networkChanged(Net("wifi"))
        val auto = async { probes.check() }
        runCurrent()
        val tap = async { probes.check() }
        runCurrent()
        answer.complete(true)
        runCurrent()
        assertEquals(1, sent)
        assertTrue(auto.await() && tap.await())
        assertTrue(probes.reachable.value)
        // Without a network nothing is sent.
        probes.networkChanged(null)
        assertFalse(probes.check())
        assertEquals(1, sent)
    }

    @Test fun aHealthyNetBoxAnsweringIn6SecondsBringsTheAppOnline() = runTest {
        var calls = 0
        val probes = ReachabilityProbes<Net>(appScope()) { calls++; delay(6_000); true }
        probes.networkChanged(Net("wifi"))
        // Automatic probe: no deadline shorter than the HTTP client's.
        assertTrue(probes.check())
        assertTrue(probes.reachable.value)
        assertEquals(6_000L, currentTime)
        assertEquals(1, calls)
    }

    @Test fun theButtonGivesUpAt5SecondsButALateSuccessStillTurnsTheAppOnline() = runTest {
        var calls = 0
        val probes = ReachabilityProbes<Net>(appScope()) { calls++; delay(6_000); true }
        probes.networkChanged(Net("wifi"))
        val retry = ConnectionRetry(appScope(), now = { currentTime }, check = probes::check, timeoutMillis = 5_000)
        retry.retry()
        advanceTimeBy(5_001)
        assertEquals(ConnectionCheck.FAILED, retry.state.value) // the button says so at 5 s
        assertFalse(probes.reachable.value)
        advanceTimeBy(500)
        assertEquals(1, calls)                                  // the call goes on: not cancelled, not repeated
        advanceTimeBy(500)                                      // and answers at 6 s
        assertTrue(probes.reachable.value)                      // published by the call itself
        assertEquals(1, calls)
    }

    @Test fun threeNetworkChangesCancelTheOldCallsAndOnlyTheActiveOneFinishes() = runTest {
        val started = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val answers = mutableMapOf<String, CompletableDeferred<Boolean>>()
        var current = ""
        val probes = ReachabilityProbes<Net>(appScope()) {
            val name = current
            started += name
            try { answers.getOrPut(name) { CompletableDeferred() }.await() } catch (e: kotlinx.coroutines.CancellationException) { cancelled += name; throw e }
        }
        for (name in listOf("wifi-a", "mobile", "wifi-b")) {
            current = name
            probes.networkChanged(Net(name))
            launch { probes.check() }
            runCurrent()
        }
        answers.getValue("wifi-b").complete(true)
        runCurrent()
        assertEquals(listOf("wifi-a", "mobile", "wifi-b"), started)
        assertEquals(listOf("wifi-a", "mobile"), cancelled) // the old calls don't linger in the transport
        assertTrue(probes.reachable.value)
    }

    @Test fun aTapDuringANetworkChangeWaitsForTheNewNetworkInsteadOfFailing() = runTest {
        val answers = ArrayDeque<CompletableDeferred<Boolean>>()
        val probes = ReachabilityProbes<Net>(appScope()) { CompletableDeferred<Boolean>().also { answers += it }.await() }
        probes.networkChanged(Net("wifi"))
        val tap = async { probes.check() }
        runCurrent()
        probes.networkChanged(Net("mobile"))         // invalidates the tap's probe
        runCurrent()
        assertTrue(tap.isActive)                     // still checking, not a failure
        assertEquals(2, answers.size)                // it went on with the new network
        answers.last().complete(true)
        runCurrent()
        assertTrue(tap.await())
    }
}
