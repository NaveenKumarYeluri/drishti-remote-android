# Drishti Remote Android - Project State & AI Handoff

This file is the fast-start context for any AI or developer picking up this repository. Read it
first, then only the specific doc or source file you need. Keep this file updated at the end of
every milestone so the next session does not have to rediscover the state.

## 1. What we are building

The **Android controller** for Drishti Remote. It connects to a Drishti Remote host (Windows app in
the sibling `../windows-remote-access-application` checkout, upstream
`NaveenKumarYeluri/drishti-remote`) and provides a modern remote-desktop experience.

- **v1 scope:** controller only. Android-as-host is a later milestone.
- **Name / ID:** Drishti Remote, `applicationId = dev.drishti.remote`, namespace `dev.drishti.remote`.
- **License:** AGPL-3.0-or-later (same as the Windows app).
- **Remote:** `NaveenKumarYeluri/drishti-remote-android` (public).
- **Commits:** author `NaveenKumarYeluri <246624554+NaveenKumarYeluri@users.noreply.github.com>`.

## 2. Agreed decisions (owner Q&A)

| Topic | Decision |
|---|---|
| Scope | Controller only for v1 (view/control Windows/Linux hosts). |
| UI | Kotlin + Jetpack Compose, Material 3, dynamic color, dark/light/system. |
| Connectivity | All three: LAN discovery (UDP 47825), direct TCP (47821), relay via 9-digit device ID. |
| v1 features | Live view + touch/mouse control, view-only, keyboard + clipboard, quality presets, multi-monitor, saved devices + history, trackpad + gestures, file transfer both ways, themes. |
| Android support | Android 8.0+ (`minSdk 26`), phones + tablets, `targetSdk 36`, `compileSdk 37.1`. |
| Builds | GitHub Actions only on the owner's PC. No local JDK/Android SDK is installed; do not install large toolchains locally. |
| Signing | Release keystore generated locally, backed up outside the repo, stored as encrypted GitHub Actions secrets. CI signs every release with it. CI debug artifacts use a separate persistent debug keystore secret (`ANDROID_DEBUG_KEYSTORE_BASE64`/`_PASSWORD`, `ANDROID_DEBUG_KEY_ALIAS`/`_PASSWORD`) with monotonic debug `versionCode` (`100000 + run number`) so debug updates install across runs; debug and release tracks cannot cross-update (one-time uninstall required; pre-2026-12-27 debug artifacts used ephemeral keys). Never commit any keystore. |
| Updates | GitHub Releases APK + in-app updater (mirrors Windows since 2026-12-25): automatic checks are opt-in off by default, manual Check now always works; weekly default schedule, daily/monthly/custom every N days (1..365); ask first, auto-download optional off by default; stable channel by default. See `docs/UPDATES.md`. |
| Session recording | Local-only `.drishtirec` files (remote JPEG video frames for controller recordings, or captured host JPEG frames for opt-in Android-host recordings; no chat, clipboard, files or audio). Viewer recording is allowed in view-only sessions and not announced to the host; host recording is controlled from the Host tab. Android saves in app-specific external `Movies/DrishtiRemote/Recordings` (no storage permission) with in-app playback, FileProvider sharing, and **Export MP4** (H.264 `MediaCodec`/`MediaMuxer`, video-only, SAF destination, progress/Cancel, VFR original timing by default or constant rate, 1920/1280/720 px longest-side re-encode). Mirrors Windows `2b59a51` / `81a9b00`; MP4 export and host recording are Android Milestone 5 work (`cfaeaa2`, `2863b3f`, `b6d459c`, `ec08d12`). |
| Host system audio | Host-to-controller playback: Windows host opt-in **Share system audio**, and Android 10+ host opt-in Host tab **Share system audio** (AudioPlaybackCapture via MediaProjection + `RECORD_AUDIO`, off by default, 48 kHz stereo PCM packet kind 6 or negotiated IMA ADPCM packet kind 7 (~4:1) when the controller advertises `supportsAdpcmAudio` in hello, `session_info.supportsAudio`/`audioCodec` gate with legacy PCM fallback). Mute/Unmute in viewer, allowed in view-only, never recorded/logged, no microphone capture. Milestone 12 adds Android audio-focus request/abandon, duck to volume 16, transient-loss pause/resume, and permanent-loss pause until unmute/reconnect. Milestone 21 adds Android host capture. Milestone 5 adds IMA ADPCM (`f233daf`, `7c91316`). Mirrors Windows `fa63138` / `490fa2f`. |
| Direct P2P | Relay sessions upgrade to reliable encrypted direct IPv4/IPv6 UDP (`DRU1`) before SRP when the relay advertises `p2p`+`udpPort` and the host allows P2P (Windows host or Android host toggle, default on); up to 2 candidate ports per family (4 total), version 3 failover-capable offers, version 2 `DRP2` probes with socket selection and host-authoritative commit convergence, legacy v1 `DRP1` interop; hole-punch failure falls back to relay cleanly; the relay session stays paired and mid-session UDP failure replays unacknowledged `DRF1` frames over the relay with duplicate suppression, updating labels/history to Relay. Viewer, diagnostics, host active sessions and history show Direct P2P / Direct P2P connection. Mirrors Windows `80d9fd5` / `fd403d9` / `86ccdf2` plus IPv6/multi-port `d1d537b` and networking refinements `384401a`; Android host Milestone 22 + 26 + 35. |
| Android host | Android can host screen-sharing sessions from the **Host** tab: 9-digit device ID, attended rotating one-time code + approval, optional unattended password backed by a stored SRP verifier (password connections skip approval), direct TCP `47821` + LAN discovery + optional relay `/ws/host`, MediaProjection JPEG capture with configurable longest-side cap (1280/1920/2560, default 1920), automatic rotation handling and `session_info` layout re-announcement, AccessibilityService pointer/text/raw-key input (text editing, clipboard shortcuts, global Back/Home/Recents/lock/screenshot, volume/media keys), clipboard sync both directions (plain text <=1 MiB, PNG images <=12 MiB, copied-file batches <=8 files/<=16 MiB each/<=32 MiB total applied after final file; precedence files -> image -> text; foreground-only reads), controller->host file receiving into `Downloads/DrishtiRemote` (resumable, 2 GiB cap, view-only blocked; regular offers prompt Accept/Decline, clipboard batches auto-accept), host chat replies with unread badge/transcript, host->controller **Send file** per active session (SAF picker, progress with bytes/total, pause/resume/cancel/retry, view-only hidden/blocked), optional host system audio sharing (Android 10+, Host tab **Share system audio** off by default, `RECORD_AUDIO` playback capture via MediaProjection, 48 kHz stereo PCM packet kind 6 to all controllers, view-only allowed, never recorded/logged), Direct P2P relay->UDP upgrade (Host tab **Direct P2P (UDP hole punching)** toggle on by default, `register.supportsP2P`, host-side negotiation before SRP, fallback relay, IPv4/IPv6 multi-port candidates, mid-session relay failover with retained relay session and UI/history switch to Relay), host session history (accepted sessions recorded as Host session rows; Connect recent shows controller sessions only), foreground `mediaProjection` service + Stop notification, and background keep-awake overlay. Advertises clipboard true, file transfer true when not view-only, audio true only while audio sharing capture is active; host limitations tracked in `docs/WINDOWS-PARITY.md` #11. Milestone 13 (`29230e7`/`9cfe010`) + Milestone 15 text (`abbe42c`/`9a1643a`) + Milestone 16 images (`254159e`/`a297086`) + Milestone 17 unattended password (`c6e7e4f`/`226d178`) + Milestone 18 file receive (`3824c80`/`968dc9d`) + Milestone 19 file send (`020e1db`/`983cc37`, fix `fbad17d`) + Milestone 20 clipboard file batches (`55cd14e`/`19ae82f`) + Milestone 21 host audio (`b409def`/`29b904b`) + Milestone 22 host P2P (`2f3506c`/`eadd889`) + Milestone 23 host session history (`d0ab013`) + Milestone 24 raw key input (`f92e115`/`3580d0f`) + Milestone 25 capture resolution/rotation (`049996f`/`9bf1b4e`) + Milestone 26 IPv6/multi-port P2P (`bfa4e83`/`baa7583`) + Milestone 27 host chat/file-offer prompt/file-transfer UX (`d29c05a`..`b7852f2`). |
| Windows repo | Minimal, separately committed, coordinated fixes are allowed when Android needs a host/protocol fix. Record them in both repos. |
| Git history | Small, meaningful commits with conventional prefixes (`feat(core):`, `feat(app):`, `fix:`, `docs:`, `test:`, `ci:`, `build:`, `chore:`). Never squash unrelated work. |

## 3. Non-negotiable rules

- **No personal or sensitive data in git.** No real names, personal emails, local user paths,
  device IDs, keystores, passwords, settings/history files, or secrets. `.gitignore` already blocks
  the usual suspects. Never weaken it.
- **No secrets in logs or chat output.** Passwords and one-time codes are normalized/trimmed but
  never logged.
- **CI is the compiler.** Push small commits and read failed logs with
  `gh run view <run-id> --log-failed` (filter, do not paste whole logs). Keep CI green.
- **Token control:** read `AGENTS.md` first; prefer `docs/PROTOCOL.md` over re-reading the large
  Windows sources; grep before reading whole files; never dump full CI logs.
- **Do not edit the Windows repo** unless a protocol/host gap blocks Android; keep such changes
  minimal and in their own commit.
- **After local work:** remove temporary files you created (temp downloads, scratch folders,
  scratch keystore copies, test output).

## 4. Toolchain (pinned in `gradle/libs.versions.toml`)

