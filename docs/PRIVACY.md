# Privacy review (Milestone 5)

Drishti Remote for Android is a controller-only client with no accounts, no analytics, no ads and
no telemetry. This document records what the app stores, sends and logs, and the checks performed
before the `v0.1.0` release.

## Local storage

| Data | Location | Notes |
|---|---|---|
| Settings (theme, dynamic color, controller name, stream preset, opt-in clipboard auto-sync, update preferences) | App-private DataStore (`SettingsStore`) | Clipboard auto-sync and automatic update checks default to **off**. |
| Saved PCs (custom name, group, route, address/9-digit ID, optional relay URL, favorite) | App-private DataStore JSON | No passwords or one-time codes are stored; they are re-entered for each connection. Clearable per row in Connect. |
| Session history (host name, route, target, relay URL, timestamps, outcome, stats, view-only flag) | App-private DataStore JSON | Capped at 100 entries; Clear button in Sessions. |
| Downloaded update + pending automatic release metadata | App-private SharedPreferences `drishti_updates` and `cacheDir/updates` | Metadata only (version, URLs, size, SHA-256, staged file path). Cleared when stale or installed. |
| Diagnostics logs | App-private `filesDir/logs` (5 files x 512 KB) | Local only; exported only when the user picks a destination through the system file picker. |
| Received files | `Downloads/DrishtiRemote` via MediaStore (API 29+) or Downloads + `WRITE_EXTERNAL_STORAGE` (API 26-28) | Only after the user accepts an offer or clipboard auto-sync is enabled. |
| Chat transcript | Memory only (max 200 lines) | Never persisted or logged; cleared when the session ends. |
| Active connection secrets (password / one-time code) | Memory only | Held by Compose `remember` (not saveable state) and the in-memory `ConnectRequest` used for Reconnect; cleared on disconnect/dismiss. Never logged or written to disk. |

`android:allowBackup="false"` and `android:fullBackupContent="false"` keep app data out of Android
cloud backup. Uninstalling the app removes the app-private data.

## Network traffic

- **Direct / LAN sessions**: connect only to the address the user enters or selects from UDP 47825
  LAN discovery; payloads are end-to-end encrypted (SRP-6a + AES-256-GCM).
- **Relay sessions**: connect to the user-supplied relay URL and send the target 9-digit ID and
  controller name as required by the protocol; no other identity is sent.
- **LAN discovery**: listens to host announcements on UDP 47825; it does not upload device data.
- **Updates** (manual Check now or opt-in schedule): `GET` requests to the public GitHub Releases
  API/assets for the configured repository with only `Accept` and `User-Agent:
  DrishtiRemote-Android/<version>` headers. No account, device ID or install ID is sent. The APK is
  verified by SHA-256, package name, monotonic version code and release signing certificate before
  install.
- No third-party analytics, crash-reporting or advertising SDKs are included (`gradle/libs.versions.toml`).

## Logging rules

- Log calls use only `AppLog` (`RotatingLog`); there are no `android.util.Log`, `println` or
  stack-trace writes in app/core production code.
- Entries are single-line, control characters are flattened, category/message/throwable lengths
  are capped, and files rotate at 512 KB with 5 retained files.
- Logged: app start + version, session route/auth mode/view-only flag/connect stages, failure
  codes, close outcome/reason, duration, update lifecycle version numbers and short failure text.
- Never logged: passwords, one-time codes, SRP material, session keys, clipboard text/images/files,
  chat messages, screen contents, file bytes, relay/device secrets.
- Exported log reports include the app version and timestamps. Exception messages may mention the
  public GitHub URL or local app-private paths; treat exported logs as support data and share them
  only with the developer.

## Android permissions

| Permission | Purpose |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Sessions, relay, LAN discovery, update checks. |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | Receive LAN multicast announcements while discovery is active. |
| `POST_NOTIFICATIONS` | Optional file-transfer/update notifications (requested only when needed). |
| `REQUEST_INSTALL_PACKAGES` | User-confirmed in-app update install through `PackageInstaller`. |
| `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion=28`) | Save received files to Downloads on Android 8-9 only. |

No location, camera, microphone, contacts or background clipboard access permissions are declared.
Cleartext traffic is enabled only because self-hosted `ws://` relays and direct LAN sessions use
unencrypted transport framing with end-to-end encrypted payloads.

## Review checks (2026-12-26)

- Audited all `AppLog` call sites and `RotatingLog`/`AppLog` implementation; no secret, clipboard,
  chat, frame or file content is logged.
- Audited `ConnectRequest`/`ConnectScreen` secret handling (memory only, no saveable state, no logs).
- Audited DataStore keys and models: only device/history/settings metadata, no credentials.
- Audited network endpoints and headers (relay, direct, LAN discovery, GitHub Releases API/assets).
- Audited manifest (`allowBackup=false`, no `fullBackupContent`, minimal permissions) and Gradle
  dependency catalog (no telemetry/crash libraries).
- Privacy behavior is covered by `RotatingLogTests` and view-model/update tests; exported logs are
  user-initiated via SAF.
