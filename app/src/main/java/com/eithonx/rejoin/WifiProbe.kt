package com.eithonx.rejoin

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object WifiProbe {
    data class Snapshot(val network: Network, val ssid: String, val bssid: String)
    private data class CachedSnapshot(val snapshot: Snapshot, val atMs: Long)

    private const val CACHE_TTL_MS = 1_500L
    private val cacheLock = Any()
    private val cached = HashMap<Long, CachedSnapshot>()
    private val probeExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private fun isNonVpnWifi(caps: NetworkCapabilities?): Boolean =
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    internal fun cacheFromCallback(network: Network, caps: NetworkCapabilities) {
        if (!isNonVpnWifi(caps)) return
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) caps.transportInfo as? WifiInfo else null
        val snap = snapshotFrom(network, info) ?: return
        storeCache(snap)
    }

    internal fun invalidateCache(network: Network? = null) {
        synchronized(cacheLock) {
            if (network == null) cached.clear()
            else cached.remove(network.networkHandle)
        }
    }

    private fun cachedSnapshot(
        cm: ConnectivityManager,
        requiredNetwork: Network?,
        wifiNetworks: List<Network>,
        trustedProfiles: List<TrustedNetworks.Profile>
    ): Snapshot? {
        val now = SystemClock.elapsedRealtime()
        val entries = synchronized(cacheLock) {
            cached.entries.map { it.key to it.value }
        }
        val stale = ArrayList<Pair<Long, CachedSnapshot>>()
        val validEntries = ArrayList<Snapshot>()
        for ((handle, entry) in entries) {
            val age = now - entry.atMs
            if (age !in 0L..CACHE_TTL_MS || !isNonVpnWifi(cm.getNetworkCapabilities(entry.snapshot.network))) {
                stale.add(handle to entry)
            } else if (requiredNetwork != null) {
                if (handle == requiredNetwork.networkHandle) validEntries.add(entry.snapshot)
            } else if (entry.snapshot.network in wifiNetworks) {
                validEntries.add(entry.snapshot)
            }
        }
        if (stale.isNotEmpty()) {
            synchronized(cacheLock) {
                for ((handle, entry) in stale) {
                    if (cached[handle] === entry) cached.remove(handle)
                }
            }
        }
        if (requiredNetwork != null) return validEntries.firstOrNull()
        val trusted = validEntries.firstOrNull { snap ->
            trustedProfiles.any { TrustedNetworks.matches(it, snap.ssid, snap.bssid) }
        }
        if (trusted != null) return trusted
        return if (validEntries.size == wifiNetworks.size) validEntries.firstOrNull() else null
    }

    private fun storeCache(snapshot: Snapshot): Snapshot {
        synchronized(cacheLock) {
            cached[snapshot.network.networkHandle] = CachedSnapshot(snapshot, SystemClock.elapsedRealtime())
        }
        return snapshot
    }

    internal fun refreshAsync(context: Context, onReady: () -> Unit) {
        currentAsync(context) { snap ->
            if (snap != null) onReady()
        }
    }

    internal fun currentAsync(
        context: Context,
        requiredNetwork: Network? = null,
        onResult: (Snapshot?) -> Unit
    ) {
        val appCtx = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        probeExecutor.execute {
            val snapshot = current(appCtx, requiredNetwork, allowBlocking = true)
            main.post { onResult(snapshot) }
        }
    }

    @Suppress("DEPRECATION")
    fun current(
        context: Context,
        requiredNetwork: Network? = null,
        bypassCache: Boolean = false,
        allowBlocking: Boolean = Looper.myLooper() != Looper.getMainLooper()
    ): Snapshot? {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) return null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val candidates = if (requiredNetwork != null) listOf(requiredNetwork)
            else cm.allNetworks.toList()
        val wifiNetworks = candidates.filter { n -> isNonVpnWifi(cm.getNetworkCapabilities(n)) }
        if (wifiNetworks.isEmpty()) return null
        val trustedProfiles = TrustedNetworks.all(context)
        if (!bypassCache) {
            cachedSnapshot(cm, requiredNetwork, wifiNetworks, trustedProfiles)?.let { return it }
        }
        var fallback: Snapshot? = null
        for (network in wifiNetworks) {
            val cap = cm.getNetworkCapabilities(network)
            val modern = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                cap?.transportInfo as? WifiInfo else null
            val snap = snapshotFrom(network, modern)
            if (snap != null) {
                storeCache(snap)
                if (trustedProfiles.any { TrustedNetworks.matches(it, snap.ssid, snap.bssid) }) {
                    return snap
                }
                fallback = fallback ?: snap
            }
        }
        if (fallback != null) return fallback
        if (allowBlocking && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fetchWifiInfoModern(context, cm, requiredNetwork, wifiNetworks, trustedProfiles)?.let {
                return storeCache(it)
            }
        }
        val targetWifi = if (requiredNetwork != null) {
            requiredNetwork.takeIf { it in wifiNetworks } ?: return null
        } else {
            wifiNetworks.singleOrNull() ?: return null
        }
        val info = try {
            val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            manager.connectionInfo
        } catch (_: Exception) { null } ?: return null
        return snapshotFrom(targetWifi, info)?.let(::storeCache)
    }

    private fun normalizeSsid(raw: String?): String? {
        val value = raw?.removeSurrounding("\"")?.trim().orEmpty()
        if (value.isBlank() || value == WifiManager.UNKNOWN_SSID || value == "<unknown ssid>") return null
        return value
    }

    private fun validBssid(value: String?): Boolean =
        !value.isNullOrBlank() && !value.equals("02:00:00:00:00:00", true)

    @Suppress("DEPRECATION")
    private fun snapshotFrom(network: Network, info: WifiInfo?): Snapshot? {
        val ssid = normalizeSsid(info?.ssid) ?: return null
        val bssid = info?.bssid?.takeIf(::validBssid) ?: return null
        return Snapshot(network, ssid, bssid)
    }

    private fun fetchWifiInfoModern(
        context: Context,
        cm: ConnectivityManager,
        target: Network?,
        wifiNetworks: List<Network>,
        trustedProfiles: List<TrustedNetworks.Profile>
    ): Snapshot? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        if (!locationEnabled(context)) return null
        val latch = CountDownLatch(1)
        val trustedMatch = AtomicReference<Snapshot?>(null)
        val fallbackMatch = AtomicReference<Snapshot?>(null)
        val seen = Collections.synchronizedSet(HashSet<Network>())

        val callback = object : ConnectivityManager.NetworkCallback(
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO
        ) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (target != null && network != target) return
                if (!isNonVpnWifi(caps)) return
                seen.add(network)
                val snap = snapshotFrom(network, caps.transportInfo as? WifiInfo)
                if (snap != null) {
                    if (trustedProfiles.any { TrustedNetworks.matches(it, snap.ssid, snap.bssid) }) {
                        trustedMatch.compareAndSet(null, snap)
                        latch.countDown()
                        return
                    }
                    fallbackMatch.compareAndSet(null, snap)
                }
                if (target != null || seen.size >= wifiNetworks.size) {
                    latch.countDown()
                }
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()

        return try {
            cm.registerNetworkCallback(request, callback)
            latch.await(600, TimeUnit.MILLISECONDS)
            trustedMatch.get() ?: fallbackMatch.get()
        } catch (_: Exception) {
            null
        } finally {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    fun locationEnabled(ctx: Context): Boolean = try {
        val location = ctx.getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) location.isLocationEnabled
        else location.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            location.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    } catch (_: Exception) {
        false
    }
}