| Component | Version |
|---|---|
| Gradle wrapper | 9.9.4 (distribution + wrapper jar sha256 pinned; warning-free current release) |
| Android Gradle Plugin | 9.5.3 (built-in Kotlin; do **not** apply `org.jetbrains.kotlin.android`) |
| Kotlin / Compose compiler / serialization plugin | 2.5.0 (declared via root plugins, aligns AGP's built-in KGP) |
| compileSdk / targetSdk / minSdk | 37.1 (minorApiLevel 1) / 36 / 26 |
| Compose BOM | 2026.12.00 (Compose 1.13.1, Material3 1.5.0; requires compileSdk 37.1 + AGP 9.3.1+) |
| Core libs | core-ktx 1.20.0, activity-compose 1.13.1, lifecycle 2.11.1, navigation-compose 2.10.2, work 2.12.0, datastore 1.3.0, okhttp 5.5.1, coroutines 1.11.0, serialization-json 1.13.0 |
| Tests | JUnit 4.13.2, kotlin-test 2.5.0, coroutines-test 1.11.0 |
| CI actions | checkout v7, setup-java v6 (Temurin 21), gradle/actions/setup-gradle v6, upload-artifact v7, download-artifact v8, softprops/action-gh-release v3 |

Bumping a version: change only the catalog (and `docs` if needed), let CI prove it, commit as
`build: bump ...`.

## 5. Repository map

```
app/src/main/java/dev/drishti/remote/     MainActivity, Compose theme and navigation shell
  data/       DataStore settings/history models, AddressBook rules, ConnectRules
  transfer/   ContentUriFileSource (progress/cancel + cached resume keys),
              AndroidReceiveTargets (MediaStore/legacy + resumable partials with cancellable
              finalizing copy), TransferFileNames, notifications
  recording/  AppRecordings (folder/list rules, MP4 export UI state), SessionRecordingManager
              (viewer/host recorder state), RecordingMp4Rules + AndroidRecordingMp4Exporter
              (MediaCodec H.264 + MediaMuxer MP4 export), RecordingPlayback (pure timing/frame index),
              RecordingPlayerController (ticker/decode)
  audio/      AudioPlayback (interface), AndroidAudioPlayback (AudioTrack 48 kHz PCM16 stereo),
              AudioFocusManager/AudioFocusChange/NoOpAudioFocusManager, AndroidAudioFocusManager
              (API 26 AudioFocusRequest, main-looper callbacks), SessionAudioController
              (mute/start/notice/focus/lifecycle state)
  host/       HostRuntime (shared UI/consent StateFlow), HostEngine (capture/TCP/LAN/relay/OTP/
              sessions), HostScreenCapture (MediaProjection JPEG), AndroidHostService
              (foreground mediaProjection service) + HostStopReceiver, HostAccessibilityService
              (gestures/global actions/text), AndroidHostInput (protocol mouse/wheel/key/text),
              AndroidHostClipboard (text/PNG images/copied files), AndroidHostFileReceive (Downloads receive
              targets), HostAudioCapture (MediaProjection playback capture), HostKeyMapper (pure
              Windows VK -> host action/text-edit mapping), HostKeepAwakeOverlay, HostUnattended
  ui/         Session/Settings view models, ChatTranscript, screens (incl. RecordingPlayerDialog), input helpers, theme
  viewer/     StreamStats
core/src/main/kotlin/dev/drishti/core/
  crypto/     Srp.kt (SRP-6a client+host), SecureChannel.kt (AES-256-GCM), OneTimeCode.kt
  input/      VirtualKeys.kt, InputControls.kt
  protocol/   ControlMessage.kt, SessionPackets.kt, ChatRules.kt, ClipboardRules.kt,
              AudioRules.kt, AudioAdpcmCodec.kt (IMA ADPCM packet kind 7 + validation), ...
              FileSessionEvent.kt, FileTransferRules.kt, Signaling.kt, UdpReflection.kt, UuidWire.kt
  session/    Handshake.kt (ControllerHandshake, HandshakeErrors), HostHandshake.kt,
              ControllerSession.kt, HostSession.kt (HostStreamConfig/HostInputSink), SecureSession.kt
  transfer/   FileTransfer.kt (models, sources, targets, FileTransferCopy, FileTransferHash,
              ResumeKeyCache), FileTransferEngine.kt
  recording/  SessionRecording.kt (.drishtirec writer/reader, limits, corruption checks)
  transport/  Transport.kt (+ P2PRelayEndpoint, FailoverAwareTransport), TcpTransport.kt (12 s timeout,
              cancellable connect, happy-eyeballs IPv6/IPv4 race), RelaySession.kt / RelayHost.kt (optional
              HTTP proxy), ProxyRules.kt, LanDiscovery.kt, UdpTransport.kt (reliable DRU1 over IPv4/IPv6),
              FailoverTransport.kt (DRF1 replay/dedup P2P->relay failover), P2PNegotiator.kt
              (drishti-p2p: v3 failover offer / DRP2 multi-socket + legacy DRP1 + ReplayTransport/PumpedRelayTransport),
              HostTcpServer.kt, LanDiscoveryAnnouncer.kt, RelayHost.kt (host /ws/host + session transport)
core/src/test/kotlin/dev/drishti/core/    JVM unit tests ported from the Windows test suite
docs/         PLAN.md, WINDOWS-PARITY.md, ARCHITECTURE.md, PROTOCOL.md, UPDATES.md, PRIVACY.md, CONTRIBUTING.md
.github/workflows/  ci.yml (push/PR), release.yml (tags v*, workflow_dispatch)
```

## 6. Protocol cheat sheet (details in `docs/PROTOCOL.md`)

- Source of truth: Windows repo `docs/PROTOCOL.md` and `src/DrishtiRemote.Core/`. If this repo's
  notes disagree, the Windows code wins - and fix the notes.
- Handshake text frames (JSON, camelCase, nulls omitted):
  - C->H `{"t":"hello","v":1,"auth":"code"|"password","name":"...","viewOnly":false}`
  - H->C `{"t":"challenge","salt":"<b64 16B>","b":"<b64 256B>"}` or `{"t":"error","code":"...","message":"..."}`
  - C->H `{"t":"proof","a":"<b64 256B>","m1":"<b64 32B>"}`
  - H->C `{"t":"ok","m2":"<b64 32B>"}` then AES-GCM packets.
- SRP-6a: RFC 3526 group 14, g=2, SHA-256, identity `drishti`, PAD to 256 bytes; keys via
  HKDF-SHA256 (salt = 32 zero bytes), info `drishti/c2h/v1` and `drishti/h2c/v1`.
- Secure channel: AES-256-GCM, no AAD, nonce = 4 zero bytes || 8-byte big-endian counter, tag
  appended (16 bytes). Counters start at 0 per direction and must stay in lock-step.
- Packet plaintext: `[kind:1][payload]`: 1 video (29-byte LE header + JPEG), 2 control JSON,
  3 clipboard UTF-8, 4 file chunk (16-byte GUID + int64 LE offset + 1..65536 bytes),
  5 clipboard PNG image (8-byte PNG signature, <= 12 MiB), 6 host-to-controller audio PCM
  (48 kHz 16-bit stereo LE, non-empty frame-aligned <= 16 KiB; invalid/unknown packets skipped).
- Local session recording (not a wire protocol): `.drishtirec` = magic `DRIREC01`, metadata record 0
  (int32 LE JSON length + camelCase JSON `{format:1,appVersion,hostName,startedUtc}`), frame records 1
  (int64 LE timestampMs + int32 LE width/height/length + JPEG), footer record 2 (int64 LE endedUtcMs,
  durationMs, int32 LE frameCount). `.part` staging + atomic rename, 500k frames / 4 GiB limits, reader
  validates magic/metadata/monotonic timestamps/footer/no trailing bytes. Android viewer writes JPEG
  video frames only, allowed in view-only, auto-saves on session close/dispose.
- Chat: `chat {chatText}` controls in either direction, allowed in view-only; `ChatRules.normalize`
  (CRLF/CR -> LF, strip control chars except tab/newline, trim, reject blank, max 2000 chars);
  transcript max 200 lines in memory only, never persisted/logged.
- Resumable files: `file_start`/`host_file_start` carry optional `resumeKey` (lowercase SHA-256
  hex); receivers reply `file_accept`/`host_file_accept` with `resumeOffset`; Android stages
  partials in `filesDir/transfer-partials/<key>.part`, core local targets in
  `.drishti-partials/<key>.part`, final unique name allocated at commit, 14-day pruning, cancel/
  teardown preserves non-empty partials, protocol/write errors delete. Clipboard file batches add
  `clipboardGroup` (GUID) + `clipboardLast` and are implemented on controller and Android host
  (both directions; ≤8 files, ≤16 MiB each, ≤32 MiB total).
- Clipboard images: packet kind 5 PNG <= 12 MiB; `ClipboardRules` signatures (`t:`/`i:`/`f:` +
  SHA-256) drive echo suppression in the app's clipboard listener.
- Audio: packet kind 6 PCM only when `session_info.supportsAudio`; `AudioRules` (48 kHz, 2ch,
  16-bit LE, 20 ms = 3840 bytes, max 16 KiB, volume 0..100 default 80). Core receives
  `audioChunks` only when advertised; Android host encodes `sendAudio(pcm)` only when its
  `audioSupported` flag is true (opt-in playback capture active) and ignores invalid chunks. App
  plays lazily at volume 80, Mute/Unmute drops chunks or restores 80, start failure notices once
  ("Audio playback is unavailable on this PC."), stops on session close/dispose. Allowed in
  view-only; never recorded/logged.
- **GUID byte order is .NET's**: `Guid.TryWriteBytes` writes Data1/Data2/Data3 little-endian, then
  Data4 as-is. This applies to relay binary session IDs and file-chunk transfer IDs. Use
  `UuidWire` in `core/protocol`; never `ByteBuffer.putLong(uuid.mostSignificantBits)`.
- Relay: controller connects `ws(s)://<relay>/ws/control`, sends `connect {targetId, requestId,
  controllerName, supportsP2P?}`, awaits `session_created {sessionId (32 hex), hostName, p2p?,
  udpPort?}`. Text frames go as `{"type":"relay","sessionId":"<32hex>","data":"<b64 of text>"}`;
  binary frames as `[16-byte .NET GUID][sealed packet]`. Close with `close_session`.
- Direct P2P (relay upgrade before SRP): when `p2p:true` + valid `udpPort` and P2P is enabled,
  relay text frames prefixed `drishti-p2p:` carry JSON `{type: offer|commit|abort, version, nonce
  (32 hex), candidates (<=8 ip:port or [ipv6]:port), socket, peerSocket}`; `DRR1`(20B) reflection
  receives `DRA1`(26B, IPv4) or `DRA6`(38B, IPv6); `DRP2` 15-byte `P`/`A` probes carry socket ids
  across up to 4 sockets (2 per family), with legacy 13-byte `DRP1` fallback for version 1 peers;
  token = `SHA-256("drishti/p2p/v1" || hostNonce || controllerNonce)[0..8]`; reliable UDP uses
  `DRU1` datagrams <=1200B (16B header, 28B data header, 36B ACK with 128-bit SACK), 128-fragment
  window, 180ms->1s RTO, keepalive/idle timeout. Upgraded sessions use `TransportKind.DirectUdp`;
  failure replays early frames and stays on relay.
- Direct TCP: `[kind:1][len:4 BE][payload]`, kind 1 = text, 2 = binary, max frame 16 MiB.
- LAN discovery: UDP 47825, JSON `{"magic":"DRISHTI_DISCOVERY_V1","deviceId","name","platform","directPort","version"}`;
  multicast 239.255.47.82 + broadcast; announced every 2 s, expire after 12 s.

## 7. Current state

- **Milestone 0 (foundation) complete and verified.**
  - Green CI on `main`: run `50728288566` (commit `24aa3e8`) - `:core:test` (70 tests),
    `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`, debug APK artifact.
  - Release workflow verified with `workflow_dispatch` (run `50728523773`) and by publishing the
    first preview: tag `v0.1.0-preview.1` (run `50728924607`) produced a signed prerelease with
    `DrishtiRemote-android-0.1.0-preview.1.apk` + `.sha256`; `apksigner` cert SHA-256
    `AF:80:0C:D9:...:F7:83:26`. A second prerelease `v0.1.0-preview.2` was published 2026-12-27
    from `2994f87` (release run `52040910175`, versionCode 10002) with today's Android host/P2P/
    controller polish; it updates preview.1 in place (same release key). After a user-reported
    package conflict on Android 16, CI debug artifacts moved from ephemeral runner debug keys and
    `versionCode=1` to the persistent `ANDROID_DEBUG_KEYSTORE_*` secrets, `versionName
    0.1.0-dev.<run>`, and `versionCode = 100000 + run number` (commit `1449298`, CI run
    `52040431281` green; old pre-2026-12-27 debug APKs require one-time uninstall).
  - Release keystore backup + credentials live outside git in an offline owner backup folder
    (never inside the repo); GitHub repo secrets
    `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` (`drishti-release`),
    `ANDROID_KEY_PASSWORD` are set.
  - `:core` has crypto, protocol codecs, controller handshake, `SecureSession`, TCP/relay
    transports, LAN discovery listener, `ControllerSession` (hello/session_info, packet flows,
    2 s ping/pong latency probe, graceful disconnect) and JVM tests.
- **Milestone 1 (connect and view) implementation complete.**
  - Green CI on `main`: run `51225911775` (commit `7cb7a31`) - `:core:test`,
    `:app:assembleDebug`, `:app:testDebugUnitTest` (30 app tests), `:app:lintDebug`, debug APK.
  - Step 1 done: `ControllerSession` in core (CI run `50735747236`, commit `2efc07f`);
    `d0bcdc1` added `ControllerConnectStage`/`onStage` progress reporting during handshake.
  - Step 2 done: `app/data` DataStore `SettingsStore` + models, `SettingsViewModel`, persisted
    theme/dynamic color/name, 12 app tests (CI run `51222499107`, commit `395915d`).
  - Step 3 done: `ConnectRules`/`ConnectErrors` (direct/LAN address parser, 9-digit ID, relay URL,
    secret validation, friendly error mapping), `SessionViewModel` (owns the active
    `ControllerSession`, connect phases, history recording, disconnect/reconnect, stream preset
    and display helpers), full ConnectScreen with Relay/Direct/LAN forms, auth selector, view-only
    switch, saved PCs (favorite/remove/use) and recent sessions. Commit `a975f91`.
  - Step 4 done: `network/LanDiscovery` wraps core `LanDiscoveryListener` with a
    lifecycle-controlled `WifiManager.MulticastLock`; LAN route lists discovered PCs. Commit
    `862d32b`.
  - Step 5 done: `viewer/StreamStats` rolling FPS/kbps stats + tests; `SessionViewModel` decodes
    JPEG frames off the main thread with a conflated channel, polls latency, and exposes frame,
    stats, and selected display flows; `ViewerScreen` does immersive fullscreen, keep-screen-on,
    aspect-fit video, stats overlay, connection-lost overlay with reconnect/disconnect. Commits
    `911a250`, `1efba43`, `91d589c`.
  - Step 6 done: stream presets (`set_stream`, persisted to `SettingsStore.stream`) applied on
    connect and from the viewer controls panel; display picker sends `select_display`; view-only
    badge and negotiated capability flags honored. Commit `22a9375`.
  - Step 7 done: `SessionFormat` duration/bytes helpers + tests; SessionsScreen lists history from
    `SettingsStore` with outcome, route, duration, frames/bytes, target, and clear-history dialog.
    Commit `7cb7a31`.
  - Manual QA on a real phone + Windows host (LAN, direct, relay, view-only) is still pending
    before tagging a preview release.
- **Milestone 2 (control and input) implementation complete.**
  - Green CI on `main`: run `51236967830` (commit `8f081b8`) - `:core:test`,
    `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`, debug APK.
  - Step 1 done: `core/input/VirtualKeys.kt` (`RemoteKey` enum, Windows VK codes, extended and
    text/modifier flags) and `InputControls.kt` (`mouseMove`, `mouseButton`, `mouseWheel`, `key`,
    `text`, `textChunks` with clamping and surrogate-safe chunking) + tests. Commit `5e6e914`.
  - Step 2 done: `ui/input/TouchInputMath.kt` (aspect-fit mapping, `VirtualCursor`,
    `ScrollAccumulator`, `ZoomAccumulator`) + tests; `TouchSurface` implements direct touch
    (tap, long-press right click, drag, two-finger scroll/pinch -> Ctrl+wheel) and trackpad mode
    (relative cursor, tap/double-tap drag, two-finger scroll); `SessionViewModel` queues input in
    order off the main thread and drops input in view-only/non-connected sessions. Commit
    `9131c98` (compile fixes in `8b46e17`, `c0289fb`, test fix `8f081b8`).
  - Step 3 done: `AndroidKeyMap` maps hardware keys to `RemoteKey`; `KeyboardInput` converts IME
    text edits to `text`/Backspace/Enter messages (chunked, non-Latin safe); `KeyboardPanel` has
    an IME text field, sticky Ctrl/Alt/Shift/Win chips, navigation and F1-F12 rows; viewer
    intercepts hardware key events via `onPreviewKeyEvent`. Commit `f14c7d4`.
  - Step 4 done: opt-in `AppSettings.clipboardAutoSync` persisted in DataStore; `SessionViewModel`
    exposes remote clipboard state/events, `requestClipboard()` and `setClipboard()` gated by
    view-only/supportsClipboard; viewer clipboard panel has Get from PC, Copy to phone, Send phone
    clipboard, auto-sync switch, and Android clipboard listener/writer with echo suppression.
    Commit `78f25bf`.
  - Manual QA on a real phone + Windows host for touch/trackpad, shortcuts, IME scripts and
    clipboard is still pending before tagging a preview release.
- **Milestone 3 (file transfer) implementation complete.**
  - Green CI on `main`: run `51251602150` (commit `364503e`) - `:core:test`,
    `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`, debug APK.
  - Step 1 done: `FileSessionEvent` + ordered `ControllerSession.fileEvents`/`sendFileChunk`;
    `core/transfer/FileTransfer.kt` models/sources/targets and `LocalFileReceiveTargets`;
    `FileTransferEngine` sequential 64 KiB send/receive, 2 GiB limit, one transfer per direction,
    offset/size validation, host offer accept/decline/expiry, response timeouts, cancel and partial
    cleanup, progress flows/events; JVM tests in `FileTransferEngineTests.kt`. Commit `e03cd04`;
    fixes `075f576`, `948783d`, `a6a1ff2`; green run `51251185923`.
  - Steps 2 and 3 done: app `transfer/` (`ContentUriFileSource`, `AndroidReceiveTargets` using
    MediaStore pending entries on API 29+ and direct `Downloads/DrishtiRemote` with
    `WRITE_EXTERNAL_STORAGE` maxSdk 28 + runtime request on API 26-28, `TransferFileNames` + tests,
    `TransferNotifications` + cancel receiver); `SessionViewModel` owns the per-session engine, SAF
    send queue, pending offer, active transfer state, messages and cleanup; viewer has a Files
    section (send multiple files), incoming offer Accept/Decline dialog, active-transfer progress
    card with Cancel, notification permission request; view-only and non-capable sessions block
    transfers. Commit `364503e`.
  - Manual QA on a real phone + Windows host for small/large round-trips, cancel leaving no
    partial files, and view-only blocking is still pending before tagging a preview release.
- **Milestone 3.5 (Windows parity sync, 2026-12-24) complete; remaining work/QA tracked in `docs/WINDOWS-PARITY.md`.**
  - Chat done: `579feaa` core (run `51557999204`), `a8ace0f` app (run `51559389931`).
  - Address book done: `d22a4e3` + test fix `45ef492` (run `51562533295`).
  - Resumable file transfers done: `853788a` core+app (run `51567030392`); cleanup fix in `5788e76`.
  - Clipboard PNG images done: core `579feaa`; app + `5788e76` in `a2ce60e` (run `51571566939`).
  - Clipboard copied-file batches done: core `820be98` + parameter-order fix `459f895`, app
    `cfb0234` + fix `9c3ee4e` (green run `51725695516` at `7446279`); URI-list
    clipboard read/write, engine group send/auto-accept
    and limits, serialized send queue, MediaStore/FileProvider receive locations, auto-sync
    files -> image -> text with signature echo suppression, "Copy files to phone", view-only
    blocking, JVM engine tests.
  - Connection quality labels + copyable diagnostics done: `459063f` (run `51723414968`); stats
    pill quality thresholds and plain-text `SessionDiagnostics` copy without host echo.
  - Rotating privacy-safe logs + SAF export done: `93ea1d2` + fix `1c703fc` (run `51724211965`);
    `filesDir/logs` 5 x 512 KB, Settings "Diagnostics & logs" export card, privacy-reviewed entries.
  - Known limitations/bugs are listed in `docs/WINDOWS-PARITY.md` (resumable final copy no
    progress/double I/O, resume hashing delay, clipboard URI paste caveats, saved-device ids include
    relay URL, top-bar crowding, untested Android framework paths).
  - Manual QA for Milestones 2, 3 and 3.5 on a real phone + Windows host is still pending.
- **Milestone 4 (auto-update from GitHub Releases) implementation complete.**
  - Green CI on `main`: run `51722656533` (commit `9bd4c57`) - `:core:test`,
    `:app:assembleDebug`, `:app:testDebugUnitTest`, `:app:lintDebug`, debug APK.
  - Rules/selection: `7fab65f` (`UpdateVersion`, `UpdateRules`, `GitHubReleaseParser`,
    `UpdateModels`, tests; `UpdatePreferences.autoUpdateEnabled` default `false`).
  - Runtime: `1bf42d1` (`GitHubUpdateService`, `UpdateApkDownloader`, `UpdateApkVerifier`,
    `UpdateStagingStore`, `UpdateInstaller` + `UpdateInstallReceiver`, `UpdateNotifications`,
    `UpdateScheduler`, `UpdateCheckWorker`/`UpdateDownloadWorker`, `UpdateGateway`), receiver fix
    `fa3abdc`.
  - UI/wiring: `0e08b3f` (`SettingsViewModel` updates state/actions + fake-gateway tests,
    Settings Updates card, `MainActivity` gateway/cache cleanup/scheduler sync, notification ->
    Settings routing in `DrishtiRoot`); test fixes `9bd4c57` (run `51722656533` green).
  - Mirrors Windows `7f186a3` (commits `aefdfab`, `e0329ac`, `497d0e3`, `bda3c12`). No protocol
    changes. Manual QA on a real tagged release (including install over older signed release and
    debug-key rejection) is still pending.
- **Milestone 5 (release hardening) implementation complete; manual QA + `v0.1.0` tag pending.**
  - R8/minify + resource shrinking enabled for release (`3476b92`, run `51859629214` green):
    `app/proguard-rules.pro` keeps kotlinx.serialization models/serializers, app/core enum names,
    WorkManager workers and OkHttp optional TLS provider warnings; CI assembles the unsigned
    release APK on every push.
  - Accessibility pass and tablet/foldable layouts (`0b5c7ee`, run `51860320330` green):
    heading semantics, shared 48 dp `ToggleRow` (single TalkBack toggle control), unique
    per-device/transfer action labels, field labels, 48 dp stats pill with "Copy diagnostics"
    action, touch-surface input-mode description, live-region status text, scrollable chip rows;
    nav rail >= 600 dp, destination content capped at 840 dp and centered, viewer panels capped
    at 640/720 dp, compact two-row top bar below 480 dp with ellipsized host labels.
  - Home screen copy refreshed (`7907955`, run `51860875049` green).
  - Privacy review documented in `docs/PRIVACY.md` (storage/network/logging/permissions/deps
    audited; no secrets, clipboard, chat, screen or file content logged or persisted; no
    analytics; `allowBackup=false`).
  - Manual QA matrix updated in `docs/WINDOWS-PARITY.md` (includes TalkBack, tablet/large font,
    and R8 release smoke). Baseline profile optional/skipped until a device/emulator is available.
- **Milestone 6 (local session recording + in-app playback, Windows `2b59a51` / `81a9b00`) implementation complete; manual QA pending.**
  - Core recording format: `856a6f5` (`SessionRecording.kt` + `SessionRecordingTests.kt`, green run
    `51864458524`): `SessionRecorder` (`.part` staging, atomic rename, unique
    `session-YYYYMMDD-HHMMSS.drishtirec` naming, 500k frames / 4 GiB limits, 2 s or >=512 KiB
    flush, invalid frame rejection without failing, idempotent dispose) and `SessionRecordingFile`
    (strict validation/corruption messages matching Windows, frame reads, summaries).
  - App recording/playback: `4af828a`, `52408a4`, `a9d3f7e`, `6e94cec`, `1ade919`, `76e6f58` (green run
    `51866166905`): `SessionRecordingManager` wired into `SessionViewModel` (Record/Stop recording
    top-bar button including view-only, REC mm:ss chip, Windows-matching notices/logs, writes
    received JPEG frames only on the collector thread, stops on limit/failure, auto-saves on
    session close and `onCleared`); recordings saved under app-specific external
    `Android/data/dev.drishti.remote/files/Movies/DrishtiRemote/Recordings` (fallback
    `filesDir/recordings`, no storage permission). Settings "Recordings" card lists the newest 50
    valid files (Refresh, Play, Share via FileProvider; folder path shown). Full-screen Compose
    player (`RecordingPlayerDialog` + `RecordingPlayback` + `RecordingPlayerController`) mirrors
    Windows timing: 50 ms ticker clamped 0..1000 ms, Play/Pause/restart at end, clamped seek,
    binary-search frame index, coalesced background JPEG decode. App tests cover playback, listing,
    manager start/stop/failure/no-frames/dispose, and Settings recordings refresh/open errors.
  - Parity deviations: Android shows the folder path and shares files via FileProvider instead of
    an "Open recordings folder" file-manager action (scoped storage); playback is an in-app dialog
    not a separate window; recordings are app-specific files removed on uninstall. Not logged or
    sent over the wire; files are unencrypted video-only (see `docs/PRIVACY.md`).
  - Manual QA on a real phone + Windows host for recording (including view-only, limit/stop,
    in-app playback/seek, Share, corrupt/missing file) is still pending.
- **Milestone 7 (host-to-controller system audio playback, Windows `fa63138` / `490fa2f`) implementation complete; manual QA pending.**
  - Core: `f463b80` (`AudioRules.kt`, packet kind 6 `PacketKind.Audio`/`SessionPacket.Audio` +
    decode validation + `SessionPacketCodec.encodeAudio`, `ControlMessage.supportsAudio`,
    `ControllerSessionInfo.supportsAudio` default false and not blocked by view-only,
    `ControllerSession.audioChunks` drop-oldest flow emitted only when advertised) + JVM tests
    (rules, codec valid/invalid, control camelCase/case-insensitive, flow delivered in view-only,
    ignored when unadvertised).
  - App: `747587d`, test fix `ae981d6` (green run `51885003778`): `app/audio/` with
    `AudioPlayback`, `AndroidAudioPlayback` (AudioTrack 48 kHz/16-bit/stereo, 500 ms buffer,
    USAGE_MEDIA/MUSIC, volume clamp 0..100, `WRITE_NON_BLOCKING`, best-effort errors),
    `SessionAudioController` (lazy start at volume 80, mute drops chunks and sets 0, unmute
    restores 80, one-time unavailable notice, stop on session close/dispose, `AudioUiState`
    Mute/Unmute labels + content descriptions), wired into `SessionViewModel` (constructor seam
    `audioPlayback: AudioPlayback? = null`, collector in `startWatch`, close/clear hooks) and
    `ViewerScreen` (top-bar Mute/Unmute button only when host supports audio, allowed in
    view-only, Toast notices). App JVM tests in `SessionAudioControllerTests` with fake playback.
  - Parity deviations: Android shows one Mute/Unmute toggle (no separate volume slider, matching
    Windows volume 0/80); playback is through `AudioTrack` USAGE_MEDIA (respects phone media
    volume/audio focus routing as provided by the OS); no audio-focus ducking/pause handling yet.
    No microphone permission, no audio persistence or logs.
  - Manual QA on a real phone + Windows host for audio (host opt-in off/on, audible playback,
    Mute/Unmute, view-only, reconnect/close stops audio, unavailable notice on emulator/no-audio
    device, no audio in recordings) is still pending.
- **Milestone 8 (controller release readiness / polish) implementation complete; manual QA + tag pending.**
  - Recordings delete (`acd6970`): Settings Recordings rows have **Delete** with confirmation
    dialog, `SettingsViewModel.deleteRecording` validates canonical path inside the recordings
    folder, deletes off-main, logs generic metadata only, reloads, and reports "Recording deleted."
    / "Could not delete the recording."; tests cover delete, outside-path rejection and missing file.
  - Stable saved-device ids (`1216435`): `ConnectRules.savedDeviceId` keys relay rows as
    `relay:<deviceId>` (no relay URL) and direct/LAN as `direct:<host>:<port>`;
    `normalizeSavedDevices` migrates legacy ids and merges duplicates (newest connection route,
    favorite OR, non-blank name/group/relay URL); tests cover legacy merge and relay-URL edit.
  - Large-file preparing notice (`1cbb45c`): single sends >= 8 MiB emit "Preparing <name>..."
    before hashing/computeResumeKey; final-copy progress/cancellation was completed in Milestone 10
    and resume-hash progress/cancel/cache in Milestone 11.
  - Docs: README status/features refreshed from Milestone 0 to current controller;
    `docs/PLAN.md` adds Milestone 8 and defers P2P to after release; `docs/WINDOWS-PARITY.md`
    records Windows `42ed555` as sync point, P2P deferred (Android omits `supportsP2P`, relay
    fallback works), updated known limitations/QA checklist.
  - Green CI run `51907231047` on `1cbb45c` (core tests, debug APK, app unit tests, lint, unsigned
    release R8 check).
- **Milestone 9 (Direct P2P UDP hole punching parity, Windows `80d9fd5` / `fd403d9` / `86ccdf2` / docs `42ed555`) implementation complete; manual QA pending.**
  - Core transport (`c52dc36`, green run `51910791768`): `UdpReflection` (`DRR1`/`DRA1`, IPv4 /
    IPv4-mapped normalization), `UdpTransport` (`DRU1` reliable ordered UDP: 1200B datagrams, 16B
    header, fragmentation, 128-fragment window, cumulative + 128-bit SACK ACKs, retransmit backoff
    180ms->1s, strict message ordering, 32 MiB cap, keepalive/idle timeout, `bye`),
    `P2PNegotiator` (`drishti-p2p:` offer/commit/abort, candidate exchange, SHA-256 token,
    13-byte `DRP1` probes, 35ms commit grace / 600ms abort confirm, `ReplayTransport` fallback)
    and `SignalMessage` fields `supportsP2P`/`p2p`/`udpPort`; `TransportKind.DirectUdp` added.
    JVM tests: `UdpReflectionTests` (6), `UdpTransportTests` (11), `P2PNegotiatorTests` (3).
  - Controller session integration (`38996c8`, green run `51912519904`): `RelaySession.open`
    advertises `supportsP2P` and exposes `p2p`/`udpPort`/relay host via public
    `P2PRelayEndpoint`; `ControllerSession.connect(enableP2P = true, p2pTimeoutMs = 3000)`
    upgrades capability-advertising relays with `P2PNegotiator.tryUpgradeAsync` before SRP, closes
    the relay on upgrade, preserves early frames on fallback, and closes the active transport on
    failure/cancel. `P2PSessionTests` cover loopback upgrade + full handshake/ping over DirectUdp
    and relay fallback when the server does not advertise P2P or P2P is disabled.
  - App labels/history (`879668d`, green run `51912977713`): `SessionUiState.Connected/Closed`
    carry `transportKind`; connected header/ended overlay show `Direct P2P`, diagnostics report
    "Direct P2P connection"; `SessionRecord.p2p` persists upgraded sessions and
    `SessionFormat.routeLabel` makes Sessions history show **Direct P2P** while keeping relay
    reconnect target/URL. App test added in `SessionFormatTests`.
  - Docs: README, `docs/PLAN.md` (Milestone 9), `docs/PROTOCOL.md` (P2P wire notes),
    `docs/ARCHITECTURE.md` (transports/lifecycle/security), `docs/WINDOWS-PARITY.md` (matrix,
    implementation notes, limitation #10, QA checklist), AGENTS.md.
  - Remaining: manual on-device QA across real NATs (success + UDP-blocked fallback + legacy relay
    without `udpPort` + Windows host P2P toggle off). Mid-session relay fallback and HTTP proxy
    are not implemented; IPv6 and multi-port candidates landed in Milestone 26.
- **Milestone 10 (resumable final-copy progress and cancellation) implementation complete; manual QA pending.**
  - Core (`33e2046`, green run `51916523519`): `FileTransferProgress.finalizing`; new
    `FileTransferTarget.commitWithProgress(onProgress, isCanceled)` defaulting to `commit()`; new
    `FileTransferCopy.copy` (64 KiB chunks, bounded progress ~1% steps min 64 KiB + start/end,
    cancellation between chunks) and `FileTransferCanceledException`; `FileTransferEngine` marks
    `receiveState` volatile, `cancelReceive` flags the active receive immediately, and
    `handleHostFileComplete` reports finalizing progress/active-transfer state, handles user
    cancellation by preserving resumable partials, aborting the destination, emitting `Canceled`
    and sending `host_file_error` ("The file transfer was canceled."), and lets engine close flow
    through `cleanupOnClose`. Tests: new `FileTransferCopyTests` (4) and
    `FileTransferEngineTests.receiveResumableFinalizeReportsFinishingProgress` +
    `cancelDuringResumableFinalizePreservesPartialAndEmitsCanceled`.
  - App (`9129751`, green run `51916989154`): `AndroidReceiveTargets.ResumableAndroidTarget`
    overrides `commitWithProgress` to stream the app-private partial into the MediaStore pending
    download (API 29+) or legacy Downloads file via `FileTransferCopy`, reports progress, checks
    cancellation between chunks, aborts incomplete final destinations on cancel/error while
    keeping the partial until final commit; `ViewerScreen` progress card shows "Finishing" and a
    "Cancel finishing <file>" semantic description; `TransferNotifications` titles finalizing
    receives "Finishing download". Cancel from the viewer card or notification works mid-copy.
  - Residual: final copy still temporarily duplicates disk space (app-private partial + final
    destination) and does not stage directly in MediaStore pending entries; very large copies may
    still exceed the Windows host 30 s `host_file_done` wait. Manual QA pending on a real phone.
  - Docs: README, `docs/PLAN.md` (Milestone 10), `docs/ARCHITECTURE.md`,
    `docs/WINDOWS-PARITY.md` (matrix, limitation #1 rewrite, Milestone 10 bullets, QA checklist),
    AGENTS.md.
- **Milestone 11 (per-byte resume-hash progress and cache) implementation complete; manual QA pending.**
  - Core (`bd9b31e`, fix `cfb9589`, green run `51923546388`): `FileTransferProgress.preparing`;
    `FileTransferHash.computeResumeKey(input, totalBytes, onProgress, isCanceled)` hashes in
    64 KiB chunks with bounded progress (~1% steps, min 64 KiB, start/end), cancellation between
    chunks and identical SHA-256 output (`FileTransferRules.hexLower` made internal);
    `ResumeKeyCache` thread-safe 32-entry in-memory LRU keyed by id + size + positive
    last-modified timestamp (validates/normalizes keys, ignores untimestamped entries, memory
    only); `FileTransferSource.computeResumeKeyWithProgress` new overridable default (existing
    `computeResumeKey()` delegates); `FileTransferEngine.executeSend` reports preparing progress
    (`Progress` events + activeTransfers) before `file_start`, `cancelSend` sets an immediate
    flag in addition to cancelling the job, and cancel during hashing returns a canceled outcome
    without sending `file_start`/`file_cancel`. Tests: `FileTransferHashTests` (3),
    `ResumeKeyCacheTests` (2), plus `FileTransferEngineTests` preparing-progress and
    cancel-during-preparing tests.
  - App (`f45c3bb`, green run `51923963437`): `ContentUriFileSource.computeResumeKeyWithProgress`
    uses a process-wide `ResumeKeyCache`, queries last-modified via
    `DocumentsContract.Document.COLUMN_LAST_MODIFIED` with `MediaStore.MediaColumns.DATE_MODIFIED`
    fallback, serves cache hits with start/end progress without reopening, caches new keys on
    completion, and rehashes when size/timestamp changes or is unavailable; viewer card verb
    "Preparing" with "Cancel preparing <file>" semantics; notification title "Preparing to send".
    Existing >= 8 MiB "Preparing <name>..." toast kept.
  - Residual: hashing still reads the source once before the first offer (now with progress and
    cancel); cache requires a positive last-modified timestamp, is memory-only for the process
    and keyed by URI + size + timestamp. Manual QA pending on a real phone.
  - Docs: README, `docs/PLAN.md` (Milestone 11), `docs/ARCHITECTURE.md`, `docs/PRIVACY.md`
    (memory-only resume-key cache row), `docs/WINDOWS-PARITY.md` (matrix, limitation #2 rewrite,
    Milestone 11 bullet, QA checklist), AGENTS.md.
- **Milestone 12 (audio focus handling) implementation complete; manual QA pending.**
  - App (`f165d82`, green run `51927870552`): new `AudioFocusChange` (`Gain`, `Loss`,
    `LossTransient`, `LossTransientCanDuck`), `AudioFocusManager`, `NoOpAudioFocusManager`, and
    `AndroidAudioFocusManager` (API 26 `AudioFocusRequest` with `AUDIOFOCUS_GAIN`,
    `USAGE_MEDIA`/`CONTENT_TYPE_MUSIC`, `setWillPauseWhenDucked(false)`,
    `setAcceptsDelayedFocusGain(false)`, main-looper callback handler, safe
    `abandonAudioFocusRequest`). `SessionAudioController` requests focus before starting playback,
    drops chunks without hammering AudioManager when focus is denied (retries on unmute/new
    session), abandons focus on mute/start failure/session close/dispose, ducks to
    `DUCK_VOLUME = 16` (20% of default) on can-duck loss and restores on gain, stops playback and
    pauses chunks on transient loss then restarts on gain, and pauses/abandons focus on permanent
    loss until the user toggles Mute -> Unmute or reconnects. `SessionViewModel` wires
    `AndroidAudioFocusManager` in production with an optional injectable `audioFocus` parameter
    (no-op when a fake playback is injected). Four new `SessionAudioControllerTests` cover focus
    request/duck/gain, transient pause/resume with AudioTrack restart, mute/unmute focus
    request/abandon, permanent loss requiring unmute, and denial without request hammering.
  - Limits: permanent loss requires user Mute -> Unmute or reconnect; no delayed focus gain; no
    volume slider beyond 0/80 plus duck 16; `AndroidAudioFocusManager` callbacks need on-device
    QA. Docs updated: README, `docs/PLAN.md` (Milestone 12), `docs/ARCHITECTURE.md`,
    `docs/PRIVACY.md`, `docs/WINDOWS-PARITY.md` (matrix, audio limitations, bullet, QA checklist),
    AGENTS.md.
- **Milestone 13 (Android host MVP) implementation complete; manual QA pending.**
  - Core (`29230e7`, fixes `88bc25d`/`8a77a6b`/`ed248ec`, green CI run `52030103689` on
    `9cfe010`): `HostHandshake` (host SRP-6a over one-time code; rejects password with
    `unattended_disabled`; consent callback + timeout; encrypted `accepted`/`rejected`;
    view-only negotiation); `HostSession` (controller hello -> `session_info` with platform
    android/display(s)/capabilities false; ping/pong, `set_stream` -> `HostStreamConfig`,
    `select_display`, mouse/wheel/key/text input via `HostInputSink` blocked in view-only, chat
    callback, `file_start` -> `file_error`, video frame sender, disconnect/abort);
    `HostTcpServer`, `LanDiscoveryAnnouncer`, `RelayHostConnection` + `RelayHostSessionTransport`
    (`/ws/host` register/incoming/relay text+binary/close_session). Tests:
    `HostIntegrationTests` (4: full direct TCP + real ControllerSession handshake/video/ping/
    input/chat/set_stream/file error/disconnect; view-only blocking; wrong code + decline;
    password rejection) and `HostTransportTests` (4: host URL/session hex, announcer packet,
    UDP loopback discovery). Local builds on CI only (no local JDK).
  - App (`9a514c2`, fix `9cfe010`, green run `52030103689`): `host/` package with
    `HostScreenCapture` (MediaProjection foreground capture, 1280 px cap, JPEG quality/FPS/scale/
    paused, cleanup), `HostAccessibilityService` + XML (gestures/global actions/best-effort text)
    and `AndroidHostInput` (left drag swipes, right long press, wheel swipes, Back/Home/Recents,
    text), `HostEngine` (direct TCP + LAN announcer + MulticastLock, relay reconnect loop,
    rotating 5-min OTP also rotated after approval, 60 s consent via `HostRuntime`, session map,
    frame broadcast, generic logs), `AndroidHostService` (foreground `mediaProjection`
    notification with Stop receiver, state updates), `HostRuntime`/`HostScreen` Host tab
    (device ID, code + countdown, direct/relay status, local addresses, accessibility status/
    settings, active sessions, stop, host settings name/port/optional relay URL), global Allow/
    Deny dialog in `DrishtiRoot`, DataStore host fields (`hostDeviceId`/`hostName`/`hostRelayUrl`/
    `hostPort`), `HostRules` + `HostRulesTests` (3), manifest permissions/services
    (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, mediaProjection service,
    accessibility service `BIND_ACCESSIBILITY_SERVICE`). Host advertises clipboard/file/audio
    false, no P2P, one-time code only; limitations in `docs/WINDOWS-PARITY.md` #11.
  - Docs: README, `docs/PLAN.md` (Milestone 13), `docs/PROTOCOL.md` (Android host notes),
    `docs/ARCHITECTURE.md` (host flow/package), `docs/PRIVACY.md` (host capture/accessibility/
    settings rows + permissions), `docs/WINDOWS-PARITY.md` (matrix, limitation #11, QA
    checklist), AGENTS.md.
- **Cross-network polish (in progress, 2026-12-27):** core `OneTimeCode.formatInput` (`4b7fa83`)
  and app code-entry auto-hyphen (`ed26642`; `ConnectRulesTests`); cursor fix (`e785a33`:
  security field uses `TextFieldValue` and forces the selection to the end after formatting so
  fast typing does not insert characters before the inserted hyphen; CI green run
  `52086572034`); keep-awake (`8599449`: `KeepAwakeRules`, `FLAG_KEEP_SCREEN_ON` while viewer
  `Connected` or host `isRunning` in `DrishtiRoot`, `WAKE_LOCK` permission, non-ref-counted
  `PARTIAL_WAKE_LOCK` in `AndroidHostService` released on stop/failure; `KeepAwakeRulesTests`);
  test import fixes (`6b82100`, `6db13da`), docs (`1386309`), viewer status bar fix (`826a6a6`:
  `ViewerImmersive` shows the status bar with light icons over the black viewer background,
  hides only the navigation bar, keeps `FLAG_KEEP_SCREEN_ON`, and restores the previous status
  bar appearance on dispose; docs `597ba64`). Android 9 manual QA (2026-12-27, same LAN):
  controller -> Windows host direct with lowercase no-hyphen code auto-formatted and connected;
  `KEEP_SCREEN_ON` window flag and visible status bar clock/icons confirmed in `dumpsys window`;
  Android 9 host started via MediaProjection, `PARTIAL_WAKE_LOCK 'DrishtiRemote:host'` remained
  held with the screen asleep and the process alive, and released on force-stop. Still pending:
  Android 16 host over NetBird controlled from Windows, host connection surviving screen
  timeout/lock with an actual controller, and OEM battery-optimization exemptions. Android 16
  device finding (2026-12-27): pressing power while hosting stops MediaProjection by Android 15
  QPR1+/16 OS policy and ends hosting (battery-unrestricted background did not help; expected).
  Host screen now warns to keep the phone unlocked and Drishti Remote open; wake lock cannot
  override system projection stop. Manual power/lock test on Android 16 confirms OS behavior.
  Android 16 host follow-ups (2026-12-27): `e27132a` uses real display bounds
  (`maximumWindowMetrics`/`getRealMetrics`) for Accessibility gesture coordinates instead of
  `resources.displayMetrics` (which can exclude system bars/cutouts and shift taps). Background
  keep-awake: first tried `WRITE_SETTINGS` + `SCREEN_OFF_TIMEOUT` (`4715df6`, `148c28e`) but the
  Android 9 ColorOS test device ignored/refused the putInt write (`settings` stayed 1800000 and
  the app log showed no warning), so `55de460` replaced it with `HostKeepAwakeOverlay`: with the
  user-granted **Display over other apps** (`SYSTEM_ALERT_WINDOW`) special access, the host
  foreground service adds a 1x1 transparent, non-touchable `TYPE_APPLICATION_OVERLAY` window with
  `FLAG_KEEP_SCREEN_ON` while hosting and removes it on stop/destroy, keeping the screen on when
  Drishti is minimized behind another app (manual power/lock still stops MediaProjection on
  Android 15 QPR1+/16). HostScreen shows "Background keep-awake" status and an "Allow background
  keep-awake" button opening the overlay permission screen. Android 9 QA (2026-12-27): with
  `SYSTEM_ALERT_WINDOW` allowed, hosting showed the 1x1 `TYPE_APPLICATION_OVERLAY` window with
  `FLAG_KEEP_SCREEN_ON`/`FLAG_NOT_TOUCHABLE` alongside the `DrishtiRemote:host` partial wake lock;
  the overlay stayed present after pressing Home and force-stop removed it and released the wake
  lock. Touch coordinate accuracy still needs device QA on Android 16 after installing the new
  debug build.
- **Milestone 18 (2026-12-28): Android host receives controller file transfers.** Core `3824c80`:
  `HostFileReceiveSink` + `HostSession` `fileReceiver` parameter; `session_info.supportsFileTransfer
  = !viewOnly && fileReceiver != null`; `file_start` validates transfer ID/view-only/busy/size (2 GiB
  cap)/name/resumeKey/clipboardGroup, opens a resumable target, replies `file_accept` with
  `resumeOffset`, writes sequential `FileChunk` packets (out-of-order/oversized/write errors fail
  with `file_error`), commits on `file_complete` and replies `file_done`; `file_cancel` and session
  teardown preserve resumable partials, protocol/write errors delete them; clipboard file batches
  are rejected with an error; view-only raw `file_start` returns
  "File transfer is disabled in view-only sessions." Tests:
  `HostIntegrationTests.hostReceivesResumableControllerFileAndRejectsViewOnly` (resumes from a
  staged partial, verifies bytes/name, view-only rejection). App `968dc9d`: `AndroidHostFileReceive`
  delegates to `AndroidReceiveTargets` (MediaStore pending downloads on Android 10+, legacy
  `Downloads/DrishtiRemote` with `WRITE_EXTERNAL_STORAGE` on Android 8-9, resumable app-private
  staging); `HostEngine` wires it into every `HostSession`; `HostScreen` adds a "Receive files"
  status row and an "Allow storage access" permission button for Android 8-9. CI green run
  `52203564274` on `968dc9d`. Manual QA pending (Windows controller -> Android host file send,
  resume/cancel, view-only block, Android 9 storage permission, Android 16 MediaStore save).
  Docs updated in this commit: README, AGENTS, PLAN, WINDOWS-PARITY, PROTOCOL, ARCHITECTURE,
  PRIVACY.
- **Milestone 17 (2026-12-28): Android host unattended password verifier.** Core `c6e7e4f`, app
  `226d178` + test fix `fa4dfc2`, docs `1269aec`; CI green runs `52193280151` (code) and
  `52194042745` (docs). Optional password on the Host tab (min 8 chars + confirm); only Base64
  salt + SRP verifier stored in app-private DataStore; `auth:"password"` auto-accepts without the
  Allow prompt, missing verifier returns `unattended_disabled`, wrong password `auth_failed`;
  attended one-time code flow unchanged. Manual QA pending.
- **Milestone 19 (2026-12-28): Android host sends files to connected controllers.** Core `020e1db`:
  `HostSession.sendFile(source, onProgress)` implements the `host_file_*` flow (one active outgoing
  transfer per session; sanitized safe name; ≤2 GiB; SHA-256 `resumeKey` with preparing progress;
  `host_file_start` -> `host_file_accept {fileName, resumeOffset}` with 30 s timeout; kind 4
  `FileChunk`s from resume offset with progress every 100 ms; `host_file_complete` -> await
  `host_file_done`/`host_file_error`; rejects decline/error/out-of-range offsets; cancellation
  sends `host_file_cancel` and returns a canceled outcome; session teardown fails pending sends;
  view-only returns "File transfer is disabled in view-only sessions."). Tests:
  `HostIntegrationTests.hostSendsFileToControllerWithResumeDeclineCancelAndViewOnly` (resumed send
  with staged partial, decline, cancel on progress, view-only block). CI run `52207235762` green.
  App `983cc37` + fix `fbad17d` (CI run `52209071075` green): `HostEngine.sendFile` streams a SAF
  `ContentUriFileSource` on the IO scope, blocks concurrent sends, publishes
  `HostRuntime.activeFileSend` (`HostFileSendUi`: session/controller/name/bytes/percent/preparing/
  resumed) and `fileSendNotice`, logs only generic metadata; `HostEngine.cancelFileSend` cancels
  the job; `AndroidHostService` handles `ACTION_SEND_FILE`/`ACTION_CANCEL_FILE` intents (keeping
  hosting alive) with `sendFile`/`cancelFileSend` helpers; `HostScreen` adds a "Send file to
  <controller>" button per non-view-only active session (SAF `OpenDocument` picker), progress row,
  cancel button, and result notice. Manual QA pending (Android 9/16 host -> Windows/Android
  controller send, resume, cancel, decline, view-only hidden/blocked, large file).
- **Milestone 20 (2026-12-28): Android host copied-file clipboard batches both directions.**
  Core `55cd14e`: `HostClipboardFile`/`HostClipboardFileBatch` and `HostClipboardSink.readFileBatch`/
  `writeFileBatch`; `HostSession` snapshot precedence files → image → text; host clipboard poller
  and `clipboard_get` queue a background `sendClipboardFileBatch` (`host_file_start` with
  `clipboardGroup`/`clipboardLast` on a conflated channel, `sendFile` optional
  `clipboardGroup`/`clipboardLast`, 16 MiB per-file limit, suppressed per-file progress, stops on
  first failure) so controllers auto-accept and apply the batch on their final file; controller
  → host `file_start` with `clipboardGroup` validates GUID/8-file/16 MiB/32 MiB limits with Windows
  error strings, stages saved locations per group, applies them to the host clipboard after the
  final file (`filesSignature` echo suppression), and clears the group on cancel/failure without
  deleting earlier files; view-only blocks both paths. Tests:
  `HostIntegrationTests.hostClipboardFilesSyncBothWaysAndViewOnlyBlocksIt` (host files to
  controller via `clipboard_get`, controller batch to host clipboard with echo suppression check,
  view-only request and raw clipboard `file_start` rejection). CI run `52212136299` green.
  App `19ae82f`: `AndroidHostClipboard.readFileBatch()` converts `AndroidClipboard.readFileBatch`
  content URIs to `HostClipboardFile` with `ContentUriFileSource`, caches by clip timestamp/URI
  key, and `writeFileBatch` parses saved URI locations and writes a URI-list clip on the main
  looper. No Host tab UI change (clipboard sync is automatic while hosting foreground, matching
  text/images). Manual QA pending on Android 9/16 + Windows/Android controller: copy files on
  Android → paste on controller, copy files on controller → paste on Android, >8 files/oversized
  rejected, echo suppression, view-only block.
- **Milestone 21 (2026-12-28): Android host system audio sharing (Android 10+).** Core `b409def`:
  `SecureSession.sendAudio(pcm)` (packet kind 6 via `SessionPacketCodec.encodeAudio`);
  `HostSession` optional `audioSupported` parameter sets `session_info.supportsAudio` and exposes
  `sendAudio(pcm)` which ignores invalid/oversized/closed/unsupported chunks and sends valid 20 ms
  chunks; audio remains available in view-only sessions. Tests:
  `HostIntegrationTests.hostAudioStreamsChunksAndWorksInViewOnly` (valid chunk delivered in normal
  and view-only sessions, invalid 3-byte chunk ignored). CI green on app run `52214983101`.
  App `29b904b`: `HostAudioCapture` uses `AudioPlaybackCaptureConfiguration` (API 29+) bound to the
  host `MediaProjection` with `RECORD_AUDIO` permission, `AudioRecord` 48 kHz/16-bit/stereo,
  accumulates 3840-byte chunks on a daemon thread; best-effort failure disables audio without
  affecting hosting. `HostScreenCapture.activeProjection` exposes the active projection;
  `HostEngine` starts a shared capture only when `HostLaunchConfig.shareAudio` is true and API >=
  29, feeds a bounded drop-oldest 32-slot channel to `broadcastAudio` over active sessions, passes
  `audioSupported = audioCapture?.isRunning == true` to new `HostSession`s, logs generic start/
  failure metadata, and stops capture/job/channel on stop/start failure. `HostRuntime` adds
  `audioSharing`; `AppSettings.hostShareAudio` defaults false in DataStore (`setHostShareAudio`,
  `SettingsViewModel.setHostShareAudio`); `AndroidHostService` passes the share-audio extra; Host
  tab adds a **Share system audio** card with Android-version note, permission status,
  `RECORD_AUDIO` request and toggle, and shows "Sharing system audio" while active. `AndroidManifest`
  declares `RECORD_AUDIO`; `SettingsStoreTests.hostShareAudioDefaultsOffAndPersists` added.
  Manual QA pending (Android 10+/16 host audio capture, permission deny/grant, toggle off,
  controller Mute/Unmute, view-only audio, Android 9 disabled note).
- **Milestone 22 (2026-12-28): Android host Direct P2P (relay→UDP hole punching).** Core `2f3506c`:
  public `HostP2PResult`/`upgradeHostRelayToP2P(relay, timeoutMs)` wraps internal
  `P2PNegotiator.tryUpgradeAsync(isHost = true)` for callers outside core, returning the unchanged
  relay when the transport is not a P2P-capable `P2PRelayEndpoint` or `supportsP2P`/`udpReflectorPort`/
  `relayHost` are invalid. `RelayHostConnection.open(enableP2P = true)` sends
  `register.supportsP2P: true` when enabled, records the relay host, and `RelayHostSessionTransport`
  implements `P2PRelayEndpoint` from `incoming {p2p, udpPort}` (only when host P2P enabled, server
  advertised `p2p: true`, valid `udpPort`, and non-blank relay host). Tests:
  `P2PNegotiatorTests.hostUpgradeHelperUpgradesLoopbackEndpointToDirectUdp` (loopback reflector,
  real `UdpTransport` exchange) and `hostUpgradeHelperLeavesLegacyRelayTransportUnchanged`.
  App `eadd889` (green CI run `52217550762`): `AppSettings.hostEnableP2P` defaults **true**,
  persisted via `SettingsStore.setHostEnableP2P`/`SettingsViewModel.setHostEnableP2P`;
  `HostEngine.HostLaunchConfig.enableP2P` passes to `RelayHostConnection.open`; each relay session
  calls `upgradeHostRelayToP2P(try)` before `HostHandshake.accept`, closes the relay transport on
  upgrade, labels the session "Direct P2P" (consent `transportKind` becomes `DirectUdp`, HostRuntime
  shows "Direct P2P", Active sessions/history labels match), or continues over the replay/relay
  transport on fallback. `AndroidHostService` forwards the `enable_p2p` extra; Host settings card
  adds a **Direct P2P (UDP hole punching)** toggle with restart-to-apply note;
  `SettingsStoreTests.hostEnableP2PDefaultsOnAndPersists` added.
- **Milestone 23 (2026-12-28): Android host session history.** App `d0ab013` (green CI run
  `52219452330`): `SessionRecord` adds backward-compatible
  `direction: SessionDirection` (Controller default, Host for accepted controller sessions) and
  `authMode` ("code"/"password"); `SessionOutcomes.fromHostEndReason` maps `HostSessionEnd.reason`
  (disconnected -> Disconnected, connection_lost -> ConnectionLost, security_error ->
  SecurityError, protocol_error -> Failed, else HostClosed). `HostEngine.handleConnection` records
  each established `HostSession` on end (including host-stop cancellation) via `SettingsStore` in
  `NonCancellable`, storing controller name as `hostName`, route Relay/Direct from transport label,
  `p2p` for Direct P2P, view-only, auth mode, started/ended timestamps; logs generic outcome only.
  `SessionsScreen` labels rows "Host session"/"Controller session" and shows auth mode for host
  rows; `ConnectScreen` recent list filters to controller sessions so host rows never offer a
  reconnect. `SettingsStoreTests.hostSessionHistoryRecordsDirectionAuthAndOutcome` added. Manual
  QA pending (connect from controller, disconnect/close, see Host session row with duration/outcome/
  auth/view-only; Direct P2P label; clear history; reconnect recent unaffected).
- **Milestone 24 (2026-12-28): Android host raw key input.** App `f92e115` + compile fix `3580d0f`
  (green CI run `52222737928`): new pure `HostKeyMapper`/`HostTextEditing` maps Windows virtual
  keys with tracked Shift/Ctrl/Alt/Meta state into `HostKeyAction`s: printable US-layout
  characters (letters/digits/OEM/numpad/Space, Shift variants) inserted at the focused editable
  field's selection; Backspace/Delete/Enter/Tab/arrows/Home/End/PageUp/PageDown text editing
  (with multiline line movement); Ctrl+A/C/X/V node actions (SelectAll via selection 0..len,
  Copy/Cut/Paste); global actions Back (Escape/BrowserBack), Home (Home when not editing /
  BrowserHome), Recents (Apps), LockScreen (Sleep), Screenshot (PrintScreen); media keys
  PlayPause/Next/Previous/Stop via AudioManager; volume Up/Down/Mute via STREAM_MUSIC. Fixes old
  mapping that treated VK_BACK (Backspace) as Android Back. `HostAccessibilityService.handleKey`
  tracks modifiers, resolves focused editable vs general node state, applies node actions/text
  edits/global/volume/media actions, resets modifiers on session end/stop; `AndroidHostInput.onKey`
  delegates to it. Tests: `HostKeyMapperTests` (modifiers, printable/Shift, Ctrl shortcuts,
  editing/navigation/global/volume/media mapping, text edit selection/backspace/delete/insert/
  line navigation). Limitations: Android Accessibility cannot inject into secure/password fields
  or apps that block accessibility editing, Tab focus and media dispatch are best effort, and
  Enter inserts newline in focused fields or clicks a focused control. Manual QA pending on
  Android 9/16 with Windows/Android controller.
- **Milestone 25 (2026-12-28): Android host configurable capture resolution + rotation/layout updates.**
  Core `049996f`: `HostSession` keeps a mutable current display list, factors `sendSessionInfo()`,
  and adds `updateDisplays(newDisplays)` which normalizes indexes, keeps the selected display
  valid and re-sends `session_info` without closing the session; `ControllerSession` exposes
  `displays: StateFlow<List<DisplayInfo>>` and updates it on later `session_info` controls (while
  still emitting the control message). Test:
  `HostIntegrationTests.hostReannouncesUpdatedDisplayLayout`. App `9bf1b4e` (green CI run
  `52231723017`): `AppSettings.hostCaptureMaxDimension` (1280/1920/2560 options, default 1920)
  with `HostRules` normalization, DataStore persistence, `SettingsViewModel`, `AndroidHostService`
  extra and Host settings **Capture resolution** chips; `HostScreenCapture` now accepts
  `maxCaptureDimension`, `onDisplayChanged`, registers a `DisplayManager.DisplayListener`, detects
  default-display size/rotation changes, resizes the existing VirtualDisplay, swaps the
  ImageReader listener and invokes the callback; stop/cleanup unregister the listener.
  `HostEngine` passes the config cap, broadcasts updated display info to all sessions with
  `HostSession.updateDisplays`, and uses the configured cap for fallback display info.
  `SessionViewModel` watches `session.displays` and updates connected/closed session info,
  selected display fallback and display choices live. Manual QA pending (rotate device during a
  hosted session, change 1280/1920/2560 and restart hosting, verify controllers refresh display
  label/layout and input stays aligned).
- **Milestone 26 (2026-12-28): IPv6 UDP + multi-port P2P candidates (mirrors Windows `d1d537b`).**
  Core `bfa4e83` (green CI run `52244089407`): `UdpReflection` adds `DRA6` (38-byte IPv6 response)
  alongside `DRA1` and normalizes IPv4-mapped addresses; `P2PNegotiator` binds up to 2 UDP sockets
  per address family (4 candidate ports, IPv4 + IPv6), reflects in parallel, sends version 2 offers
  with IPv4 and bracketed IPv6 candidates (public first, max 8), uses 15-byte `DRP2` probe/ack with
  socket IDs and path recording, commits `{socket, peerSocket}` with host-authoritative convergence
  when both sides pick different first-ack pairs, and downgrades to single-socket 13-byte `DRP1`
  probes for version 1 peers. IPv6 sockets use `DatagramChannel.open(INET6)`; `JavaUdpDatagramSocket`
  ignores stale `PortUnreachableException` until the receive deadline so stray ICMP cannot tear down
  a live UDP socket. Tests: `UdpReflectionTests` IPv6 round-trip/rejection, `P2PNegotiatorTests`
  IPv4 multi-port loopback and IPv6 loopback upgrades (reflector records >=2 client ports). App
  `baa7583`: Host settings P2P description mentions IPv4 or IPv6. Docs synchronized.
- **Milestone 27 (2026-12-28): Android host chat, incoming-file Accept/Decline, transfer pause/retry/progress, reconnect/background resilience.**
  Core `d29c05a`: `HostSession.sendChat` with `ChatRules` normalization and `ChatSendResult`
  (allowed in view-only); `HostSession` file offers invoke `onFileOffered` with
  `HostFileOfferRequest` (60 s prompt timeout), resolved by `acceptIncomingFileOffer`/
  `declineIncomingFileOffer`; decline sends `file_error`; clipboard batches still auto-accept.
  Core `370a893`: `FileTransferProgress.paused`, `FileTransferEngine.pauseSend/resumeSend/
  toggleSendPause`; `HostSession.pauseOutgoingFile/resumeOutgoingFile`; `aac6829` raises sender
  offer-accept waits to 75 s (longer than host/controller 60 s prompts). App `1fa5a46`: host chat
  UI (`HostRuntime` ephemeral per-session threads/unread, `HostRuntimeChatTests`, `HostScreen`
  Chat button/dialog, `AndroidHostService.ACTION_SEND_CHAT`, notification unread text).
  App `e1165fa`: global `HostFileOfferDialog` in `DrishtiRoot`, `HostRuntime.askFileOffer`,
  `HostEngine` prompt callback, service notification for incoming offers. App `d501ad5`:
  Viewer Screen transfer card Pause/Resume + Retry/Dismiss failed card + progress bytes,
  `SessionViewModel` failed-send retry state, `TransferNotifications` paused/bytes text,
  HostScreen pause/resume/retry and bytes. App `b7852f2`: `ControllerSessionHolder` keeps a live
  controller session across Activity/ViewModel destruction (e.g. background reclaim) and
  reattaches on recreation; `onCleared` no longer closes a live session. `ContentUriFileSource`
  spools content URIs whose provider reports no size to a temporary cache file before transfer.
  Docs synchronized after green CI.
- **Next:** manual QA on real Android devices + Windows/Android controllers using
  `docs/WINDOWS-PARITY.md` (controller checklist + Android host checklist) and R8 release smoke,
  then tag `v0.1.0` with release notes. Remaining Phase 6 networking items: mid-session relay
  fallback, HTTP proxy, broader IPv6 connectivity polish. Manual QA needed for the new Android host
  chat/file offer prompt, transfer pause/retry, unknown-size APK spooling, and background/session
  continuity.
- After each milestone: update this section, record the green CI run/commit, and keep commits small.

## 8. Build and verification

```bash
./gradlew :core:test                  # fast pure-JVM tests
./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest
./gradlew :app:assembleRelease        # R8/minify check (unsigned locally)
gh run list --limit 5                 # CI status
gh run view <run-id> --log-failed     # failed steps only
```

CI runs on every push to `main` and every PR: `:core:test`, `:app:assembleDebug`,
`:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleRelease` (unsigned R8 check), and
uploads the debug APK artifact. Release workflow runs on tags `v*` and `workflow_dispatch`
(signed APK artifact, release only on tags).

## 9. Pitfalls learned

- AGP 9 has built-in Kotlin: applying `org.jetbrains.kotlin.android` fails the build. Kotlin
  compiler plugins (Compose, serialization) must all use the same version as Kotlin (2.5.0).
- `compileSdk` uses the AGP 9 block form `compileSdk { version = release(37) { minorApiLevel = 1 } }`
  because Compose 1.13 AARs require API 37.1; this needs AGP >= 9.3.1 and the
  `platforms;android-37.1` SDK package (preinstalled on GitHub-hosted runners; CI installs it if
  missing).
- kotlinx.serialization ignores unknown keys here, but is case-sensitive: `ControlMessageCodec`
  normalizes keys case-insensitively before decoding (Windows hosts/tests use both `id` and `ID`).
- Java `Cipher` with `AES/GCM/NoPadding` returns ciphertext||tag; do not append the tag again.
- Release signing env vars: `ANDROID_KEYSTORE_FILE`, `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. Without them, `assembleRelease` is unsigned.
- CI debug signing env vars: `ANDROID_DEBUG_KEYSTORE_FILE`, `ANDROID_DEBUG_KEYSTORE_PASSWORD`,
  `ANDROID_DEBUG_KEY_ALIAS`, `ANDROID_DEBUG_KEY_PASSWORD` override AGP's `debug` signing config
  (`storeType = "PKCS12"`); `ci.yml` decodes secret `ANDROID_DEBUG_KEYSTORE_BASE64` to
  `$RUNNER_TEMP/debug.p12`, builds debug with `-PversionCode=$((100000 + GITHUB_RUN_NUMBER))`
  and `-PversionName="0.1.0-dev.${GITHUB_RUN_NUMBER}"`, verifies with `apksigner --print-certs`,
  and removes the temp keystore. `release.yml` keeps using the release keystore secrets.
- `versionCode` and `versionName` are Gradle properties (`-PversionCode=... -PversionName=...`);
  release CI computes them from the tag, debug CI from the run number (`100000 + run` /
  `0.1.0-dev.<run>`). Scheme is in `docs/UPDATES.md`.
- JUnit 4 test methods in Kotlin must return `Unit`: with `= runBlocking { ... }` add an explicit
  `: Unit` return type if the last expression returns a value (e.g. `assertFailsWith`), otherwise
  JUnit fails the class with `InvalidTestClassError: Method ... should be void`.
- Android `:app` unit tests must import `org.junit.Test` (and `org.junit.Assert.*`); importing
  `kotlin.test.Test` fails compilation there with `Unresolved reference 'Test'`. Use
  `assertEquals(expected, actual, 0.0)` for `Double` comparisons to avoid the deprecated overload.
- `.gitignore` runtime-data rules are root-anchored (`/data/`, `/AppData/`, `/updates/`); do not
  re-add bare `data/`, which hides Kotlin `data` source packages such as `app/.../remote/data/`.
- `docs/WINDOWS-PARITY.md` is the living Windows-parity tracker and known-bugs list; update it on
  every sync with the sibling Windows repo. `docs/PROTOCOL.md` must stay aligned with Windows
  `docs/PROTOCOL.md` (packet kinds 5-6, `supportsAudio`, chat/resume/clipboard fields).
- Resumable receives stage partials in app-private `filesDir/transfer-partials` and copy to
  Downloads at commit (cancel/teardown preserves non-empty partials; protocol/write errors delete).
  Clipboard image writes use a cache FileProvider (`${applicationId}.fileprovider`, `res/xml/
  file_paths.xml`); keep `AndroidClipboard` image reads/encoding off the main thread.
- App unit tests for JUnit 4: use `: Unit = runTest { ... }` when the last expression returns a
  value; verify sort expectations carefully (favorites + group ordering tripped one test).
- Compose OTP fields that reformat text must hold `TextFieldValue` and set the selection to the
  end when the formatted value differs; keeping only a `String` leaves the old cursor position
  after the automatic hyphen is inserted, so subsequent key events insert characters in the wrong
  place and authentication fails (observed on Android 9, fixed in `e785a33`).
- Android host pitfalls: `AndroidHostService` must call `startForeground(... mediaProjection ...)`
  before `HostEngine` calls `MediaProjectionManager.getMediaProjection`, register a
  `MediaProjection.Callback` before `createVirtualDisplay`, and create the projection on the
  main thread. Use `stopService` (not startForegroundService) for stopping from UI/notification
  to avoid the 5 s FGS contract. Accessibility gestures use screen coordinates (full display)
  while capture advertises capped 1280-px dimensions, so input stays normalized (0..1) and does
  not depend on capture scaling. `HostRuntime` stores pending consent `CompletableDeferred`s in
  process memory; service stop denies/clears them. The host advertises capabilities false, so
  controllers hide clipboard/file UI; still reply `file_error` to unexpected `file_start`.
- Release R8 rules live in `app/proguard-rules.pro`: keep kotlinx.serialization models/enums
  (`ConnectionRoute`, `SessionOutcome` are persisted JSON strings), app/core enum names,
  `UpdateCheckWorker`/`UpdateDownloadWorker` constructors (WorkManager instantiates by persisted
  class name), and `-dontwarn` OkHttp optional TLS providers. CI's `:app:assembleRelease` step
  catches missing keep rules on every push.
- **Milestone 28 (2026-12-28, commits `4f81082`, `04ba38b`; CI run `52294746217` green):** retention controls (recordings latest-N configurable limit + confirmed delete; logs delete by age/count/all/file), Android host auto-accept setting plus auto-accept-for-session in incoming file dialogs and controller host-file offers, host incoming file progress/cancel in Host UI and notification, authoritative paused-state progress for Android host sends, right/left chat bubble alignment, reconnect code/password prompt after authentication failure, and `RemoteVideoSurface` isolating per-frame recomposition. Docs updated: README, `docs/PLAN.md`, `docs/PROTOCOL.md`, `docs/ARCHITECTURE.md`, `docs/WINDOWS-PARITY.md`, `docs/PRIVACY.md`, `AGENTS.md`.
- **Milestone 29 (2026-12-29, CI run `52490512409` green):** Android host outgoing file cancel/dismiss cleanup (`HostSession.requestCancelOutgoingFile`, `CANCELED_MESSAGE`, pre-start pending cancel, explicit `host_file_cancel` on cancel, `HostEngine` cancel/dismiss suppress-notice fix) and session resilience (isolated clipboard/file-sync children and per-packet handling exceptions; host session/setup error logging by exception type). Docs updated: README, `docs/PLAN.md`, `docs/WINDOWS-PARITY.md`, `AGENTS.md`.
- **Milestone 30 (2026-12-29):** Paused outgoing sends emit exact-offset progress (fixes Android vs Windows byte mismatch); session end clears stale Android host file-send/receive/failed/notice UI and retry state (`HostRuntime.clearSessionFileState`) while chat stays ephemeral; `HostAudioCapture` adds native-rate/mono fallbacks, `HostAudioPcmConverter` resampling to 48 kHz stereo, capture failure logging/status, and Host tab warning when audio sharing is inactive. Tests: `HostAudioPcmConverterTests`, `HostRuntimeChatTests.clearSessionFileStateRemovesOnlyEndedSessionUi`.
- **Milestone 31 (2026-12-30, commits `8037279`, `c674d5e`; CI run `52652188923` green):** stabilization QA fixes from Android 16 host + Windows controller testing. `HostRuntime` now tracks which session produced the host chat notice and clears it when that session's thread ends, so a stale "New chat message" banner cannot survive reconnect while unread counts reset (`HostRuntimeChatTests.removeChatThreadClearsOnlyItsChatNotice`). `HostAccessibilityService` refreshes cached focused `AccessibilityNodeInfo` text/selection before text insertion and cursor edits (including `typeText`), fixing dropped characters during rapid controller typing. QA on the resulting debug APK verified stale-notice cleanup, all five fast physical-style digits arriving, view-only mouse/clipboard blocking, disconnect logging `disconnected`, and preserved session UI. Docs updated: AGENTS.md, docs/PLAN.md.
- **Milestone 32 (2026-12-30, commit `0bee9ec`; CI run `52675872638` green):** OkHttp's `HttpUrl` rejects `ws://`/`wss://` URLs, so every Android relay host/controller WebSocket failed immediately before any network I/O (`Relay connection failed.` with no code). Added `WebSocketUrls.kt` to map ws/wss to http/https right before `toHttpUrl()`, used by `RelayHostConnection.open` and `RelaySession.open`, with `HostTransportTests.relayWebSocketUrlsMapToHttpForOkHttp`. Verified on an Android 16 host: `Relay connected (Drishti Relay)` with two hosts online; relayed Windows controller upgraded to **Direct P2P** (Windows viewer "Direct P2P connection", Android `transport=Direct P2P`) and with host P2P disabled fell back to **Relay** (`transport=Relay`). Android disconnect from the P2P session logged `disconnected` after Windows `UdpTransport.CloseAsync` started draining queued frames before `bye`. Docs updated: `AGENTS.md`, `docs/PLAN.md`.
- **Milestone 33 (2026-12-30):** Android controller -> Windows host direct QA passed: Windows approval, remote touch/mouse via Android viewer opened a Windows taskbar app, on-screen Keys panel text entry typed into Windows Notepad (verified by copying Notepad content to the clipboard), Windows host clipboard file sync arrived on Android in `Downloads/DrishtiRemote`, manual **Copy to phone** + **Send phone clipboard** round-tripped text back to the Windows host, and disconnect ended as `disconnected`. No app code changes; verified on Android 16 host/controller + Windows dev build.
- **Milestone 34 (2026-12-30/31, commit `af5fe88`; CI run `52845716305` green):** direct Android controller connections started while the phone is on a different network no longer hang on an unbounded `Socket.connect` and recover automatically when the target network becomes available. `TcpTransport.connect` adds a 12 s timeout and cancellable socket close (`TransportTests.connectTimeoutMustBePositive`); `SessionViewModel.openDirectTransport` watches Android's default network via `ConnectivityManager.NetworkCallback`, cancels the in-flight attempt, and retries on the new network (up to 2 retries). Verified end-to-end: tap Connect with Wi-Fi off, enable Wi-Fi, Windows host receives the consent request and the session connects without a fresh tap (owner also re-tested the scenario and confirmed). Additional QA passed: hardware key events to Notepad, background keep-awake overlay past a 5 s timeout, lock/power stops screen capture, font scale 1.3 + density 480 layouts, TalkBack bound/UI semantics dump; settings restored after tests. Stable `v0.1.0` is tagged and released (Release workflow green, APK + `.sha256` attached). In-app update checked live on device: 0.1.0-preview.2 detected 0.1.0, downloaded and verified it, installed over the existing package preserving data, and restarted as 0.1.0.
- **Milestone 35 (2026-12-31, commit `384401a`; CI run `52868324332` green):** networking refinements parity with Windows. Adds `FailoverTransport` (`DRF1` sequenced/ACKed wrapper over direct UDP + retained relay via `PumpedRelayTransport`), version 3 P2P offers with `failover:true`, `P2PNegotiator` keeping the relay reader alive on upgraded failover sessions (`retainsRelay`), graceful `bye` handling, and `FailoverAwareTransport.onSwitchedToFallback` so HostEngine updates active-session label/history to Relay and SessionViewModel updates active/held/UI state. Adds `ProxyRules`/`SettingsStore.proxyUrl`/Settings Network card and applies optional HTTP/HTTPS proxy to OkHttp relay host/controller WebSockets; `TcpTransport.connect` races resolved IPv6/IPv4 addresses with a 250 ms stagger; `HostRules.localAddresses` includes bracketed IPv6 ULA/global hints. Tests: `FailoverTransportTests`, updated `P2PSessionTests`, `ProxyRulesTests`, `SettingsStoreTests.proxyUrlPersistsNormalizedAndClearsWhenBlank`, `TransportTests` fallback + localhost. Docs updated: README, AGENTS.md, docs/PLAN.md, docs/PROTOCOL.md, docs/ARCHITECTURE.md, docs/WINDOWS-PARITY.md.
  - **Manual relay check (2026-12-31):** host relay loop replaced by a single attempt at start plus Host tab **Check relay** (`HostUiState.relayCanCheck`, `AndroidHostService.checkRelay`/`ACTION_CHECK_RELAY`, `HostEngine.checkRelay()`); failures/disconnects stop retrying automatically. Test: `HostRuntimeRelayTests`.
  - Live HTTP proxy QA (2026-12-31) on Android 16 `00116648K001802` `0.1.0-dev.170`: with `http://127.0.0.1:8080` saved in Settings → Network and adb reverse for `8080`/`47800`, Android controller connected to the Windows host through a Python HTTP proxy (OkHttp absolute-form `GET /ws/control` → 101), streamed video and disconnected cleanly; Android host registered through the proxy (`GET /ws/host` → 101, relay onlineHosts 2) and accepted a Windows controller through the proxy, streaming the Android screen before a clean disconnect. App data was cleared (`pm clear`) and proxy settings removed; `0.1.0-dev.170` remains installed clean.
  - Live IPv6/NAT QA (2026-12-31): Android 16 with Wi-Fi off on cellular + JetBird NetBird VPN connected directly to the Windows host (Wi-Fi + NetBird) over NetBird IPv4 `100.112.185.212:47821` and bracketed NetBird IPv6 `[fd7c:60b7:559b:87d5:dcae:8f4d:f0b6:4ed]:47821`; both sessions streamed and disconnected cleanly. App data cleared afterwards; NetBird overlay does not replace Drishti public-NAT P2P / UDP-only failover validation.
  - **Live mid-session P2P→relay failover QA + viewer fixes (2026-12-31, commits `7dbd3e2`, `d618e60`, `3f02a7a`; CI run `52932334037` green):** With Windows host and Android 16 `0.1.0-dev.173` in a Direct P2P session over NetBird (relay TCP via `adb reverse` + local HTTP proxy), `svc data disable` triggered `Direct P2P path failed; continuing over relay.` in ~4 s; host and Android UI switched to Relay, video continued at ~20 fps, and Android→Windows encrypted chat arrived while data was off. Mirrored Windows `UdpTransport.abort()`/graceful-bye failover fix (`7dbd3e2`); fixed reattach state/recording/failover listener (`d618e60`, restoring the missing Record button after Activity recreation); fixed viewer panels with `imePadding()` and FlowRow-scrolled stream controls (`3f02a7a`). New CI debug APK `0.1.0-dev.174` installed on A015 and verified: Chat panel moves above the keyboard, stream-settings panel scrolls from multiple touch points, and Record is visible. Android proxy setting cleared, `adb reverse` removed, session disconnected, temp proxy stopped; `0.1.0-dev.174` remains installed.
- **Windows Milestone 3 (2026-12-31/2027-01-01, Windows commits `b57389c`, `ccc9a37`, `4c0cc3b`, `8414104`, `5bbca27` + docs):** deferred libp2p architectural option documented in Android `README.md`/`docs/PLAN.md` and Windows README/ROADMAP; Windows service/headless unattended host, host presence, UAC elevation restart, and secure-desktop pause/notice implemented and tested (local Windows suite 737 passed; Android unchanged, no new APK needed).
- **Windows Milestone 4 initial Linux support (2027-01-01, Windows commits `954eeaa`, `413d906`, `4d901ce`, `11deaa1` + docs):** shared Avalonia UI/headless host multi-targets `net11.0`; new `DrishtiRemote.Platform.Linux` adds X11 Xlib/XTest capture/input, Wayland `grim` capture + `/dev/uinput` input, text clipboard via CLI tools, XDG autostart, Linux CI build/publish/smoke job, and `DrishtiRemote-linux-x64.tar.gz` release asset. Remaining Linux gaps (portal/PipeWire Wayland capture, Linux audio, clipboard images/files, Wayland non-ASCII text, live Linux QA) tracked in Windows README/ROADMAP/AGENTS; Android unchanged.
- **Windows Milestone 5 initial (2027-01-01, Windows commit `02a5e90`):** recording player **Export AVI** writes standard Motion JPEG AVI from `.drishtirec` (RIFF/hdrl/movi/idx1, average constant rate, raw JPEG copy, atomic `.part` move, cancel/cleanup, progress/status UI); 3 export tests, Windows full suite 756 expected; Android unchanged.
- **Android Milestone 5 (2027-01-01, commits `cfaeaa2`, `2863b3f`, `f233daf`, `7c91316`, `b6d459c`, `ec08d12`; CI runs `53072473425`, `53073407235`, `53084483086`, `53086452213` green):** **Export MP4** in Settings Recordings (`RecordingMp4Rules`, `AndroidRecordingMp4Exporter` with `MediaCodec` H.264 + `MediaMuxer`, injectable `RecordingMp4ExportRunner`, temp `.part` cache + SAF `CreateDocument("video/mp4")`, progress/Cancel/status, JVM tests `RecordingMp4RulesTests` and `SettingsViewModelRecordingsTests` additions); **Android-host recording** (Host tab **Record host screen**/auto-save on stop, `SessionRecordingManager` tapped from `HostEngine.broadcastFrame`, `HostRuntime` host recording state/notice + foreground notification text, `HostRuntimeHostRecordingTests`, recordings listed/playable/exportable in Settings). Manual device QA passed on Android 16 A015 (`0.1.0-dev.180`, 2027-01-01): exported a 61 s seeded recording to a playable 864x1920 H.264 MP4 recognized by Windows (7.6 MB, 61 s) and verified Host tab recording (`REC 00:04`/`Stop recording`, 86 frames saved, auto-finalized `.drishtirec`, listed in Settings). QA files cleaned up; A015 remains on the CI debug build. Later Milestone 5 additions: **variable-frame-rate/constant timing and 1920/1280/720 px resolution options** for MP4 export (`RecordingMp4ExportOptions`, timestamp rules + resolution re-encode, JVM tests) and **IMA ADPCM compressed host audio** (`AudioAdpcmCodec`, packet kind 7, hello `supportsAdpcmAudio`, session_info `audioCodec`, PCM fallback, host encode/controller decode to PCM, JVM codec and host-controller integration tests). VFR/resolution MP4 device QA is pending (A015 not attached; do not use Android 9 `CPH1859`).
- **Remaining milestones (recorded 2026-12-29, starting 2026-12-30):** `docs/PLAN.md` → **Remaining milestones** (mirrored in Windows `docs/ROADMAP.md`): (1) stabilization/manual QA + stable release (done), (2) networking refinements (done 2026-12-31), (3) Windows service/UAC (done 2027-01-01 on Windows), (4) Linux host+controller initial support (done 2027-01-01; portal/PipeWire and Linux polish tracked in Windows docs), **(5) media/performance/codecs/WebRTC/recording export in progress — Windows/Linux MJPEG AVI + VFR MOV/re-encode, Android MP4 export with VFR/resolution options, Android-host recording, and IMA ADPCM compressed audio done 2027-01-01; Opus/modern codecs, H.264/AV1 streaming, WebRTC, and variable-rate AVI remain**, (6) security/release hardening, (7) UX/platform extras, (8, final) microphone capture (Android host mic → Windows controller first, optionally bidirectional/Windows mic). Deferred later-stage option: libp2p (documented, not scheduled now).
- Updater quirks: `PackageInstaller` pending-user-action confirmation intent lives in
  `Intent.EXTRA_INTENT` (not `PackageInstaller.EXTRA_INTENT`); the status `PendingIntent` must use
  `FLAG_MUTABLE` on Android 12+ so the system can add extras; below 12 use `FLAG_IMMUTABLE` or no
  mutability flag. Debug builds are signed with the debug key and cannot update or be updated by
  release builds - the verifier reports a friendly "install the official release APK once" error.
  Keep update rules pure and use `UpdateGateway` fakes for ViewModel tests (no `PackageManager` in
  JVM tests). Automatic update checks default off (opt-in, matching Windows).
