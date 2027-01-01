# Privacy review (Milestone 5)

Drishti Remote for Android is a controller-only client with no accounts, no analytics, no ads and
no telemetry. This document records what the app stores, sends and logs, and the checks performed
before the `v0.1.0` release.

## Local storage

| Data | Location | Notes |
|---|---|---|
| Settings (theme, dynamic color, controller name, stream preset, opt-in clipboard auto-sync, update preferences, host device ID/name/optional relay URL/direct port/capture resolution/audio/P2P prefs, host auto-accept-files preference, recording list limit, log retention defaults, optional unattended password SRP salt + verifier) | App-private DataStore (`SettingsStore`) | Clipboard auto-sync and automatic update checks default to **off**. Host settings only configure this device as a host. Unattended host access stores only the salted SRP verifier (never the password). |
| Saved PCs (custom name, group, route, address/9-digit ID, optional relay URL, favorite) | App-private DataStore JSON | No passwords or one-time codes are stored; they are re-entered for each connection. Clearable per row in Connect. |
| Session history (direction Host/Controller, host or controller name, route, target, relay URL, timestamps, outcome, stats, view-only flag, host auth mode) | App-private DataStore JSON | Capped at 100 entries shared by controller and host sessions; Clear button in Sessions. Host session rows store only metadata (controller name, route/P2P, view-only, auth mode, duration, outcome), never session content or secrets. |
| Downloaded update + pending automatic release metadata | App-private SharedPreferences `drishti_updates` and `cacheDir/updates` | Metadata only (version, URLs, size, SHA-256, staged file path). Cleared when stale or installed. |
| Diagnostics logs | App-private `filesDir/logs` (5 files x 512 KB) | Local only; exported only when the user picks a destination through the system file picker. Deletable by age, latest-N count, individually, or all from Settings. |
| Received files | `Downloads/DrishtiRemote` via MediaStore (API 29+) or Downloads + `WRITE_EXTERNAL_STORAGE` (API 26-28) | Controller: only after accepting an offer (or auto-accepting for the session) or enabling clipboard auto-sync. Host: files sent by an approved controller session (regular file offers prompt Accept/Decline unless auto-accepted for the session or enabled in the host setting; copied-file clipboard batches always auto-accept); resumable partials stage in app-private `filesDir/transfer-partials`. Contents are never logged. |
| Session recordings (`.drishtirec`) and MP4 exports | App-specific external `files/Movies/DrishtiRemote/Recordings` (`getExternalFilesDir(DIRECTORY_MOVIES)`), fallback `filesDir/recordings`; MP4 export stages a `.part` temp file in the app cache | Only when the user taps **Record** in the viewer or **Record host screen** on the Host tab. Unencrypted, local-only `.drishtirec` files containing remote JPEG video frames (viewer) or this device's captured host JPEG frames (host) only, never chat, clipboard text/images/files, audio or file-transfer contents. Not announced to the host and allowed in view-only sessions; capture only with consent. Viewer recordings are shared only when the user taps **Share** (FileProvider URI grant), playable/shared/deletable/exportable from Settings, removed on uninstall. **Export MP4** runs locally with `MediaCodec`/`MediaMuxer` (video-only), writes a temporary `.part` file in app cache, then copies it to the destination the user picks in the system file picker (SAF, no extra storage permission) and deletes the temp file. |
| Chat transcript | Memory only (max 200 lines) | Never persisted or logged; cleared when the session ends. |
| Host system audio | Memory only (streamed PCM or negotiated IMA ADPCM) | Played through Android `AudioTrack`; when this device hosts with opt-in **Share system audio** (Android 10+), captured media/game playback buffers in memory and is encoded only into the encrypted session packets (PCM or ~4:1 ADPCM when the controller supports it; decoded in memory on the controller). Never written to disk, recordings, clipboard or logs. No microphone access or recording permission for controller playback. |
| File-transfer resume-key cache | Memory only (LRU, max 32 entries) | SHA-256 resume hashes keyed by SAF URI + file size + positive last-modified timestamp; never persisted or logged; cleared when the process ends or entries are evicted. |
| Active connection secrets (password / one-time code) | Memory only | Held by Compose `remember` (not saveable state) and the in-memory `ConnectRequest` used for Reconnect; if reconnect authentication fails, the current one-time code or unattended password entered in the overlay replaces it in memory only; cleared on disconnect/dismiss. Never logged or written to disk. |

`android:allowBackup="false"` and `android:fullBackupContent="false"` keep app data out of Android
cloud backup. Uninstalling the app removes the app-private data.

## Network traffic

