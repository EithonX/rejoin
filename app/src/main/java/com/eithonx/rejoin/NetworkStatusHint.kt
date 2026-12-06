package com.eithonx.rejoin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

object NetworkStatusHint {
    fun requestAfterVerifiedOnline(context: Context, requiredNetwork: Network? = null): Boolean {
        val snapshot = WifiProbe.current(context, requiredNetwork) ?: return false
        return requestAfterVerifiedOnline(context, snapshot)
    }

    internal fun requestAfterVerifiedOnline(context: Context, snapshot: WifiProbe.Snapshot): Boolean =
        reportHint(context, snapshot, hasConnectivity = true, prefKey = "last_validation_hint")

    internal fun reportPortalDetected(context: Context, snapshot: WifiProbe.Snapshot): Boolean =
        reportHint(context, snapshot, hasConnectivity = false, prefKey = "last_portal_hint")

    private fun reportHint(
        context: Context,
        snapshot: WifiProbe.Snapshot,
        hasConnectivity: Boolean,
        prefKey: String
    ): Boolean {
        if (TrustedNetworks.find(context, snapshot) == null) return false
        val p = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong(prefKey, 0L) < 120_000L) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val isValidated = cm.getNetworkCapabilities(snapshot.network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        if (isValidated == hasConnectivity) return false
        return try {
            cm.reportNetworkConnectivity(snapshot.network, hasConnectivity)
            p.edit().putLong(prefKey, now).apply()
            true
        } catch (_: Exception) { false }
    }
}
