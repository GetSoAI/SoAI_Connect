# SoAI Connect Release Notes

## 1.1.0

SoAI Connect 1.1.0 lets you save files from the WebUI, view charts and the audio visualizer in fullscreen, and upload files in Incognito Mode. If the connection drops, Connect can reopen the page you were using.

### Highlights

- Save chat exports, File Explorer files, logs, and other WebUI downloads to your device. Android asks where to save each file. Longer downloads show progress and a Cancel button. If Android System WebView is too old for downloads, Connect asks you to update it.
- If a download stops partway through, Connect tries to remove the incomplete file. If Android closes the app and Connect cannot confirm whether the download finished, it leaves the file in place. Check it before downloading again.
- Fullscreen also works in pop-up windows. Press Back once to leave fullscreen without closing the window.
- If a page fails to load because the server or network is unavailable, Connect keeps checking while the app is in the foreground. It reloads the page when the server responds.

### Improvements

- An Incognito session now stays open while you choose files, take a photo to upload, or pick where to save a download. When the session ends, Connect clears temporary photos taken for upload.
- Android alerts now describe more server events in your language, including knowledge indexing, model downloads, private messages, GPU temperature, storage, and quota warnings. Dates, sizes, and temperatures follow your device's language.
- If you tap Reload while the server is unreachable, the current page stays on screen.
- If Android closes Connect in the background, opening it from recent apps restores the last WebUI page. Incognito sessions start fresh.
- Switching between light and dark themes or connecting a keyboard no longer reloads the page.
- Loading and error screens, pop-up windows, and theme changes use short transitions that follow Android's animation setting. A message appears if a page takes longer than usual to load.
- The background notification stays the same during brief reconnections.
- Tapping a control in the WebUI no longer flashes a highlight over it.
- Buttons, menus, and messages have updated translations in many languages.
- Connect now uses AndroidX WebKit 1.18.0, AndroidX Core and Core KTX 1.20.0, and ZXing Core 3.6.0.

### Fixes

- Setup now rejects IPv4 addresses that contain a number above 255. Previously, Connect could mistake them for hostnames.
- Slow responses on some ports could cause setup to miss a server on another port. Connect now allows time to check each port and inspect the server certificate.
- If a different SoAI server answers at your saved address, Connect stops and reports the mismatch. Confirm the address with your server administrator before reconnecting.
- Selecting several files for one upload now adds all of them.
- Microphone recording works in the WebUI after you grant permission.
- Reopening the app from recent apps no longer opens an old alert again.
- Tapping an alert while an error screen is shown now loads the page for that alert.
- Alerts that you read on another device while your phone was offline are removed when it reconnects.
- Rotating the screen during a device name change or logout no longer interrupts the request.
- When you retry a device name change or logout in Settings after losing the connection, Connect checks whether the server already applied it, even on accounts with thousands of active sessions. If Connect cannot verify your session, it stops before sending the request again.
- If the saved certificate details are incomplete, Connect blocks the connection until you reset the saved certificate. After checking with your server administrator, use **Settings → Security → Reset Trusted Certificate** and verify the fingerprint before trusting the certificate again.
- Resetting the trusted certificate takes effect even if you rotate the device before leaving Settings.
- If the HTTPS connection drops during setup, for example when a server restarts behind a reverse proxy, Connect retries the page when the server responds. A dropped connection alone no longer triggers a certificate warning.
- If a server certificate changes more than once while the app is running, Connect asks for approval each time so that background alerts can resume.

## 1.0.8

SoAI Connect 1.0.8 adds Android Back support for WebUI menus, dialogs, and sidebars. It also fixes connection setup and repeated notifications.

### Highlights

- On servers with WebUI support for Android Back, you can close the conversation list in Chat or dismiss a confirmation without leaving the page underneath. Back closes one item at a time, including in pop-up windows.

### Improvements

- Source builds use Gradle 9.9.4.

