# Architecture

## Modules

```
:core   Pure Kotlin/JVM library (no Android dependencies). Owns the wire protocol, cryptography,
        transports, handshake and discovery. Unit-testable on the JVM without an emulator.
:app    Android app. Jetpack Compose UI, ViewModels, DataStore persistence, Android-specific
        networking glue (MulticastLock), updater and installer.
```

`:app` depends on `:core`; `:core` never depends on Android. Keeping protocol logic in `:core`
means the Windows host and the Android controller can be verified against the same test vectors,
and the whole protocol stack can be tested in seconds with `./gradlew :core:test`.

## Core packages (`dev.drishti.core`)

| Package | Key types | Responsibility |
|---|---|---|
| `crypto` | `Srp`, `SrpClientSession`, `SrpHostSession`, `SecureChannel`, `OneTimeCode` | SRP-6a over RFC 3526 group 14 with SHA-256; HKDF directional keys; AES-256-GCM with counter nonces; one-time code normalization. |
| `protocol` | `ControlMessage`, `ControlMessageCodec`, `ControlTypes`, `SessionPacketCodec`, `VideoFramePacket`, `FileChunkPacket`, `FileTransferRules`, `ChatRules`, `ClipboardRules`, `AudioRules`, `SignalMessage`, `UdpReflection`, `UuidWire` | Wire formats for control JSON, binary session packets (including clipboard images and host system audio PCM), chat/clipboard/audio rules, relay signaling (including optional P2P capability fields), UDP reflection, and .NET-compatible GUID bytes. |
| `session` | `ControllerHandshake`, `ControllerHandshakeResult`, `HandshakeErrors`, `HostHandshake`, `HostHandshakeResult`, `HostConsentRequest`, `HostSession`, `HostStreamConfig`, `HostInputSink`, `SecureSession`, `ControllerSession`, `ControllerSessionInfo`, `ControllerConnectionState`, `ControllerCloseReasons` | Controller side of the SRP handshake, approval wait, encrypted packet send/receive, and the high-level session (hello/session_info, packet flows including chat, clipboard images and gated audio chunks, ordered file events, latency probe, graceful disconnect, pre-handshake P2P upgrade/fallback); host-side SRP handshake with consent/view-only and the host session loop (video send, ping/pong, stream config, input sink, file-error rejection). |
| `transfer` | `FileTransferEngine`, `FileTransferSource`, `FileTransferTarget`, `LocalFileSource`, `LocalFileReceiveTargets`, `FileTransferCopy`, `FileTransferHash`, `ResumeKeyCache`, `FileTransferProgress`, `FileTransferEvent` | Sequential 64 KiB file send/receive, resumable partial staging (`resumeKey`/`resumeOffset`), offer accept/decline/expiry, validation, cancel and partial cleanup, cancellable resume-hash and final-copy progress (`preparing`/`finalizing` stages), and in-memory resume-key caching. |
| `transport` | `Transport`, `TransportFrame`, `TcpTransport`, `HostTcpServer`, `RelaySession`, `RelayHostConnection`, `RelayHostSessionTransport`, `RelayException`, `ProxyRules`, `P2PRelayEndpoint`, `FailoverAwareTransport`, `UdpTransport`, `FailoverTransport`, `P2PNegotiator`, `LanDiscoveryListener`, `LanDiscoveryAnnouncer`, `DiscoveryPacket` | Byte transport abstraction for direct TCP, relay WebSocket (controller and host `/ws/host`, optional HTTP CONNECT proxy) and reliable UDP (`DirectUdp`), P2P hole-punch negotiation with relay fallback, mid-session P2P→relay failover (`DRF1`), plus LAN discovery listening/announcing. |

### Transport abstraction

```kotlin
sealed interface TransportFrame {
    data class Text(val value: String) : TransportFrame
    data class Binary(val data: ByteArray) : TransportFrame
}

interface Transport {
    val kind: TransportKind
    suspend fun sendText(text: String)
    suspend fun sendBinary(data: ByteArray)
    suspend fun receive(): TransportFrame?   // null = closed
    fun close()
}
```