- **Direct / LAN sessions**: connect only to the address the user enters or selects from UDP 47825
  LAN discovery; payloads are end-to-end encrypted (SRP-6a + AES-256-GCM). When a relay session
  upgrades to Direct P2P, the app exchanges UDP reflection/hole-punch candidates and probes only
  with the paired peer and the configured relay's UDP reflector (no personal data beyond IP/port
  metadata already required for networking); traffic stays end-to-end encrypted, and the relay is
  closed on success.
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
  codes, close outcome/reason, duration, update lifecycle version numbers, recording lifecycle
  events (started/saved frame count/no frames/max length/start or save failure text) and short
  failure text.
- Never logged: passwords, one-time codes, SRP material, session keys, clipboard text/images/files,
  chat messages, screen contents, recorded frame bytes, recording file paths, audio PCM/playback
  details, or file contents; recording paths appear only in transient UI notices where the user
  started or saved a recording.
- Exported log reports include the app version and timestamps. Exception messages may mention the
  public GitHub URL or local app-private paths; treat exported logs as support data and share them
  only with the developer.

## Android permissions

| Permission | Purpose |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Sessions, relay, LAN discovery, update checks. |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | Receive LAN multicast announcements while discovery is active. |
| `POST_NOTIFICATIONS` | Optional file-transfer/update notifications and the ongoing host-mode foreground notification (requested only when needed). |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Keep Android host screen capture alive while hosting; the service starts only after the user approves the system screen-capture prompt and shows an ongoing notification with Stop. |
| `REQUEST_INSTALL_PACKAGES` | User-confirmed in-app update install through `PackageInstaller`. |
| `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion=28`) | Save received files to Downloads on Android 8-9 only. |
| `RECORD_AUDIO` | Android 10+ host **Share system audio** only (off by default): required by Android's `AudioPlaybackCapture` to stream this device's media/game playback to an approved controller. The microphone is never used or captured. |

No location, camera, contacts or background clipboard access permissions are declared.
Cleartext traffic is enabled only because self-hosted `ws://` relays and direct LAN sessions use
unencrypted transport framing with end-to-end encrypted payloads. System audio is host-to-controller
playback: the Android controller plays what an opted-in host sends through the default media
output; an Android 10+ host with opt-in **Share system audio** captures only media/game playback
(not the microphone) through `AudioPlaybackCapture` and streams it inside the encrypted session.

## Session recording privacy (Milestone 6)

- Session recording is **opt-in per session** through the viewer's Record button, local-only and
  video-only: `SessionRecordingManager` writes only received JPEG video frames; it never captures
  chat, clipboard (text/images/files), file transfers, audio or microphone/camera input.
- Recording is not announced to the host and remains available in view-only sessions, so the user
  is responsible for having consent; the Settings card and viewer note state that recordings stay on
  the device and capture only the remote video stream.
- Files are unencrypted `.drishtirec` containers (same format as Windows) stored in app-specific
  external storage that other apps cannot access without a user-initiated FileProvider Share grant.
  Users should protect/delete files they no longer need; uninstalling the app removes them.
- Logging never includes frame contents; save/start notices contain the local file path in UI
  transient messages (matches Windows) and logs record only frame counts and short error text.
- No new permissions, analytics or network traffic were added for recording. MP4 export is
  local-only (Android `MediaCodec` H.264 + `MediaMuxer`), re-encodes frames with the selected
  variable/constant timing and 1920/1280/720 px resolution cap, stages a cache `.part` file that is
  deleted on success/cancel/failure, and writes the finished video only to the SAF destination
  chosen by the user; no audio is included.
- Android-host recording is opt-in from the Host tab (**Record host screen**) while hosting. It
  writes the same local-only `.drishtirec` files with this device's captured screen JPEG frames,
  never chat/clipboard/file contents or audio, is not announced to controllers, and stops/saves
  automatically when hosting stops. The Host privacy notes above otherwise still apply.

## Host system audio privacy (Milestone 7)

- Host-to-controller audio is opt-in on the sending host (**Share system audio**, off by default):
  on the Windows host under Settings, and on an Android 10+ host under the Host tab (requires
  `RECORD_AUDIO` and uses MediaProjection playback capture; Android 9 and older cannot send audio).
  The receiving controller never starts or requests it. Audio arrives only inside the
  end-to-end encrypted session as PCM packet kind 6 (or negotiated IMA ADPCM packet kind 7 when
  both peers advertise support), only after the host advertises
  `supportsAudio: true`; legacy hosts stay silent. Neither side sends microphone audio or
  controller-to-host audio.
- Playback uses `android.media.AudioTrack` with `USAGE_MEDIA`/`CONTENT_TYPE_MUSIC`; PCM chunks live
  only in memory and are never persisted, written to `.drishtirec` recordings, included in
  clipboard/diagnostics, or logged. Muting drops incoming chunks. Audio focus is requested through
  `AudioManager` (`AndroidAudioFocusManager`) only while playback/mute state needs it and is
  abandoned on mute/stop/dispose; focus handling stores no user data and adds no permissions.
