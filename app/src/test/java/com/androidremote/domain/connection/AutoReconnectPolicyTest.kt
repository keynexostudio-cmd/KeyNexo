package com.androidremote.domain.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReconnectPolicyTest {

    private val validSpki = "a".repeat(64)
    private val otherSpki = "b".repeat(64)

    @Test
    fun t01_gracefulReceiverShutdownAndRestartReconnectsWithMonotonicTiming() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        coord.onAuthenticatedConnectionEstablished(nowMonotonicMs = 1_000L)
        assertTrue(coord.isConnected)

        val (decision, cleanup) = coord.onConnectionLostOrFailed(
            failureKind = ReconnectFailureKind.GRACEFUL_SHUTDOWN,
            nowMonotonicMs = 10_000L
        )
        assertTrue(decision is ReconnectDecision.RetryAfter)
        val retry = decision as ReconnectDecision.RetryAfter
        assertEquals(2_000L, retry.delayMs)
        assertEquals(1, retry.attemptNumber)
        assertFalse(retry.useUdpRediscovery)
        assertEquals(ReconnectUiState.RECONNECTING, retry.uiState)
        assertTrue(cleanup.clearHeldMouseButtons)
        assertFalse(cleanup.restorePreviousDrag)

        coord.onAuthenticatedConnectionEstablished(nowMonotonicMs = 12_350L)
        assertTrue(coord.isConnected)
        assertEquals(2_350L, coord.lastReconnectElapsedMs)
        assertEquals(0, coord.consecutiveTransientAttempts)
    }

    @Test
    fun t02_unexpectedReceiverTerminationRetriesWithBoundedBackoff() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        coord.onAuthenticatedConnectionEstablished(nowMonotonicMs = 1_000L)

        val expectedDelays = listOf(2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L)
        var t = 5_000L
        for ((idx, expected) in expectedDelays.withIndex()) {
            val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.SOCKET_TIMEOUT, t)
            val retry = decision as ReconnectDecision.RetryAfter
            assertEquals("Attempt ${idx + 1}", expected, retry.delayMs)
            t += expected
        }
    }

    @Test
    fun t03_prolongedReceiverUnavailabilityNeverStopsRetrying() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)

        var t = 1_000L
        for (i in 1..25) {
            val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.CONNECTION_REFUSED, t)
            assertTrue("Attempt $i must still retry", decision is ReconnectDecision.RetryAfter)
            val retry = decision as ReconnectDecision.RetryAfter
            assertTrue(retry.delayMs in 2_000L..30_000L)
            if (i >= 2) {
                assertEquals(ReconnectUiState.WAITING_FOR_COMPUTER, retry.uiState)
            }
            t += retry.delayMs
        }
        assertEquals(25, coord.consecutiveTransientAttempts)
    }

    @Test
    fun t04_reconnectionAfterProlongedUnavailabilityResetsBackoff() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)

        var t = 10_000L
        repeat(8) {
            val (d, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.RECEIVER_UNAVAILABLE, t)
            t += (d as ReconnectDecision.RetryAfter).delayMs
        }
        coord.onAuthenticatedConnectionEstablished(nowMonotonicMs = t + 500L)
        assertTrue(coord.isConnected)
        assertEquals(0, coord.consecutiveTransientAttempts)
        assertNotNull(coord.lastReconnectElapsedMs)

        // Next drop starts fresh at 2 s
        val (nextDecision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.GRACEFUL_SHUTDOWN, t + 60_000L)
        assertEquals(2_000L, (nextDecision as ReconnectDecision.RetryAfter).delayMs)
    }

    @Test
    fun t05_manualDisconnectSuppressesAutomaticReconnection() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        coord.onAuthenticatedConnectionEstablished(1_000L)

        val cleanup = coord.onUserManualDisconnect()
        assertTrue(cleanup.clearHeldMouseButtons)
        assertTrue(coord.isUserManuallyDisconnected)
        assertEquals(ReconnectUiState.MANUALLY_DISCONNECTED, coord.uiState)

        val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.GRACEFUL_SHUTDOWN, 2_000L)
        assertEquals(ReconnectDecision.StopManuallyDisconnected, decision)
    }

    @Test
    fun t06_explicitConnectAfterManualDisconnectRestoresIntent() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        coord.onUserManualDisconnect()
        assertTrue(coord.isUserManuallyDisconnected)

        coord.onUserExplicitConnect()
        assertFalse(coord.isUserManuallyDisconnected)

        val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.CONNECTION_REFUSED, 5_000L)
        assertTrue(decision is ReconnectDecision.RetryAfter)
        assertEquals(2_000L, (decision as ReconnectDecision.RetryAfter).delayMs)
    }

    @Test
    fun t07_serviceSystemTeardownDoesNotMarkManualDisconnect() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        coord.onAuthenticatedConnectionEstablished(1_000L)

        val cleanup = coord.onServiceSystemTeardown()
        assertTrue(cleanup.clearHeldMouseButtons)
        assertFalse(coord.isUserManuallyDisconnected)

        val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.GRACEFUL_SHUTDOWN, 2_000L)
        assertTrue(decision is ReconnectDecision.RetryAfter)
    }

    @Test
    fun t08_wifiLossSuspendsAndWifiRecoveryResumesPromptly() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)

        val waitDecision = coord.onWifiAvailabilityChanged(available = false, nowMonotonicMs = 1_000L)
        assertTrue(waitDecision is ReconnectDecision.WaitForWifi)
        assertEquals(ReconnectUiState.WAITING_FOR_WIFI, coord.uiState)

        val (duringNoWifi, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.NETWORK_LOST, 2_000L)
        assertTrue(duringNoWifi is ReconnectDecision.WaitForWifi)

        val resumeDecision = coord.onWifiAvailabilityChanged(available = true, nowMonotonicMs = 15_000L)
        assertTrue(resumeDecision is ReconnectDecision.RetryAfter)
        val retry = resumeDecision as ReconnectDecision.RetryAfter
        assertEquals(0L, retry.delayMs)
        assertEquals(1, retry.attemptNumber)
        assertEquals(ReconnectUiState.RECONNECTING, retry.uiState)
    }

    @Test
    fun t09_appRestartStartsWithCleanIntentAndRetriesTransientErrors() {
        val freshAfterRestart = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        freshAfterRestart.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        assertFalse(freshAfterRestart.isUserManuallyDisconnected)
        val (decision, _) = freshAfterRestart.onConnectionLostOrFailed(ReconnectFailureKind.STARTUP_DELAY, 1_000L)
        assertTrue(decision is ReconnectDecision.RetryAfter)
    }

    @Test
    fun t10_endpointChangeTriggersUdpRediscoveryOnSubsequentAttempts() {
        assertFalse(AutoReconnectPolicy.shouldAttemptUdpRediscovery(1, ReconnectFailureKind.CONNECTION_REFUSED))
        assertTrue(AutoReconnectPolicy.shouldAttemptUdpRediscovery(2, ReconnectFailureKind.CONNECTION_REFUSED))
        assertFalse(AutoReconnectPolicy.shouldAttemptUdpRediscovery(3, ReconnectFailureKind.CONNECTION_REFUSED))
        assertTrue(AutoReconnectPolicy.shouldAttemptUdpRediscovery(4, ReconnectFailureKind.CONNECTION_REFUSED))
        assertFalse(AutoReconnectPolicy.shouldAttemptUdpRediscovery(2, ReconnectFailureKind.CERT_PIN_MISMATCH))
        assertFalse(AutoReconnectPolicy.shouldAttemptUdpRediscovery(2, ReconnectFailureKind.SERVER_BUSY))
    }

    @Test
    fun t11_authenticatedRediscoveryAcceptedOnlyAfterPinAndEcdsaAuth() {
        val result = AutoReconnectPolicy.validateDiscoveredEndpoint(
            discoveredHost = "192.168.1.55",
            discoveredPort = 45678,
            discoveredReceiverId = "recv-001",
            expectedReceiverId = "recv-001",
            pinnedSpkiSha256 = validSpki,
            observedSpkiSha256 = validSpki,
            ecdsaAuthSucceeded = true
        )
        assertTrue(result is DiscoveryValidationResult.AcceptedAfterAuth)
        val accepted = result as DiscoveryValidationResult.AcceptedAfterAuth
        assertEquals("192.168.1.55", accepted.host)
        assertEquals(45678, accepted.port)
    }

    @Test
    fun t12_untrustedDiscoveryResponseRejected() {
        val result = AutoReconnectPolicy.validateDiscoveredEndpoint(
            discoveredHost = "192.168.1.99",
            discoveredPort = 45678,
            discoveredReceiverId = "rogue-pc",
            expectedReceiverId = "recv-001",
            pinnedSpkiSha256 = validSpki,
            observedSpkiSha256 = validSpki,
            ecdsaAuthSucceeded = true
        )
        assertEquals(DiscoveryValidationResult.Rejected(ReconnectFailureKind.IDENTITY_MISMATCH), result)
    }

    @Test
    fun t13_certificatePinMismatchFailsClosedWithoutRetry() {
        assertNull(AutoReconnectPolicy.nextDelayMs(1, ReconnectFailureKind.CERT_PIN_MISMATCH))
        val disc = AutoReconnectPolicy.validateDiscoveredEndpoint(
            discoveredHost = "192.168.1.55",
            discoveredPort = 45678,
            discoveredReceiverId = "recv-001",
            expectedReceiverId = "recv-001",
            pinnedSpkiSha256 = validSpki,
            observedSpkiSha256 = otherSpki,
            ecdsaAuthSucceeded = true
        )
        assertEquals(DiscoveryValidationResult.Rejected(ReconnectFailureKind.CERT_PIN_MISMATCH), disc)

        val coord = AutoReconnectCoordinator()
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.CERT_PIN_MISMATCH, 1_000L)
        assertTrue(decision is ReconnectDecision.StopFailClosed)
        assertEquals(ReconnectUiState.VERIFY_COMPUTER_IDENTITY, (decision as ReconnectDecision.StopFailClosed).uiState)
    }

    @Test
    fun t14_revokedDeviceFailsClosedWithoutSilentRepairing() {
        assertNull(AutoReconnectPolicy.nextDelayMs(1, ReconnectFailureKind.DEVICE_REVOKED))
        val coord = AutoReconnectCoordinator()
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        val (decision, _) = coord.onConnectionLostOrFailed(ReconnectFailureKind.DEVICE_REVOKED, 1_000L)
        assertTrue(decision is ReconnectDecision.StopFailClosed)
        assertEquals(ReconnectUiState.PAIRING_REQUIRED, (decision as ReconnectDecision.StopFailClosed).uiState)
    }

    @Test
    fun t15_invalidAuthAndMissingTrustFailClosed() {
        assertNull(AutoReconnectPolicy.nextDelayMs(1, ReconnectFailureKind.INVALID_AUTH))
        assertNull(AutoReconnectPolicy.nextDelayMs(1, ReconnectFailureKind.MISSING_TRUST))

        val noTrust = AutoReconnectPolicy.validateDiscoveredEndpoint(
            discoveredHost = "192.168.1.55",
            discoveredPort = 45678,
            discoveredReceiverId = "recv-001",
            expectedReceiverId = "recv-001",
            pinnedSpkiSha256 = null,
            observedSpkiSha256 = validSpki,
            ecdsaAuthSucceeded = false
        )
        assertEquals(DiscoveryValidationResult.Rejected(ReconnectFailureKind.MISSING_TRUST), noTrust)

        val badAuth = AutoReconnectPolicy.validateDiscoveredEndpoint(
            discoveredHost = "192.168.1.55",
            discoveredPort = 45678,
            discoveredReceiverId = "recv-001",
            expectedReceiverId = "recv-001",
            pinnedSpkiSha256 = validSpki,
            observedSpkiSha256 = validSpki,
            ecdsaAuthSucceeded = false
        )
        assertEquals(DiscoveryValidationResult.Rejected(ReconnectFailureKind.INVALID_AUTH), badAuth)
    }

    @Test
    fun t16_exclusiveClientBusyRetriesWithBoundedSlowBackoffAndRecoversAfterCleanup() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)

        val d1 = coord.onConnectionLostOrFailed(ReconnectFailureKind.SERVER_BUSY, 1_000L).first as ReconnectDecision.RetryAfter
        val d2 = coord.onConnectionLostOrFailed(ReconnectFailureKind.SERVER_BUSY, 6_000L).first as ReconnectDecision.RetryAfter
        val d3 = coord.onConnectionLostOrFailed(ReconnectFailureKind.SERVER_BUSY, 16_000L).first as ReconnectDecision.RetryAfter
        val d4 = coord.onConnectionLostOrFailed(ReconnectFailureKind.SERVER_BUSY, 36_000L).first as ReconnectDecision.RetryAfter
        val d5 = coord.onConnectionLostOrFailed(ReconnectFailureKind.SERVER_BUSY, 66_000L).first as ReconnectDecision.RetryAfter

        assertEquals(5_000L, d1.delayMs)
        assertEquals(10_000L, d2.delayMs)
        assertEquals(20_000L, d3.delayMs)
        assertEquals(30_000L, d4.delayMs)
        assertEquals(30_000L, d5.delayMs)
        assertFalse(d1.useUdpRediscovery)
        assertEquals(ReconnectUiState.SERVER_BUSY, d5.uiState)

        // Once the stale session clears, authenticated reconnection succeeds and resets backoff
        coord.onAuthenticatedConnectionEstablished(nowMonotonicMs = 70_000L)
        assertTrue(coord.isConnected)
        assertEquals(0, coord.consecutiveBusyAttempts)
    }

    @Test
    fun t17_concurrentTriggersInvalidateObsoleteReconnectGenerations() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)

        val first = coord.onConnectionLostOrFailed(ReconnectFailureKind.CONNECTION_REFUSED, 1_000L).first as ReconnectDecision.RetryAfter
        assertTrue(coord.isGenerationCurrent(first.generation))

        val second = coord.onConnectionLostOrFailed(ReconnectFailureKind.CONNECTION_REFUSED, 1_500L).first as ReconnectDecision.RetryAfter
        assertFalse(coord.isGenerationCurrent(first.generation))
        assertTrue(coord.isGenerationCurrent(second.generation))

        coord.onUserManualDisconnect()
        assertFalse(coord.isGenerationCurrent(second.generation))
    }

    @Test
    fun t18_boundedJitterRemainsWithinTenPercentEnvelopeAndNeverExceeds30sCap() {
        for (attempt in 1..6) {
            val base = AutoReconnectPolicy.BACKOFF_STEPS_MS[(attempt - 1).coerceAtMost(4)]
            val minJitter = AutoReconnectPolicy.nextDelayMs(attempt, ReconnectFailureKind.CONNECTION_REFUSED, -1.0)!!
            val neutralJitter = AutoReconnectPolicy.nextDelayMs(attempt, ReconnectFailureKind.CONNECTION_REFUSED, 0.0)!!
            val maxJitter = AutoReconnectPolicy.nextDelayMs(attempt, ReconnectFailureKind.CONNECTION_REFUSED, +1.0)!!
            assertEquals((base * 0.90).toLong(), minJitter)
            assertEquals(base, neutralJitter)
            assertEquals(minOf((base * 1.10).toLong(), AutoReconnectPolicy.MAX_NORMAL_RETRY_INTERVAL_MS), maxJitter)
            assertTrue("Transient max delay must never exceed 30,000 ms", maxJitter <= 30_000L)
        }

        // Also verify SERVER_BUSY jitter never exceeds 30,000 ms
        for (attempt in 1..6) {
            val base = AutoReconnectPolicy.BUSY_BACKOFF_STEPS_MS[(attempt - 1).coerceAtMost(3)]
            val minBusy = AutoReconnectPolicy.nextDelayMs(attempt, ReconnectFailureKind.SERVER_BUSY, -1.0)!!
            val neutralBusy = AutoReconnectPolicy.nextDelayMs(attempt, ReconnectFailureKind.SERVER_BUSY, 0.0)!!
            val maxBusy = AutoReconnectPolicy.nextDelayMs(attempt, ReconnectFailureKind.SERVER_BUSY, +1.0)!!
            assertEquals((base * 0.90).toLong(), minBusy)
            assertEquals(base, neutralBusy)
            assertEquals(minOf((base * 1.10).toLong(), AutoReconnectPolicy.MAX_NORMAL_RETRY_INTERVAL_MS), maxBusy)
            assertTrue("SERVER_BUSY max delay must never exceed 30,000 ms", maxBusy <= 30_000L)
        }
    }

    @Test
    fun t19_sessionTransitionCleanupPreventsStaleReplayAndHeldButtons() {
        val coord = AutoReconnectCoordinator()
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)

        val (_, disconnectCleanup) = coord.onConnectionLostOrFailed(ReconnectFailureKind.GRACEFUL_SHUTDOWN, 1_000L)
        assertTrue(disconnectCleanup.clearHeldMouseButtons)
        assertTrue(disconnectCleanup.clearPendingDragRelease)
        assertTrue(disconnectCleanup.clearPendingMoveAndScrollBatches)
        assertTrue(disconnectCleanup.clearKeyboardModifiers)
        assertFalse(disconnectCleanup.restorePreviousDrag)

        val reconnectCleanup = coord.onAuthenticatedConnectionEstablished(3_000L)
        assertTrue(reconnectCleanup.clearHeldMouseButtons)
        assertTrue(reconnectCleanup.clearPendingMoveAndScrollBatches)
        assertFalse(reconnectCleanup.restorePreviousDrag)
    }

    @Test
    fun t20_wifiLossDuringPersistentDragClearsHeldStateAndRecoversCleanly() {
        val coord = AutoReconnectCoordinator(jitterProvider = { 0.0 })
        coord.configure(autoReconnectEnabled = true, hasTrustedSavedComputer = true)
        coord.onAuthenticatedConnectionEstablished(1_000L)

        val (lossDecision, lossCleanup) = coord.onConnectionLostOrFailed(ReconnectFailureKind.NETWORK_LOST, 4_000L)
        assertTrue(lossCleanup.clearHeldMouseButtons)
        assertTrue(lossCleanup.clearPendingDragRelease)
        assertFalse(lossCleanup.restorePreviousDrag)
        assertTrue(lossDecision is ReconnectDecision.RetryAfter)

        val wifiDown = coord.onWifiAvailabilityChanged(false, 4_500L)
        assertTrue(wifiDown is ReconnectDecision.WaitForWifi)
        val wifiUp = coord.onWifiAvailabilityChanged(true, 9_000L)
        assertTrue(wifiUp is ReconnectDecision.RetryAfter)
        assertEquals(0L, (wifiUp as ReconnectDecision.RetryAfter).delayMs)

        val postReconnectCleanup = coord.onAuthenticatedConnectionEstablished(9_400L)
        assertFalse(postReconnectCleanup.restorePreviousDrag)
        assertTrue(postReconnectCleanup.clearHeldMouseButtons)
    }
}