- **TcpTransport** - direct/LAN. Frames `[kind:1][length:4 BE][payload]`, max 16 MiB. Blocking
  socket I/O on `Dispatchers.IO`; closing the socket unblocks a pending `receive()`. `connect` uses
  a 12 s timeout, closes in-flight sockets on cancellation, and races resolved IPv6/IPv4 addresses
  with a 250 ms happy-eyeballs stagger.
- **RelaySession / RelayHostConnection** - relay. One controller WebSocket to `/ws/control` (or
  persistent host WebSocket `/ws/host`). Text frames are wrapped in JSON with base64 data; binary
  frames are `[16-byte .NET GUID session id][sealed packet]`. Incoming frames are delivered through
  a channel so `receive()` is suspending. `open()` performs the connect/register exchange with a
  20 s timeout, advertises `supportsP2P` (unless disabled), exposes the server's `p2p`/`udpPort` +
  relay host through `P2PRelayEndpoint`, and accepts an optional HTTP proxy URL (`ProxyRules`)
  applied to the OkHttp client for relay WebSockets.
- **UdpTransport** (`TransportKind.DirectUdp`) - reliable ordered IPv4/IPv6 UDP (`DRU1`) used after
  P2P upgrade: 1200-byte datagrams, fragmentation, 128-fragment window with cumulative + 128-bit
  SACK ACKs, retransmission backoff, strict message ordering, keepalive/idle timeout. `P2PNegotiator`
  performs stateless UDP reflection (`DRR1`/`DRA1` IPv4 or `DRR1`/`DRA6` IPv6), `drishti-p2p:`
  version 3 failover offer/commit/abort signaling, multi-socket `DRP2` probes with socket ids and
  token validation over the relay (legacy `DRP1` for version 1 peers), returning either a
  `UdpTransport`/`FailoverTransport` or the relay (wrapped in `ReplayTransport` if early frames
  were consumed). When both peers support failover, the relay reader stays alive behind a
  `PumpedRelayTransport` and `FailoverTransport` wraps frames with `DRF1` sequence numbers and
  cumulative ACKs; an unacknowledged/no-progress UDP path (~4 s) replays over the relay and aborts
  the failed UDP socket without sending `bye`; a peer's graceful UDP `bye` also triggers failover
  rather than closing the session. `FailoverAwareTransport.onSwitchedToFallback` updates
  host/controller labels and history, including after Activity/ViewModel reattach.
- **LAN discovery** - separate from `Transport`: listens for host announcements on UDP 47825 and
  exposes a list of `DiscoveredDevice`s; selecting one connects a `TcpTransport` to its address.

### Controller session lifecycle

```
Connect screen
  -> build transport (TcpTransport.connect / RelaySession.open / discovered LAN endpoint)
  -> ControllerSession.connect(transport, secret, authMode, name, viewOnly, enableP2P, ...)
       -> if relay exposes P2P capability: P2PNegotiator.tryUpgradeAsync(...)
            upgraded + failover -> retain relay reader and use FailoverTransport(UdpTransport, PumpedRelayTransport)
            upgraded legacy   -> close relay, use UdpTransport (DirectUdp)
            failed            -> keep relay / ReplayTransport (no error)
       -> ControllerHandshake.connect(...)
            hello            (text, plaintext SRP)
            challenge        (text)
            proof            (text)
            ok               (text)
            accepted/rejected (encrypted control packet)
       -> SecureSession (AES-256-GCM)
            send hello control {name, version, platform}
            receive session_info {hostName, displays, supportsClipboard, supportsFileTransfer, supportsAudio, viewOnly}
            start receive pump + 2 s ping/pong latency probe
  -> collect flows: videoFrames, controlMessages, clipboard, fileChunks, audioChunks, latencyMs, state
  -> send setStream / selectDisplay / clipboard / input / file controls, pings...
  -> disconnect: send disconnect control, close transport, record history
```

Effective view-only is `request.viewOnly || handshake.viewOnly || sessionInfo.viewOnly`; when true
the app disables all input, clipboard and file controls locally, mirroring the Windows controller.
Chat and host-to-controller audio playback/mute stay available because they do not control the
host; `supportsAudio = sessionInfo.supportsAudio ?: false` is independent of view-only.

### Host system audio playback

