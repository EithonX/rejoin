# Privacy

Rejoin runs on your phone. It has no analytics, ads, or developer-operated account service.

## On your phone

Rejoin keeps the Wi-Fi names and access point identifiers you save, your login and network preferences, recent connection summaries, and the state it needs to schedule checks. Saved usernames and passwords are encrypted using Android Keystore. Android may require location permission to show the connected Wi-Fi's identity. Rejoin uses that identity to check whether the connection matches a saved network.

## Network requests

- **Campus sign-in.** If you opt in to HTTP sign-in, Rejoin sends your saved username and password to Chandigarh University’s FortiGate portal over the selected Wi-Fi during manual and automatic sign-in. The portal uses HTTP. Someone who can intercept the traffic can read the credentials as they are sent.
- **Connection checks.** Rejoin contacts Cloudflare (`1.1.1.1` / `1.0.0.1`) over the selected Wi-Fi to check internet access. These requests carry standard network information such as your IP address and do not include saved credentials.
- **Updates.** Rejoin checks GitHub Releases when opened and when you request a check. Repeat automatic checks are limited to once every five minutes while using the app, with a retry when Wi-Fi comes back online. The request does not contain your saved Wi-Fi details or login. An APK downloads only when you choose to install an update, and Rejoin verifies it before handing it to Android.

## Troubleshooting reports

You can copy a connection report from Troubleshooting. It includes Android connection, battery/notification-trigger, and permission status along with recent check times and status summaries. It leaves out Wi-Fi names, access point identifiers, logins, and portal tokens. Rejoin only writes the report to your clipboard when you tap Copy report.

## Delete saved data

Use **Settings → Saved logins** or **Settings → Saved Wi-Fi** to remove individual entries. **Settings → Troubleshooting** can clear all saved logins. Clear Rejoin’s storage in Android settings or uninstall the app to remove its local data.

For privacy questions, contact [EithonX](https://github.com/EithonX).
