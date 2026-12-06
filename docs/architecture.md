# How Rejoin works

Setup and build instructions are in the [README](../README.md).

## Wi-Fi identity

`WifiProbe.current()` selects an Android `Network` with `TRANSPORT_WIFI` and `NET_CAPABILITY_NOT_VPN`, excluding active VPN interfaces. On Android 12+ (API 31+), it resolves unredacted `WifiInfo` via a short-lived `NetworkCallback(FLAG_INCLUDE_LOCATION_INFO)` off the main thread and keeps a 1.5-second per-network cache (bypassed right before credential submission). SSID and BSSID must match an explicitly saved `TrustedNetworks.Profile`; cellular networks, VPNs, and unfamiliar access points are never authentication targets.

`TrustedNetworks` stores up to 32 entries. Profiles are identified by stable UUIDs and may have friendly display names. The old single-network preference is migrated when first read.

## Saved logins

`CredentialVault` uses Android Keystore AES-GCM to encrypt a local account collection. The legacy single-account ciphertext is migrated in place, using the existing Android Keystore alias. Each saved login has an internal UUID and a human-friendly label. The password is never returned to a UI text field after saving. If the system invalidates the Keystore key, Rejoin detects the unreadable vault and lets the user explicitly confirm resetting it before saving new logins.

A router's `loginId` is optional. Without one, its login is the default saved account; if an explicitly selected login is unavailable, no account is submitted. Deleting a login returns linked routers to default **after confirmation** in the UI. Clearing every saved account resets assignments and disables automatic recovery.

## Detect, decide, recover

The main recovery path is:

1. Match the physical non-VPN Wi-Fi connection to a saved profile.
2. Check public connectivity on that Wi-Fi using a small IP-only HTTP request to Cloudflare (`1.1.1.1`). Use verified public HTTPS only if the first check is inconclusive.
3. If online, clear any failure cooldown and ask Android to validate Wi-Fi if needed.
4. If the known CU captive portal is confirmed, check consent, available credentials, and the failure-only cooldown (`2m` -> `4m` -> `8m` -> `15m` cap, cleared once online).
5. In automatic mode (outside immediate broadcast/notification triggers), wait a short random delay and recheck to avoid duplicate logins with other devices.
6. Use `FortinetLoginV2` to obtain a fresh portal form (stripping scripts/styles/comments and merging `Set-Cookie` headers across hops) and submit the chosen saved credentials **once** to the known gateway.
7. Verify public connectivity before claiming success; ask Android to refresh its captive status where appropriate. If an active VPN blocks Wi-Fi socket binding (`EPERM`), report `VPN_BLOCKED` without penalizing the failure streak.

Uncertain connectivity never authorizes an unattended login. Only an explicit user action can request manual recovery outside the confirmed captive state.

## Background scheduling

`RecoveryScheduler` combines four zero-foreground-service triggers:

- **Captive-portal `PendingIntent` (`ACTION_CAPTIVE_PORTAL`, request code `81`):** `NetworkWakeReceiver` executes `SessionEngine.run()` immediately via `goAsync()` with an 8-second watchdog that cancels only its own worker thread's active socket/connection and schedules a `JobScheduler` retry if timed out or busy.
- **Trusted Wi-Fi join `PendingIntent` (`ACTION_WIFI_JOINED`, request code `83`):** Re-arms the idle check as soon as you join a saved Wi-Fi and triggers an early check if the network is unvalidated or lacks a fresh online observation.
- **Idle-capable `AlarmManager` check (`ACTION_IDLE_CHECK`, request code `82`):** Uses `setAndAllowWhileIdle()` while on a saved Wi-Fi to catch silent FortiGate session expiry in Doze (re-armed across reboots using `elapsedRealtime()`).
- **Persisted `JobScheduler` fallback (`JOB_ID = 417`, `SCHEDULE_SCHEMA = 2`) & one-shot retry (`EVENT_JOB_ID = 418`):** Balanced requests 30 minutes and Responsive requests 15 minutes.
- **Optional `PortalNotificationListener`:** A `NotificationListenerService` bound by `system_server` that wakes immediately on system captive-portal notifications (debounced and gated to system/networkstack packages).

## Security boundary

The tested adapter is restricted to the CU FortiGate gateway. This beta does **not** bypass captive authentication, skip TLS checks or attempt third-party sign-in. The campus login HTTP transport is still vulnerable to network interception; a general-purpose public release needs a verified secure portal and additional supported adapters.

Wi-Fi SSID/BSSID matching is not strong authentication against a malicious access point. Do not deploy this beta on networks you do not administer or have permission to use.

## Testing

`:app:testDebugUnitTest` tests recovery timing, failure cooldown backoff, exact router matching, default login selection, HTTP framing/form parsing, and notification listener filtering. Manual on-device testing must additionally cover: migration after upgrade; Wi-Fi switches; app background and idle; reboot; wrong passwords; multiple accounts; deletion and reassignment; active VPN interaction; and campus gateway outages.

A clean build and passing unit tests are not evidence of overnight background reliability.