### Fixes

- Going back from a page that failed to load could leave a blank screen. The previous page is now visible again when it loads.
- If Android interrupts QR setup to ask for local network access, retrying still checks that the server matches the scanned code.
- Connect recognizes the same IPv6 address in full and shortened form when checking the server address and saved certificate.
- You can enter internationalized hostnames with `http://` or `https://`.
- When you enter a discovery port without a protocol, Connect now reports when the server is starting up or shutting down.
- With 500 or more unread notifications, reconnecting after a new alert arrived could bring back old alerts. Connect now keeps track of the most recent alerts across reconnects.

## 1.0.7

SoAI Connect 1.0.7 restores local server access on Android 17 and fixes issues with server discovery, capture permissions, notifications, and Wake-on-LAN.

### Improvements

- Grant local network access when Android asks during local server setup or when you use Wake-on-LAN. If you have denied or revoked access, you can restore it in Android settings. Public server connections work without this permission.
- Updated the Gradle wrapper to 9.9.3 for source builds. The embedded WebUI opts out of Android WebView metrics.

### Fixes

- The app gives your requested HTTP or HTTPS connection priority when discovery advertises a different runtime port.
- A camera or microphone permission result can no longer resolve a newer request after the original WebView request is canceled.
- The background listener waits for the server to start sending events before checking for missed alerts.
- Invalid Wake-on-LAN broadcast addresses show a field error and preserve the previous settings.

## 1.0.6

SoAI Connect 1.0.6 fixes Android server setup, uploads, notifications, and Wake-on-LAN settings.

### Improvements

- Updated AndroidX Lifecycle to 2.11.1, CameraX to 1.7.0, and the Gradle wrapper to 9.9.1.

### Fixes

- Server checks survive screen rotation. Setup flags invalid ports and shows when it switches between HTTP and HTTPS.
- You can open Android settings directly when notification permission is denied. The background notification indicator now clears when the listener stops.
- The WebUI file picker can open again after a cancelled upload, including when Android recreates the app screen.
- Wake-on-LAN rejects malformed MAC addresses and keeps the previous settings when a MAC address or port is invalid.

## 1.0.5

SoAI Connect 1.0.5 improves notification setup and account error messages, and fixes connection validation and camera uploads.

### Improvements

- Notification settings show when Android permissions or notification channels block delivery, with a shortcut to the relevant Android settings.
- Background notification guidance includes a button to open Android battery settings.
- Logout and device-name errors explain the cause, including sign-in requirements, denied access, connection failures, timeouts, and server errors. A reference ID appears when available.

### Fixes

- Addresses containing excessively large port numbers now show an invalid-port error instead of silently starting automatic discovery.
- Camera uploads fall back to file selection when a camera app is unavailable or capture cannot start. Temporary capture files and permissions are cleaned up when capture fails.

## 1.0.4

SoAI Connect 1.0.4 improves certificate handling, notification recovery and connection errors.

### Improvements

- Background notifications show connection and recovery status, reconnect promptly after network changes, and recover missed alerts without restoring dismissed notifications.
- Page-load errors explain the cause and how to retry. Connection checks use the updated loading indicator.
- Updated AndroidX Core to 1.19.1 and Gradle to 9.8.1.

### Fixes

- "Trust once" applies consistently to the WebUI, notifications and account actions. Saved certificates require approval when replaced, and rejecting a certificate no longer causes repeated prompts.
- Incognito Mode clears temporary certificate trust and pending page loads when the session ends. Private HTTPS connections retain live WebUI updates after approval.
- Cancelling an account action when leaving settings no longer shows a failure message.

## 1.0.3

SoAI Connect 1.0.3 adds QR setup for SoAI servers.

### Highlights

- Scan a QR code in the SoAI WebUI to set up a server connection without typing its address.

### Fixes

- Setup checks retain their results, and QR pairing verifies the intended server.