- Wire: packet kind 6 raw PCM 48 kHz, 16-bit signed little-endian stereo; `AudioRules` fixes frame
  alignment, 20 ms chunks (3840 bytes), 16 KiB max and volume bounds 0..100 (default 80). Packet
  kind 7 carries IMA ADPCM blocks (`AudioAdpcmCodec`: 12-byte header with frame count/predictors/
  step indices + planar nibbles, ~4:1 compression) negotiated through controller hello
  `supportsAdpcmAudio` and `session_info.audioCodec = "adpcm"`; legacy peers/controllers keep PCM.
  The decoder drops empty/misaligned/oversized/invalid packets; `ControllerSession.audioChunks` is
  a bounded drop-oldest `SharedFlow<ByteArray>` that emits decoded PCM only when
  `session_info.supportsAudio` is true (and only accepts ADPCM when `audioCodec == "adpcm"`).
- App: `audio/AudioPlayback` isolates the platform sink; `AndroidAudioPlayback` builds a streaming
  `AudioTrack` (`USAGE_MEDIA`/`CONTENT_TYPE_MUSIC`, 48 kHz stereo PCM16, max(minBufferSize, 500 ms)
  buffer, `WRITE_NON_BLOCKING`, clamped volume, best-effort exceptions). `AudioFocusManager`/
  `AndroidAudioFocusManager` request API 26 media audio focus (`USAGE_MEDIA`/`CONTENT_TYPE_MUSIC`,
  main-looper callbacks) and map focus changes to `AudioFocusChange`; `NoOpAudioFocusManager` is
  the JVM-test default. `SessionAudioController` owns mute/support/start-failure/focus/disposed
  state: playback starts lazily on the first valid chunk at volume 80 after focus is granted;
  mute sets volume 0, drops chunks and abandons focus; unmute restores 80 and re-requests focus;
  can-duck lowers volume to `DUCK_VOLUME = 16` and restores on gain; transient loss stops playback
  and pauses chunks, restarting on gain; permanent loss pauses and abandons focus until the user
  toggles Mute -> Unmute or reconnects; denied focus drops chunks without request hammering; a
  failed start emits one notice (`Audio playback is unavailable on this PC.`) and ignores further
  chunks for that session; session close stops started playback, `dispose` stops and releases
  once.
- Wiring: `SessionViewModel` creates the controller (injectable `AudioPlayback?` and
  `AudioFocusManager?` constructor seams; production uses `AndroidAudioFocusManager`), reports
  `onConnected(info.supportsAudio)`, collects `session.audioChunks` in the
  session watch job, stops on session close, and disposes in `onCleared`. `ViewerScreen` shows the
  Mute/Unmute button only when supported (including view-only) with TalkBack descriptions and
  surfaces the unavailable notice as a Toast. Audio is never recorded or logged.

### Threading

- Network and crypto run on `Dispatchers.IO` (inside `:core` suspending functions).
- Video JPEG decoding runs on `Dispatchers.Default`; only the newest frame is kept for rendering
  so slow devices drop frames instead of building a backlog.
- UI state lives in ViewModels as `StateFlow`; Compose collects with lifecycle awareness.
- One reader coroutine per session owns `transport.receive()`; sends are serialized with a `Mutex`
  inside `SecureSession` (AES-GCM counter order must match the transport order).

### Android host

- Relay hosting makes one connection attempt at host start (no continuous retry loop). Failure
  or disconnection sets `HostUiState.relayCanCheck = true`; **Host tab → Check relay** calls
  `AndroidHostService.checkRelay(context)` → `HostEngine.checkRelay()`, which starts a single
  attempt when no relay job is active. `HostUiState.relayCanCheck` resets on stop and while
  connecting/connected.
- Viewer/Controller reattach: `SessionViewModel.reattachHeldSession()` restores `recordingManager.onConnected(held.info.hostName)` (Record button visibility), reads the current `session.transportKind` into the restored label/state, and re-attaches the failover listener after Activity recreation. `ConnectedOverlay` applies `.imePadding()` so Chat/Keys/stream panels move above the soft keyboard; `StreamControlsPanel` uses `FlowRow` chip/button groups instead of nested horizontal scroll rows so the vertical scroll works consistently.

