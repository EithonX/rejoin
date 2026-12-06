package com.eithonx.rejoin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryPolicyTest {
    @Test fun balancedIsQuieterWhenHealthy() {
        assertEquals(30, RecoveryPolicy.minutes(
            RecoveryPolicy.Mode.BALANCED, RecoveryPolicy.Outcome.HEALTHY))
        assertEquals(15, RecoveryPolicy.minutes(
            RecoveryPolicy.Mode.RESPONSIVE, RecoveryPolicy.Outcome.HEALTHY))
    }

    @Test fun allPoliciesHaveANonAggressiveMinimumInterval() {
        for (mode in RecoveryPolicy.Mode.entries) {
            for (outcome in RecoveryPolicy.Outcome.entries) {
                assertTrue(RecoveryPolicy.minutes(mode, outcome) >= 15)
            }
        }
    }

    @Test fun stopsAutomaticSubmissionOnlyOnTerminalPortalOrRejectionStates() {
        assertTrue(RecoveryPolicy.Outcome.REJECTED.stopsAutomaticSubmission)
        assertTrue(RecoveryPolicy.Outcome.SECURE_PORTAL.stopsAutomaticSubmission)
        assertTrue(RecoveryPolicy.Outcome.CERTIFICATE_ERROR.stopsAutomaticSubmission)
        assertTrue(RecoveryPolicy.Outcome.UNSUPPORTED_PORTAL.stopsAutomaticSubmission)
        assertFalse(RecoveryPolicy.Outcome.HEALTHY.stopsAutomaticSubmission)
        assertFalse(RecoveryPolicy.Outcome.RECOVERED.stopsAutomaticSubmission)
        assertFalse(RecoveryPolicy.Outcome.PORTAL.stopsAutomaticSubmission)
        assertFalse(RecoveryPolicy.Outcome.COOLDOWN.stopsAutomaticSubmission)
        assertFalse(RecoveryPolicy.Outcome.FAILED.stopsAutomaticSubmission)
        assertFalse(RecoveryPolicy.Outcome.VPN_BLOCKED.stopsAutomaticSubmission)
    }

    @Test fun failureCooldownStartsShortAndBacksOffWithStreak() {
        assertEquals(0L, RecoveryPolicy.failureCooldownMs(0))
        assertEquals(2 * 60_000L, RecoveryPolicy.failureCooldownMs(1))
        assertEquals(4 * 60_000L, RecoveryPolicy.failureCooldownMs(2))
        assertEquals(8 * 60_000L, RecoveryPolicy.failureCooldownMs(3))
        assertEquals(15 * 60_000L, RecoveryPolicy.failureCooldownMs(4))
        assertEquals(15 * 60_000L, RecoveryPolicy.failureCooldownMs(10))
    }
}