- No new permissions for playback. Android host audio sharing additionally declares
  `RECORD_AUDIO` (referenced only by opt-in Android 10+ `AudioPlaybackCapture`, never the
  microphone) and adds no analytics or network traffic. Audio remains available in view-only
  sessions because it is host output, not remote control; the viewer shows Mute/Unmute only when
  the host advertises audio.

## Android host privacy (Milestone 13)

- Hosting is opt-in per session from the Host tab, requires the system MediaProjection screen
  capture consent prompt and keeps a foreground notification visible with a Stop action. Screen
  frames are captured in memory, JPEG-encoded, and sent only inside the end-to-end encrypted
  session; frames are never written to disk, recordings, clipboard, diagnostics or logs.
- Connections require the rotating one-time code and an explicit Allow/Deny consent prompt in
  the app (60 s timeout while backgrounded), unless the user has explicitly set an optional
  unattended password on the Host tab. In that case controllers authenticating with the password
  skip the approval prompt; only the salted SRP salt + verifier are stored in app-private
  DataStore (the plaintext password is never stored or logged, and password fields stay in
  memory). The host supports regular file transfers in both directions (2 GiB cap, resumable
  app-private partial staging): controller -> host receives into the user-visible
  `Downloads/DrishtiRemote` folder (regular offers prompt Accept/Decline with an optional
  auto-accept-for-session choice and an opt-in Host setting for always auto-accepting; Android
  8-9 asks for storage permission in the Host tab,
  Android 10+ uses MediaStore), and host -> controller sends a file the user explicitly picks
  from the Host tab via the Android Storage Access Framework (only the selected URI is streamed,
  read permission is granted by the picker, no extra storage permission is requested, and the
  picked path/contents are never logged). Host system audio sharing is off by default; when the
  user enables **Share system audio** on Android 10+, grants `RECORD_AUDIO`, and starts hosting,
  `HostAudioCapture` captures this device's media/game playback through
  `AudioPlaybackCaptureConfiguration` (never the microphone) into memory-only PCM chunks streamed
  inside the encrypted session to approved controllers, including view-only sessions; audio is
  never recorded, persisted or logged, and the capture is released when hosting stops. Without
  opt-in audio, `supportsAudio` is false. Plain-text, PNG-image (≤12 MiB) and copied-file clipboard sync (≤8 files,
  ≤16 MiB each, ≤32 MiB total; files → image → text precedence) is offered when not view-only
  (never logged or persisted, skipped in view-only sessions, and Android 10+ background read
  restrictions apply; clipboard images are staged temporarily under the app cache for the system
  clipboard FileProvider; controller clipboard files are applied as a URI list to the Android
  clipboard only after the final file commits; host clipboard file URIs are read only while the
  host app is foreground and only the selected files are streamed to the approved controller);
  file contents are never logged or scanned; no microphone, contacts or location access is added.
- Input injection uses `HostAccessibilityService`, enabled explicitly by the user in Android
  Accessibility settings. While hosting it reads only the focused editable/accessibility node to
  perform best-effort text append/edit/selection, clipboard node shortcuts (Ctrl+A/C/X/V),
  pointer gestures, and global Back/Home/Recents/lock/screenshot plus volume/media actions for
  controller keys; accessibility data is not stored, logged or sent anywhere. Input is ignored in
  view-only sessions and when the service is disabled. Secure/password fields and apps that block
  accessibility editing may ignore injected text edits.
- The 9-digit host device ID, display name, optional relay URL and direct port are stored in the
  same app-private DataStore settings; the one-time code lives only in memory. Host logs contain
  generic lifecycle/transport/error metadata only (no device ID, code, controller input, chat or
  screen content). Accepted host sessions add a local history row (controller name, route/P2P,
  view-only flag, auth mode, duration, outcome) to the shared 100-entry DataStore history;
  Connect's recent list filters to controller sessions.

## Review checks (2026-12-26)

- Audited all `AppLog` call sites and `RotatingLog`/`AppLog` implementation; no secret, clipboard,
  chat, frame or file content is logged (recording logs omit frame data and file paths).
- Audited `ConnectRequest`/`ConnectScreen` secret handling (memory only, no saveable state, no logs).
- Audited DataStore keys and models: only device/history/settings metadata, no credentials.
- Audited network endpoints and headers (relay, direct, LAN discovery, GitHub Releases API/assets).
- Audited manifest (`allowBackup=false`, no `fullBackupContent`, minimal permissions) and Gradle
  dependency catalog (no telemetry/crash libraries).
- Privacy behavior is covered by `RotatingLogTests`, view-model/update tests, and recording
  tests (`SessionRecordingTests`, `RecordingPlaybackTests`, `SettingsViewModelRecordingsTests`);
  exported logs and recordings sharing are user-initiated via SAF/FileProvider.