- Core: `HostHandshake` mirrors the host side of the existing SRP-6a wire handshake (attended
  one-time code with approval; optional unattended password using a stored `SrpVerifier` that
  skips approval; missing verifier gets `unattended_disabled`; encrypted `accepted`/`rejected`
  with `viewOnly`); `HostSession` receives `hello`, sends
  `session_info` (platform `android`, display list, `supportsClipboard = !viewOnly` for plain
  text, PNG images and copied-file batches, `supportsFileTransfer = !viewOnly && fileReceiver != null`
  for regular files and clipboard batches both ways, `supportsAudio = audioSupported`), handles ping/pong, `set_stream`
  (`HostStreamConfig` quality 30-95, maxFps 5-30, scale 0.25-1.0, paused), `select_display`,
  input controls through `HostInputSink` (ignored in view-only), chat callback, clipboard sync
  (`clipboard_get`/`clipboard_set`/binary `ClipboardText` and `ClipboardImage`/700 ms polling with
  files → image → text precedence and `t:`/`i:`/`f:` echo suppression through
  `HostClipboardSink.readText`/`writeText`/`readImagePng`/`writeImagePng`/`readFileBatch`/
  `writeFileBatch`; host clipboard files are sent as background `host_file_start` clipboard
  batches with a conflated queue; controller clipboard batches stage committed target locations
  and write them to the host clipboard on the final file),
  controller -> host file transfer (`HostFileReceiveSink` creates `FileTransferTarget`s;
  `file_start`/`file_accept {fileName, resumeOffset}`/kind 4 `FileChunk`/`file_complete`/
  `file_done`/`file_error`, resumable partials via `FileTransferRules`, clipboard batch UUID and
  8-file/16 MiB/32 MiB limits, view-only rejection; regular offers can be declined via
  `file_error`; Android host prompts Accept/Decline for regular offers while clipboard batches
  auto-accept; `onIncomingFileProgress` reports incoming transfer progress to `HostRuntime` for
  Host UI/notification display and `cancelIncomingFile` aborts with error), host -> controller file sending
  (`sendFile(source, clipboardGroup?, clipboardLast?, onProgress)`: `host_file_start`/
  `host_file_accept`/chunks/`host_file_complete`/`host_file_done`/`host_file_error`,
  `host_file_cancel`, preparing progress suppressed for clipboard batches, one active outgoing
  transfer per session, view-only blocked; immediate progress updates while paused keep sender and
  receiver byte counts aligned; `requestCancelOutgoingFile()` wakes prepare/accept/
  pause/complete waits, sends `host_file_cancel`, and clears the outgoing slot so the next send
  starts immediately, with a pending-cancel flag covering cancel before the offer starts) and
  outbound JPEG `VideoFramePacket`s. Background clipboard polling and clipboard-file queue child
  loops isolate exceptions and per-packet control handling ignores a single malformed/failed
  packet so they cannot terminate the host session; session/setup exceptions are logged by type.
  Host system audio
  uses `HostSession.sendAudio(pcm)` (packet kind 6, `AudioRules.isValidChunk`, ignored when
  `audioSupported` is false/closed) and is allowed in view-only sessions.
  Host relay transports implement `P2PRelayEndpoint` (`RelayHostConnection.open(enableP2P)` sends
  `register.supportsP2P` and builds per-session capabilities from `incoming.p2p`/`udpPort`);
  `upgradeHostRelayToP2P(relay, timeoutMs)` wraps the internal `P2PNegotiator` in host role for
  `HostEngine`, which upgrades relay sessions before `HostHandshake`, retains the relay session
  inside `FailoverTransport` for failover-capable peers (updating labels/history to Relay if
  `onSwitchedToFallback` fires) or closes it for legacy upgrades (replay/relay fallback otherwise).
  `HostTcpServer` accepts direct TCP; `LanDiscoveryAnnouncer` broadcasts discovery; host relay
  uses `RelayHostConnection` (`/ws/host` register/incoming routing) and
  `RelayHostSessionTransport` per session.