## 1.0.2

SoAI Connect 1.0.2 makes Android notifications and connection checks more dependable, preserves the WebUI while a window changes size, and cleans up temporary camera photos.

### Improvements

- Android notifications now have one native delivery path. This prevents duplicate alerts and prevents notifications that arrived through the former WebUI path from remaining after you sign out, change server, or enable Incognito Mode. The listener can also resume after the device restarts or the app is updated when notifications remain enabled.
- Connection discovery distinguishes a reachable SoAI server that is starting or stopping from a non-SoAI endpoint. Slow HTTPS discovery responses, including those using a certificate that needs approval, receive enough time to complete.
- The notification listener checks whether it may keep running every 30 seconds while connected, rather than repeatedly checking during a healthy connection.

### Fixes

- Android notifications for vault secret prompts now show "Secret required" instead of the generic "New SoAI notification" text. Alerts for OpenAI quota exhaustion, API rate limiting, backup failures, low disk space, messaging accounts that need attention or have recovered, plugin circuit breakers, and login protection also show their own title and message in English and the app's 25 localized language variants.
- On Android 12 and newer, Android can refuse to start the background notification listener, for example when it restarts the listener while SoAI Connect is in the background, and the app crashed when that happened. The listener now stops instead and starts again the next time you open SoAI Connect.
- Resizing SoAI Connect in split-screen or another multi-window mode no longer reloads the WebUI, so the page you are on and any text you have not sent stay in place.
- Fixed camera photos taken for WebUI uploads never being deleted from the device. SoAI Connect now removes photos older than 24 hours when you take a new one. To delete photos left by earlier versions, go to Android Settings > Apps > SoAI Connect > Storage and tap Clear cache. Do not tap Clear storage, which also removes your saved servers and settings.
- Opening or closing the app's notification service no longer blocks the screen during sign-out or server changes. Android capture-permission denials also no longer show an unrelated error message.

## 1.0.1

SoAI Connect 1.0.1 fixes connection discovery, background notification handling, and Wake-on-LAN error reporting.

### Connection discovery

- HTTP and HTTPS attempts each receive their own timeout budget. A slow or stalled first attempt no longer prevents discovery from trying the other protocol, including when a port is entered explicitly.
- Explicit HTTP or HTTPS remains the preferred first attempt. Existing certificate-trust decisions and cleartext warnings remain in effect.
- When discovery finds multiple servers, the error lists their endpoints so you can choose the intended server.

### Notifications

- The background listener checks whether it is still allowed to run while a WebSocket connection remains open, rather than waiting for that connection to end. Checks run every 30 seconds and cover notification settings, permissions, and session availability.
- Reconnection delays include jitter and capped backoff, with the delay reset after a sustained connection.
- Improved listener shutdown and handling of policy changes and revoked authentication.

### Wake-on-LAN

- Delivery failures are no longer reported as an invalid broadcast address. Invalid settings and network delivery failures produce distinct feedback.
- The port field uses digits accepted by its parser regardless of the device's language settings.
- Updated localized messages for discovery and Wake-on-LAN failures.

### Installation and upgrade

- Android 8.0 (API 26) or newer is required. Distribution remains by sideloading from the Releases section of the [SoAI Connect repository](https://github.com/GetSoAI/SoAI_Connect).
- Download `SoAI-Connect-1.0.1-android.apk` and its matching `.sha256` sidecar. APK filenames now use the client version without a build timestamp.
- Verify the checksum and signing-certificate fingerprint using the instructions in this repository's `README.md` before installation. APK signatures use schemes v2 and v3.
- To update an existing installation, install the APK over the app using the same signing identity. Do not uninstall or clear application data; saved servers, trusted certificate pins, preferences, and connection state must be retained.
- After updating, check your saved server connection, certificate trust, notification delivery, and Wake-on-LAN if you use it. Background notifications still depend on Android permissions and battery-management settings.
