package com.eithonx.rejoin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

object NetworkStatusHint {
    fun requestAfterVerifiedOnline(context: Context, requiredNetwork: Network? = null): Boolean {
        val snapshot = WifiProbe.current(context, requiredNetwork) ?: return false
        if (TrustedNetworks.find(context, snapshot) == null) return false
        val p = context.getSharedPreferences("profile", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("last_validation_hint", 0L) < 120000L) return false
        val network = snapshot.network
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (cm.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) return false
        return try {
            cm.reportNetworkConnectivity(network, true)
            p.edit().putLong("last_validation_hint", now).apply()
            true
        } catch (_: Exception) { false }
    }
}