- App `host/`: `AndroidHostService` is a foreground `mediaProjection` service with a Stop
  notification action; `HostEngine` owns the rotating 5-minute OTP (also rotated after approval),
  direct/LAN/relay listeners, consent prompts (`HostRuntime`, 60 s), incoming file-offer prompts
  (`HostRuntime.askFileOffer` + `HostSession.onFileOffered`, 60 s, Accept/Decline with
  auto-accept-for-session; a global Host setting can auto-accept regular offers), per-session
  chat threads (`HostRuntime` in-memory transcript/unread + `HostSession.sendChat`), active session map, frame
  broadcast; `HostScreenCapture` captures MediaProjection frames with a configurable longest side
  (1280/1920/2560, default 1920), registers a `DisplayManager` listener, resizes the VirtualDisplay
  and swaps the ImageReader on rotation/display-size changes, and reports the new `DisplayInfo`
  to `HostEngine`, which broadcasts updated display lists to active `HostSession`s;
  `HostSession.updateDisplays` re-sends `session_info` and `ControllerSession.displays` refreshes
  live in the controller UI; frames use a conflated ImageReader -> background JPEG encoder
  honoring stream config;
  with P2P failover support the host keeps the relay session open after upgrade, switches the
  active session/history label to Relay if `FailoverAwareTransport.onSwitchedToFallback` fires, and
  the controller updates its connected state/history the same way. Settings' **Network** card saves
  an optional HTTP/HTTPS proxy URL (`ProxyRules` validated, stored in `AppSettings.proxyUrl`) used by
  relay host and controller WebSockets; host direct-address hints include bracketed IPv6 addresses.
  `HostAccessibilityService` + `AndroidHostInput` inject pointer gestures and best-effort
  keyboard/text input: `HostKeyMapper` (pure) maps Windows VK + tracked Shift/Ctrl/Alt/Meta to
  printable US-layout insertion, text editing (Backspace/Delete/Enter/Tab/arrows/Home/End/
  PageUp/PageDown, Ctrl+A/C/X/V), global Back/Home/Recents/lock/screenshot and volume/media
  actions; `HostTextEditing` computes selection/text edits; the service applies node
  actions/text/selection or `AudioManager` calls and resets held modifiers on session end;
  `AndroidHostInput` delegates `onKey` to the service and `onText` to focused text append; `AndroidHostClipboard` bridges host session clipboard sync to
  `AndroidClipboard` (text, PNG images and copied-file batches; image/file reads cached by clip
  timestamp/URI); `AndroidHostFileReceive` delegates host file receive targets to `AndroidReceiveTargets`
  (MediaStore/legacy Downloads + app-private resumable partials); `HostAudioCapture` captures
  media/game playback via `AudioPlaybackCaptureConfiguration` bound to the host MediaProjection
  with native-rate/mono/stereo format fallbacks, converts/resamples to 48 kHz stereo PCM chunks
  via `HostAudioPcmConverter`, and logs capture start/stop failure metadata; Host tab warns when
  Share system audio is enabled but capture is not active.
  (Android 10+, `RECORD_AUDIO`) into 20 ms 48 kHz stereo PCM chunks, and `HostEngine` broadcasts
  them through a bounded drop-oldest channel to every active session when the opt-in
  `hostShareAudio` setting is enabled (stopped with hosting); `HostUnattended`
  validates/encodes the optional unattended password verifier; `HostScreen` is the Host tab (start permission flow, device ID, code
  and countdown, addresses/relay status, active sessions, settings including the Direct P2P toggle
  which feeds `HostEngine.HostLaunchConfig.enableP2P` and `RelayHostConnection.open`, and the host
  audio toggle) and `DrishtiRoot` shows the global consent dialog. Host settings/device ID live
  in DataStore via `HostRules`; `HostEngine` upgrades relay sessions with
  `upgradeHostRelayToP2P` before `HostHandshake` and labels upgraded sessions Direct P2P, and
  records each established session on end through `SettingsStore.addSessionRecord` as a
  `SessionDirection.Host` row (`hostName` = controller name, route/P2P, view-only, auth mode,
  timestamps/outcome) inside `NonCancellable`. `SessionsScreen` labels host vs controller rows and
  `ConnectScreen` filters its recent list to `SessionDirection.Controller` rows.

## App layers (`dev.drishti.remote`)

