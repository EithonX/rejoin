package com.eithonx.rejoin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalNotificationListenerTest {
    @Test fun matchesNetworkStackAndCaptivePortalPackages() {
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.google.android.networkstack",
                channelId = "NOTIFICATION_CHANNEL_SIGN_IN",
                tag = "NetworkNotificationManager.101",
                title = "Sign in to Wi-Fi network",
                text = "CampusWiFi"
            )
        )
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.android.networkstack",
                channelId = null,
                tag = null,
                title = null,
                text = null
            )
        )
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.android.networkstack.inprocess",
                channelId = null,
                tag = null,
                title = null,
                text = null
            )
        )
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.google.android.captiveportallogin",
                channelId = null,
                tag = null,
                title = null,
                text = null
            )
        )
    }

    @Test fun matchesAndroidSystemOnlyWhenNetworkOrPortalRelated() {
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "android",
                channelId = "NETWORK_ALERTS",
                tag = null,
                title = "Some localized title",
                text = null
            )
        )
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "android",
                channelId = "SYSTEM",
                tag = "NetworkNotificationManager.42",
                title = null,
                text = null
            )
        )
        assertFalse(
            PortalNotificationListener.isPortalNotification(
                packageName = "android",
                channelId = "USB",
                tag = "usb_debugging",
                title = "USB debugging connected",
                text = "Tap to turn off"
            )
        )
    }

    @Test fun ignoresThirdPartyApps() {
        assertFalse(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.example.messaging",
                channelId = "NETWORK_ALERTS",
                tag = "NetworkNotificationManager",
                title = "Sign in to Wi-Fi network",
                text = null
            )
        )
    }

    @Test fun filtersSystemUiNotificationsLikeAndroidSystem() {
        assertTrue(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.android.systemui",
                channelId = "NETWORK_ALERTS",
                tag = null,
                title = "Sign in to network",
                text = "CampusWiFi"
            )
        )
        assertFalse(
            PortalNotificationListener.isPortalNotification(
                packageName = "com.android.systemui",
                channelId = "SCREENSHOT",
                tag = "screenshot",
                title = "Screenshot saved",
                text = "Tap to view"
            )
        )
        assertFalse(
            PortalNotificationListener.isPortalNotification(
                packageName = "android",
                channelId = "SYSTEM",
                tag = "wifi_calling",
                title = "Wi-Fi calling ready",
                text = "Connected over Wi-Fi"
            )
        )
    }
}
