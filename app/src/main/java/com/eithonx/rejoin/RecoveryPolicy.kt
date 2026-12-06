package com.eithonx.rejoin

import android.content.Context

/** Deterministic policies; testable without Android framework dependencies. */
object RecoveryPolicy {
    enum class Mode { BALANCED, RESPONSIVE }
    enum class Outcome {
        HEALTHY, RECOVERED, PORTAL, UNKNOWN, FAILED, REJECTED, COOLDOWN,
        SECURE_PORTAL, CERTIFICATE_ERROR, UNSUPPORTED_PORTAL, PORTAL_FORM_FAILED, VERIFY_FAILED;

        val stopsAutomaticSubmission: Boolean
            get() = this in listOf(REJECTED, SECURE_PORTAL, CERTIFICATE_ERROR, UNSUPPORTED_PORTAL)
    }

    fun minutes(mode: Mode, outcome: Outcome): Int = when (mode) {
        Mode.BALANCED -> when (outcome) {
            Outcome.HEALTHY -> 30
            Outcome.RECOVERED -> 25
            Outcome.PORTAL, Outcome.COOLDOWN -> 15
            Outcome.UNKNOWN -> 20
            else -> 30
        }
        Mode.RESPONSIVE -> when (outcome) {
            Outcome.HEALTHY -> 15
            Outcome.RECOVERED -> 15
            Outcome.PORTAL, Outcome.COOLDOWN, Outcome.UNKNOWN -> 15
            else -> 20
        }
    }

    fun fromMessage(message: String): Outcome {
        val text = message.lowercase()
        return when {
            text.contains("login verified") || text.contains("verified automatically") ||
                text.contains("restored") -> Outcome.RECOVERED
            text.contains("already online") || text.contains("internet online") ||
                text.contains("no authentication needed") || text.startsWith("online") ||
                text.contains("connected") && !text.contains("not connected") -> Outcome.HEALTHY
            text.contains("failed") || text.contains("retry cooldown") ||
                text.contains("not yet verified") -> Outcome.FAILED
            text.contains("portal detected") || text.contains("sign-in required") -> Outcome.PORTAL
            else -> Outcome.UNKNOWN
        }
    }

    fun selectedMode(text: String?): Mode =
        if (text.equals("responsive", true)) Mode.RESPONSIVE else Mode.BALANCED

    fun failureCooldownMs(streak: Int): Long {
        if (streak <= 0) return 0L
        val minutes = when (streak) {
            1 -> 2L
            2 -> 4L
            3 -> 8L
            else -> 15L
        }
        return minutes * 60_000L
    }
}

object RecoveryPrefs {
    fun enabled(context: Context): Boolean = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        .getBoolean("auto_enabled", false)
    fun enable(context: Context): Boolean {
        val prefs = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val wasEnabled = enabled(context)
        if (!prefs.edit().putBoolean("auto_enabled", true).commit()) return false
        if (!RecoveryScheduler.schedule(context, 15_000L)) {
            prefs.edit().putBoolean("auto_enabled", wasEnabled).commit()
            return false
        }
        RecoveryScheduler.registerWifiEvents(context)
        if (!wasEnabled) ActivityHistory.record(context, "Auto sign-in enabled")
        return true
    }

    fun mode(context: Context): RecoveryPolicy.Mode = RecoveryPolicy.selectedMode(
        context.getSharedPreferences("profile", Context.MODE_PRIVATE).getString("recovery_mode", "balanced")
    )
}