```
ui/theme/      Material 3 color schemes, typography, DrishtiTheme (theme mode + dynamic color on Android 12+)
ui/            Drishti root navigation, SettingsViewModel
ui/screens/    Home, Connect, Sessions, Settings, Viewer (video, input, chat, clipboard, file transfer, recording), RecordingPlayerDialog
ui/input/      AndroidKeyMap, AndroidClipboard (text + PNG images), TouchSurface math
data/          Models, AddressBook rules, ConnectRules, SettingsStore: DataStore-backed settings, saved devices, session history, update prefs
transfer/      ContentUriFileSource (progress/cancel + cached resume keys), AndroidReceiveTargets (MediaStore/legacy + resumable partials; finalizing copy uses FileTransferCopy with progress/cancel), TransferFileNames, notifications
recording/    AppRecordings (folder + list), SessionRecordingManager (viewer recording state), RecordingMp4Rules + AndroidRecordingMp4Exporter (VFR/CFR + resolution options), RecordingPlayback (pure player timing), RecordingPlayerController (50 ms ticker + coalesced decode)
audio/         AudioPlayback/AudioFocusManager interfaces, AndroidAudioPlayback (AudioTrack PCM16 stereo), AndroidAudioFocusManager (AudioFocusRequest), SessionAudioController (mute/start/notice/focus/lifecycle state)
host/          HostRuntime, HostEngine, HostScreenCapture (MediaProjection), AndroidHostService + HostStopReceiver, HostAccessibilityService + HostKeyMapper, AndroidHostInput, AndroidHostClipboard, HostAudioCapture, HostKeepAwakeOverlay, HostUnattended
update/        Release checker, WorkManager scheduler, APK downloader/verifier, PackageInstaller (Milestone 4)
```

- Single-activity Compose app (`MainActivity`), edge-to-edge, no XML layouts.
- State hoisting: screens are stateless composables fed by ViewModels; navigation state in the
  root composable.
- Persistence is local only (DataStore). No accounts, analytics or telemetry.
- `SettingsStore` wraps Preferences DataStore (`drishti_settings`) and exposes `Flow<AppSettings>`.
  Small keys hold controller name, theme, dynamic color, stream defaults and update preferences;
  saved devices and session history are stored as JSON lists with unknown-field tolerance, corrupt
  JSON falling back to empty lists, and caps of 50 saved devices / 100 history entries. Secrets are
  never persisted. Unit tests use an in-memory stub `DataStore<Preferences>`.
- `MainActivity` collects settings once and feeds `themeMode` / `dynamicColor` into `DrishtiTheme`;
  `SettingsScreen` edits theme, dynamic color and controller name immediately through the store.

## Security boundaries

- The relay server only sees SRP messages and AES-GCM ciphertext; it cannot derive the one-time
  code, password, or session keys. After a Direct P2P upgrade the relay only participated in UDP
  endpoint reflection and candidate signaling; session packets travel directly over encrypted
  `DRU1` UDP frames with a 64-bit session token, and the transport validates token, source
  endpoint, packet sizes and sequence windows before delivering frames.
- Session keys are derived per connection; counters are never reused across sessions.
- Handshake text frames contain no secrets (SRP public values only).
- Logs must never contain passwords, one-time codes, SRP material, clipboard text, screen content,
  audio PCM or file bytes. Log connection outcomes and error codes only. Host system audio is
  played in memory only and never persisted or written to session recordings.
- The Android app trusts release APKs only after package name, signing certificate, versionCode and
  SHA-256 checks (see `docs/UPDATES.md`).

## Update architecture (Milestone 4, design in `docs/UPDATES.md`)

```
GitHub Releases API -> UpdateChecker -> UpdateRepository (state) -> UpdatesViewModel / UI
                              |
                              v
                    WorkManager periodic work (daily/weekly/monthly/custom N days)
                              |
                              v
                 ApkDownloader (OkHttp + SHA-256) -> ApkInstaller (PackageInstaller)
```

## Relationship to the Windows repo

- Protocol reference: `docs/PROTOCOL.md` here, backed by the Windows repo's `docs/PROTOCOL.md` and
  `src/DrishtiRemote.Core/`.
- Parity tracker and known issues: `docs/WINDOWS-PARITY.md` records which Windows features are
  mirrored (chat, address book, resumable transfers, clipboard images/files, quality/diagnostics,
  logs, updater, local session recording + in-app playback, host system audio playback), what
  remains pending/manual QA, and known Android bugs/limitations.
- Test vectors: `core/src/test` ports the Windows crypto/codec tests and adds an in-memory host
  handshake test that mirrors `SessionHandshake.ConnectAsControllerAsync`.
- When a host-side gap blocks Android, make the smallest fix in the Windows repo as its own commit
  and document it in both repos.
