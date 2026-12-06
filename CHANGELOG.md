# Changelog

## 2.4.0-rc5

- Fix background captive-portal wakeups by resolving Wi-Fi identity with `FLAG_INCLUDE_LOCATION_INFO` on Android 12+, running portal wakeups directly via `goAsync()` with an 8-second watchdog and per-thread socket cancellation, preserving required `NetworkRequest` capabilities, and upgrading existing periodic jobs.
- Enforce retry cooldowns only after failed sign-in attempts with exponential backoff, and re-arm an idle-capable `AlarmManager` check when rejoining trusted Wi-Fi.
- Add an optional `NotificationListenerService` portal trigger and a direct unrestricted-battery prompt in Auto sign-in settings.
- Exclude VPN interfaces from Wi-Fi selection and detect when an active VPN blocks Wi-Fi sockets without penalizing retry streaks.
- Harden FortiGate form/cookie parsing, early-exit HTTP framing, non-blocking UI Wi-Fi checks, KeyStore corruption recovery, and SHA-256 / forward key-rotation update verification.

## 2.4.0-rc4

- Verify internet access before showing a Wi-Fi sign-in warning after an unexpected redirect. Auto sign-in still pauses when the portal can’t be verified.

## 2.4.0-rc3

- Open the sign-in address detected on saved Wi-Fi and pause automatic attempts when a saved login is rejected.
- Hand off HTTPS portals and certificate warnings to Android. Check the connection when you return to Rejoin.
- Show each saved login once and let a Wi-Fi network follow the default login.
- Check GitHub for updates on open and show available versions on Home. Keep the release metadata used by RC1 and RC2.
- Copy a connection report from Troubleshooting without including credentials or portal tokens.

## 2.4.0-rc2

- Start an early background check when Android detects a captive portal. Keep the scheduled fallback for silent session expiry.
- Skip early checks on unsaved Wi-Fi and Wi-Fi Android already reports as online.
- Keep early checks on Wi-Fi when Android defers them. Skip recovery when Rejoin cannot safely identify the access point.

## 2.4.0-rc1

- Check GitHub Releases for verified in-app updates.
- Show blocked background sign-in on Home and guide location access during setup.
- Add About and System, Light, and Dark theme choices.
- Shrink release APKs and support Android 6.0 and newer.

## 2.4.0-beta4

- Illustrate connection states and animate setup between saved Wi-Fi, login and auto sign-in.
- Refine the launcher mark, typography and screen shapes.
- Build signed APKs and publish versioned releases from GitHub Actions.

## 2.4.0-beta3

- Rebuild the interface with Jetpack Compose Material 3 and add native screen tests.
- Move the app to `com.eithonx.rejoin` and replace the launcher icon.
- Add a manual signed APK workflow and Windows keystore instructions.

## 2.4.0-beta2

- Separate internet status from auto-reconnect readiness and show the relevant action on Home.
- Guide setup through Wi-Fi access, saving a login and turning on auto-reconnect.
- Open the campus sign-in page when a manual reconnect fails.
- Update the launcher icon, app palette and saved-network and login screens.
- Add a Gradle wrapper and documented local signing for release APKs.

## 2.4.0 beta — dark-first interaction redesign

- Replaced the old switch-style auto-recovery interaction with one dedicated screen and explicit Enable / Pause actions.
- Switched all activities and Android dialogs to a consistent dark palette.
- Added a native connection-state glyph and simplified Home to one primary decision.
- Added fast, resumable three-step onboarding; previously configured users skip it automatically.
- Reworked Settings navigation with vector back controls and consistently sized touch targets.
- Moved diagnostic network actions out of Settings into a separate troubleshooting screen.
- Made saved-login management one tappable row per account with contextual actions.
- Preserved the verified FortiGate login adapter, account vault and Android-managed recovery scheduler.


## 2.2.0 beta — background reliability and focused home

- Replaced a fragile chain of one-shot maintenance jobs with a persistent Android periodic job and a separate Wi-Fi-available check.
- Added last-background-run diagnostics and checks for background location, JobScheduler, and battery restrictions.
- Redesigned Home around a single connection state and context-sensitive action, with simpler navigation and less promotional content.
- Added a guided path to Android/Motorola settings when unattended recovery needs permission.
- Preserved the manually verified FortiGate login adapter, encrypted multi-account profiles, and conservative no-login-on-unknown-state behavior.


## 2.1.0 beta — profile management and onboarding

- Added multiple trusted Wi-Fi access points with exact SSID/BSSID matching and friendly labels.
- Added an encrypted multi-login vault; each Wi-Fi uses the default login unless another is explicitly assigned.
- Migrates existing single-account and single-router data from earlier betas.
- Added account editing, optional router assignments, saved-password confirmation and deletion flows.
- Redesigned home interactions to prioritize the user's actual connection state.
- Added the maintainer's GitHub identity, privacy/security documentation and policy tests.

## 2.0.0 beta — Rejoin

- New native visual identity and separate home, settings and activity experiences.
- Android-managed adaptive background verification and Wi-Fi availability events.
- Kept the manually validated FortiGate login adapter.

## 0.9.0 — campus authentication prototype

- Verified actual FortiGate login on a connected Android device.
- Added independent logout, login and DNS-free connectivity tests.

Versions remain beta until cross-device reliability and secure transport are independently validated.
