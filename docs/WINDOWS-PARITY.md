# Windows parity tracker and known issues

The Windows repository (`NaveenKumarYeluri/drishti-remote`, local sibling checkout
`../windows-remote-access-application`) is the protocol source of truth. This file tracks which
Windows features are already mirrored in the Android controller, what is still missing, and known
Android bugs/limitations so the next session can pick up without re-reading the whole Windows app.

Last synced: **2026-12-31**, Windows `main` includes retention controls, right-side viewer pane
(chat + files/shared-file history, pin/hide), file-transfer cancel/progress hardening, reconnect
code formatting and dismissible retry notices, networking refinements (HTTP proxy, P2P failover,
IPv6 polish), manual **Check relay** on Home/Host (no continuous relay retry loop), and live
mid-session failover QA (Windows host + Android 16 controller). Android mirrors failover-close,
reattach recording/failover-listener, `imePadding` keyboard panels and FlowRow stream-controls
scroll fixes (`7dbd3e2`, `d618e60`, `3f02a7a`). Milestone 29 mirrors Android host cancel/dismiss
cleanup and session-resilience fixes; Milestone 30 fixes paused byte parity, clears stale
session transfer UI on disconnect/reconnect, and hardens Android host system-audio capture
(native-rate/mono fallbacks plus 48 kHz stereo conversion, failure logging and UI warning).
Verify the latest CI run with `gh run list --limit 5`.

## How to sync again

1. `git -C ../windows-remote-access-application log --oneline <last-synced-sha>..HEAD` and inspect
   `git -C ../windows-remote-access-application status --short` for uncommitted feature work.
2. Read Windows `AGENTS.md` sections 5.4-5.8, `docs/PROTOCOL.md`, and the changed files under
   `src/DrishtiRemote.Core/Protocol`, `Services/ControllerService.cs`,
   `Services/HostSessionRunner.cs`, and `src/DrishtiRemote.App/ViewModels`.
3. Update `docs/PROTOCOL.md` first when wire formats or limits change, then this file, then open
   small Android commits (`feat(core):`, `feat(app):`, tests, docs) with CI green after each.
4. Record new gaps/bugs here immediately instead of leaving them implicit in code.

## Feature parity matrix

| Windows feature (commit) | Android status | Android commits / notes |
|---|---|---|
| View-only sessions (request, host/controller enforcement, UI badges) | Done | Milestones 2 + 3; chat allowed, input/clipboard text+image/files/transfer blocked in view-only. |
| Resumable file transfers both directions (`7a676fc`) | Done | `853788a`, fixes `5788e76`. `resumeKey` SHA-256 hex, `resumeOffset` seeking, `.drishti-partials` core targets, app-private `filesDir/transfer-partials` Android staging, final unique naming at commit, 14-day pruning, preserve on cancel/teardown, delete on protocol/write errors, viewer resume percentage/toasts. Milestone 10 adds final-copy progress/cancellation (`33e2046` core, `9129751` app); Milestone 11 adds resume-hash progress/cancel and in-memory SAF key cache (`bd9b31e`/`cfb9589` core, `f45c3bb` app). Pending manual QA. |
| Clipboard PNG images (`a7675b5`, part 1) | Done | Core packet kind 5 + `ClipboardRules` (`579feaa`); app read/write PNG <= 12 MiB via cache FileProvider URI, explicit Send phone image / Copy image to phone, auto-sync signature echo suppression (`a2ce60e`). Pending manual QA. |
| Clipboard copied-file batches (`a7675b5`, part 2) | Done (manual QA pending) | Core `820be98`: `FileTransferEngine.send(..., clipboardGroup, clipboardLast)` enforces clipboard limits, host `host_file_start` batches auto-accept without prompts, track 8-file/32 MiB group limits, suppress per-file progress/events and emit `ClipboardFilesReceived` after the last file commits; JVM tests mirror Windows `ClipboardSyncIntegrationTests`. App `cfb0234`, fix `9c3ee4e`: `AndroidClipboard.readFileBatch`/`writeUris` URI-list clipboard support, serialized send queue batches, saved MediaStore/FileProvider locations reported by receive targets, remote clipboard state + "Copy files to phone", auto-sync listener files -> image -> text with `filesSignature` echo suppression, explicit "Send phone clipboard" files-first without coercing file URIs to text, view-only blocking. File names/size limits match Windows; pending manual QA. Green CI run `51725695516` (`7446279`, includes `9c3ee4e`). |
| Encrypted in-session chat (`3d8af09`) | Done | Core `ChatRules` + `chat`/`chatText` + validated `ControllerSession.chatMessages`/`sendChat` (`579feaa`); app ephemeral transcript (max 200, never persisted), unread badge/toast, viewer panel with focus isolation, allowed in view-only (`a8ace0f`). Pending manual QA. |
| Address book groups, favorites, search, filters, custom names, per-device relay URLs (`877500f`) | Done | `d22a4e3`, test fix `45ef492`. Saved device `group` (32 chars), name/relay limits, search across name/target/group/relay URL, All/Favorites/groups/Ungrouped chips, Windows-style sort, edit dialog, connect preserves custom name/group/favorite/relay override. See known differences below. |
| Relay pause mode + error mapping (`82f87a2`, `48b451c`) | Controller side done | Host-side local relay controls are Windows-only. Android `ConnectErrors` maps `relay_paused` to a user message (`5788e76`). |
| Local direct address display (`95b9c87`, `0dbe35e`) | Not applicable | Host-only information on the Windows "This PC" page. |
| Local relay helper / beginner relay guide / bundled relay in release zip (`6445171`, `fb760c4`, `19cc933`) | Not applicable | Android is a controller only; no bundled relay or server controls. |
| Connection quality labels + copyable session diagnostics | Done | `459063f` (run `51723414968`). Core `ConnectionQualityRules` thresholds Excellent <= 40 ms, Good <= 100, Fair <= 200, Poor; viewer stats pill shows the quality label; Diagnostics control writes a plain-text `SessionDiagnostics` report (app version, host, route, auth mode, quality, stream, stats, duration, close reason) to the local clipboard and records `textSignature` so it never echoes to the host. |
| Rotating privacy-safe app logs / export | Done | `93ea1d2`, fix `1c703fc` (run `51724211965`). App-private `filesDir/logs`, 5 files x 512 KB, timestamped single-line UTF-8 entries with control-char flattening and message caps; `AppLog` used for session connect/failure/ended metadata, startup and update lifecycle events; never logs passwords, one-time codes, SRP material, clipboard/chat contents, screen content or file bytes. Settings "Diagnostics & logs" card shows the folder path and exports via SAF `CreateDocument("text/plain")` as `drishti-logs-yyyyMMdd-HHmmss.txt`. |
| Opt-in in-app updater (`aefdfab`, `e0329ac`, `497d0e3`, `bda3c12`, `7f186a3`) | Done (manual release QA pending) | Android Milestone 4: pure `UpdateVersion`/`UpdateRules`/`GitHubReleaseParser` + tests (`7fab65f`); GitHub service, SHA-256 + APK metadata/signer verification, staging cache, PackageInstaller + status receiver, `updates` notifications, WorkManager periodic/catch-up checks + auto-download (`1bf42d1`); Settings Updates card, launch scheduling/wiring, ViewModel tests (`0e08b3f`). Automatic checks now opt-in off by default like Windows. No protocol changes. |
| Session recording (`.drishtirec`) + playback (`2b59a51`, `81a9b00`) | Done (manual QA pending) | Core `856a6f5` (run `51864458524`): exact `DRIREC01` writer/reader, `.part` staging/atomic rename, 500k-frame/4 GiB limits, unique session names, strict corruption validation and Windows error strings, JVM tests. App `4af828a` + fixes `52408a4`, `a9d3f7e`, `6e94cec`, `1ade919`, `76e6f58` (green run `51866166905`): viewer Record/Stop recording (view-only allowed), REC mm:ss indicator, Windows-matching notices/logs, auto-save on session close/dispose; Settings "Recordings" card (newest 50, Refresh, folder path, Play in-app, Share via FileProvider); full-screen Compose player mirroring Windows timing/seek/frame-index rules; JVM tests. Android-host recording (`2863b3f`): Host tab **Record host screen** / **Stop recording** writes captured host JPEG frames to the same `.drishtirec` folder, local-only, auto-saved on hosting stop, listed/playable/exportable in Settings. See deviations below. |
| Recording export + Android-host recording (Milestone 5, `02a5e90` on Windows) | Done (manual QA passed 2027-01-01) | `cfaeaa2` (green run `53072473425`): Settings **Export MP4** per recording using `MediaCodec` H.264 + `MediaMuxer` (`AndroidRecordingMp4Exporter`, pure `RecordingMp4Rules` for dimensions/fps/ARGB->YUV420, injectable `RecordingMp4ExportRunner`), up to 1920 px even dimensions, average constant 1..60 fps, video-only (no audio), `.part` temp cache then SAF `CreateDocument("video/mp4")` copy, progress bar/text + **Cancel export**, status messages and folder-path validation, JVM tests. `b6d459c`/`ec08d12`: **variable-frame-rate** MP4 export by default (original relative frame timestamps with 1 ms minimum step) or constant-rate choice, plus resolution cap chips 1920/1280/720 px re-encoding, passed through `RecordingMp4ExportOptions` (JVM tests for timestamps/options). `2863b3f` adds Android-host recording on top of the shared `.drishtirec`/player/export pipeline (`HostEngine` taps capture frames into `SessionRecordingManager`, Host tab recording card and foreground notification text, auto-save/dispose on host stop/failure, `HostRuntime` state/notice, JVM test). Manual device QA on Android 16 A015 (`0.1.0-dev.180`, 2027-01-01): exported a 61 s recording to a 7.6 MB 864x1920 H.264 MP4 via the SAF picker with Windows reading it as a valid MP4 Video (61 s, 3 fps average); host recording from the Host tab showed `REC 00:04`/`Stop recording`, saved 86 frames (28.9 s) to a valid `.drishtirec` auto-finalized on stop, and appeared in Settings **Recordings**; temp cache/partials cleaned and host stopped afterwards. |
| Host-to-controller system audio (`fa63138`, docs `490fa2f`, Android host Milestone 21 `b409def`, `29b904b`) | Done (manual QA pending) | Controller playback: core `f463b80` `AudioRules`, packet kind 6 decode/`encodeAudio`, `supportsAudio` control/session info (default false, view-only unaffected), `ControllerSession.audioChunks` drop-oldest flow gated on advertised support + JVM tests. App `747587d`, test fix `ae981d6` (green run `51885003778`): `AudioPlayback`/`AndroidAudioPlayback` (`AudioTrack` 48 kHz stereo PCM16, 500 ms buffer, USAGE_MEDIA/MUSIC, volume clamp), `SessionAudioController` (lazy start volume 80, Mute/Unmute volume 0/80 and muted chunks dropped, one-time unavailable notice, stop/dispose lifecycle), `SessionViewModel` wiring, viewer Mute/Unmute button (supported hosts only, view-only allowed) + Toast, `SessionAudioControllerTests` with fake playback. Milestone 12 (`f165d82`, run `51927870552`) adds `AudioFocusManager`/`AndroidAudioFocusManager` (API 26 `AudioFocusRequest`, main-looper callbacks) and `SessionAudioController` focus request/abandon/duck/transient-pause-resume/permanent-loss behavior + 4 JVM tests. Android host Milestone 21 (`b409def` core, `29b904b` app): `HostSession` `audioSupported`/`sendAudio` packet kind 6, `HostAudioCapture` AudioPlaybackCapture via MediaProjection + `RECORD_AUDIO` on Android 10+, Host tab **Share system audio** opt-in (off by default), shared 32-slot drop-oldest broadcast to sessions, view-only allowed, never recorded/logged, Android 9 and older unsupported. Milestone 5 (`f233daf`, `7c91316`; green run `53084483086`): IMA ADPCM compressed host audio (packet kind 7, `AudioAdpcmCodec`, 4:1 vs PCM) negotiated via controller hello `supportsAdpcmAudio` and `session_info.audioCodec`, original PCM fallback for legacy peers, Android host encodes and Android controller decodes to PCM for the existing playback path; JVM codec/packet/host-controller integration tests. See details/deviations below. |
| Direct P2P UDP hole punching (`80d9fd5`, `fd403d9`, `86ccdf2`, docs `42ed555`) | Done (manual QA pending) | Milestone 9: core `c52dc36` (run `51910791768`) adds `UdpReflection` (`DRR1`/`DRA1`), reliable `UdpTransport` (`DRU1`), `P2PNegotiator` (`drishti-p2p:` offer/commit/abort, `DRP1` probes, SHA-256 token, candidates) and `SignalMessage` P2P fields; `38996c8` (run `51912519904`) wires `RelaySession` capability parsing + `ControllerSession.connect` upgrade/fallback before SRP with tests; app `879668d` (run `51912977713`) shows Direct P2P in viewer header, ended overlay, diagnostics and session history (`SessionRecord.p2p`) while preserving relay reconnect target/URL. Networking refinements (Milestone 35, `384401a`): v3 failover offers, retained relay session + `DRF1` replay/dedup mid-session relay fallback, optional HTTP proxy for relay WebSockets, happy-eyeballs IPv6/IPv4 direct TCP and IPv6 direct-address hints. Legacy relays/hosts stay on relay. |
| QR-code pairing (`drishti-pair://v1`), SHA-pinned CI, dependency review, protocol fuzzing | Done (2027-01-02) | Pure-core `PairingLink`/`QrCodeEncoder` (ISO/IEC 18004 byte mode, ECC M, v1–10, Reed-Solomon verified), Host **Show pairing QR** dialog (one-time code opt-in off by default, never includes passwords), Connect **Paste pairing link**, `BROWSABLE` `drishti-pair://v1` deep-link intent filter, SHA-pinned workflows + `dependency-review.yml` + `dependabot.yml`, `ProtocolFuzzTests`, and `VideoFramePacket.tryDecode` JPEG format check parity fix. |
| Multi-viewer polish & accent color presets (Milestone 7) | Done (2027-01-02) | Per-session **Disconnect** (`HostEngine.disconnectSession` / `AndroidHostService.disconnectSession`), live viewer-count `notice` messages on multi-viewer join/leave, and persisted Bharatiya `AccentColor` presets (`Neel`/`Aasmani`/`Firozi`/`Panna`/`Gulab`/`Kesari`) in Settings → Appearance when Dynamic color is off or on Android 11 and older (legacy English names alias cleanly). |
| MP4 export quality presets & localization foundation (Milestones 5 & 7) | Done (2027-01-02) | `RecordingExportQuality` (`Compact`/`Balanced`/`High` H.264 bitrate scaling) in `RecordingMp4Rules`/`AndroidRecordingMp4Exporter`/Settings Recordings card, plus zero-dependency `AppStrings` catalog (`System`/`English`/`Hindi`, expanded with core session/action/dialog keys) persisted in `SettingsStore` and applied to `DrishtiRoot` navigation labels and core `HostScreen`/`ConnectScreen`/`SettingsScreen` controls. |
| Opt-in host microphone sharing & playback (Milestone 8) | Done (2027-01-02) | Separate packet kinds `MicrophoneAudio` (8, PCM) / `MicrophoneAudioAdpcm` (9, ADPCM) + `session_info.supportsMicrophone`; `HostMicrophoneCapture`, `FOREGROUND_SERVICE_MICROPHONE` (enabled only when opted in + `RECORD_AUDIO` granted), Host tab opt-in toggle & live privacy indicator/notification; never recorded or logged, available in view-only. Windows host mirrors opt-in capture (`ShareMicrophone`, `WindowsMicrophoneCapture`), and Android controller adds `ControllerSession.microphoneChunks`, independent `SessionViewModel.microphoneState`/`toggleMicrophoneMute()`, and viewer **Mic live / Mic muted** button. |
| Android host MVP (Android-specific extension, not a Windows controller feature) | Done (manual QA pending) | Milestone 13: core `29230e7` + fixes `88bc25d`/`8a77a6b`/`ed248ec` adds `HostHandshake`, `HostSession`, `HostTcpServer`, `LanDiscoveryAnnouncer`, `RelayHostConnection`/`RelayHostSessionTransport` with `HostIntegrationTests` + `HostTransportTests`; app `9a514c2` + fix `9cfe010` (green run `52030103689`) adds `host/` foreground service, MediaProjection capture, AccessibilityService gesture/text input, relay/direct/LAN hosting, Host tab UI/consent dialog, DataStore host settings/9-digit device ID and `HostRulesTests` (3). Milestone 15 (`abbe42c`, `9a1643a`) adds plain-text host clipboard sync both directions, and
Milestone 16 (`254159e`, `a297086`) adds PNG image host clipboard sync both directions
(`HostClipboardSink`, `AndroidHostClipboard`, `session_info.supportsClipboard=true` except
view-only; image reads cached by clip timestamp/URI); Milestone 17 (`c6e7e4f`, `226d178`, test fix
`fa4dfc2`) adds an optional unattended password (stored salted SRP verifier; password auth skips
approval); Milestone 18 (`3824c80`, `968dc9d`) receives controller file transfers into
`Downloads/DrishtiRemote` (`supportsFileTransfer=true` when not view-only, resumable 2 GiB cap,
`file_accept`/`file_done`, view-only rejection); Milestone 19 (`020e1db`, `983cc37`/`fbad17d`)
adds host -> controller **Send file** per active session (SAF picker, progress/cancel, resumable,
view-only hidden/blocked); Milestone 20 (`55cd14e`, `19ae82f`) adds copied-file clipboard batches
both directions (snapshot precedence files → image → text, `host_file_start`/`file_start`
`clipboardGroup`/`clipboardLast`, ≤8 files/≤16 MiB each/≤32 MiB total, apply on final file,
echo suppression, view-only blocked); Android host system audio sharing (Milestone 21: Host tab
**Share system audio** off by default, Android 10+ `RECORD_AUDIO` playback capture via
MediaProjection, 48 kHz stereo PCM packet kind 6, `supportsAudio` only while capture active,
view-only allowed, never recorded/logged; Android 9 and older show a disabled note); Android host
Direct P2P relay→UDP upgrade (Milestone 22: Host tab toggle **Direct P2P (UDP hole punching)** on
by default, `register.supportsP2P`, host-side negotiation before SRP, active sessions/consent
"Direct P2P", clean relay fallback, IPv4/IPv6 multi-port candidates, retained relay and `DRF1`
mid-session failover in Milestone 35, optional HTTP proxy for relay WebSockets, happy-eyeballs
IPv6/IPv4 direct TCP). See details below. |

## Feature details and follow-ups

### Clipboard copied files implementation notes

- `ClipboardRules`: `MAX_FILES = 8`, `MAX_FILE_BYTES = 16 MiB`, `MAX_FILES_TOTAL_BYTES = 32 MiB`,
  `validateFileCandidates`, `tryValidateLocalFiles`, `filesSignature`; `ControlMessage` carries
  `clipboardGroup`/`clipboardLast` (`ClipboardRulesTests` covers validation/signatures).
- Engine (`820be98`): sending a clipboard batch includes `clipboardGroup`/`clipboardLast` only on
  `file_start`, suppresses per-file progress/completion/cancel/failure events, and rejects an
  all-zero group or files over 16 MiB. Receiving validates the GUID and per-file/group limits,
  auto-accepts without emitting `FileTransferOffer`/pending offer, suppresses per-file events, and
  emits `ClipboardFilesReceived(locations)` once after the final file commits; reject/cancel/fail
  clear the group without deleting earlier saved files. Tests in `FileTransferEngineTests`.
- App (`cfb0234`, `9c3ee4e`): local clipboard snapshots prefer `content://` file URIs (validated
  via `ClipboardRules`) then images then text; explicit "Send phone clipboard" also sends files
  first and plain-text reads skip URI-only items so copied file bytes are never coerced to text.
  Send queue items carry whole batches with one group UUID so files transfer serially and failures
  stop the rest of that batch with one "Clipboard files not synced: ..." notice. Receive targets expose saved locations (MediaStore
  `content://media/.../downloads/...` on API 29+, cache/external FileProvider URIs on API 26-28),
  `SessionViewModel` stores `remoteClipboardFiles` and emits `clipboardFilesEvents`, and the viewer
  applies a URI-list `ClipData` (with `text/uri-list` + file MIME types) when auto-sync is on or via
  "Copy files to phone", recording `filesSignature` to suppress echo. Auto-sync listens only while
  the viewer is in the foreground (Android 10+ background clipboard read restriction) and remains
  opt-in. View-only blocks sending/receiving clipboard files like other clipboard formats.

### Session recording implementation notes (Windows `2b59a51` / `81a9b00`)

- Format (shared with Windows, no wire protocol): `.drishtirec` magic `DRIREC01`, metadata record 0
  (`int32` LE JSON length + camelCase JSON `{format:1, appVersion, hostName, startedUtc}`), frame
  records 1 (`int64` LE timestampMs, `int32` LE width/height/length, JPEG), footer record 2
  (`int64` LE endedUtcMs, `int64` LE durationMs, `int32` LE frameCount). Effective duration =
  max(footer duration, last frame timestamp). `.part` staging then atomic rename; no-frame/failed
  stops delete `.part`; 500,000 frames / 4 GiB writer limits (writer reserves 24 footer bytes);
  reader accepts up to 4 GiB + 1 MiB and validates magic, metadata, monotonic timestamps, frame
  headers, footer count/duration and no trailing bytes. Error strings match Windows.
- Android recorder: `SessionRecordingManager` writes only received JPEG video frames
  (`format == FORMAT_JPEG`, non-empty, valid 1..65535 dimensions) off the main collector; chat,
  clipboard and file-transfer data are never written. Allowed in view-only sessions, never
  announced to the host. Auto-stops on session close (`handleClosed`) and finalizes synchronously
  in `onCleared`/`dispose`. Logs only "Recording started.", "Recording saved (n frames).",
  "Recording stopped with no frames.", "Could not start recording.", "Recording failed: ...";
  notices match Windows ("Recording started: path", "Recording saved: path", "Recording stopped
  at the maximum length: path", "Recording stopped ? no video frames were captured.", "Recording
  failed: error", "Could not start recording. Check the recordings folder and try again.").
- Android storage: app-specific external
  `Android/data/dev.drishti.remote/files/Movies/DrishtiRemote/Recordings` via
  `getExternalFilesDir(Environment.DIRECTORY_MOVIES)` + `DrishtiRemote/Recordings` (fallback
  app-private `filesDir/recordings`), so no storage permission is needed. Files are unencrypted
  and are removed when the app is uninstalled.
- Android playback: full-screen Compose dialog `RecordingPlayerDialog` backed by pure
  `RecordingPlayback` (50 ms ticker clamped 0..1000 ms, Play/Pause, restart at end, clamped seek,
  binary-search frame index for latest timestamp <= position) and `RecordingPlayerController`
  (frame-coalesced background JPEG decode, stops ticker/clears frame on close). Title
  `Recording ? <filename>`, header `hostName` or "Session recording", subtitle
  `<yyyy-MM-dd HH:mm> ? <frames> frames ? <m:ss>`, frame info `W?H`, position
  `<m:ss> / <m:ss>`.
- Android recordings list: `RecordingsList.load(directory, limit)` keeps valid summaries only,
  sorts `startedUtc` descending then filename descending (case-insensitive), returns the latest
  configured `recordingListLimit` rows (default 10, 1–500; 5/10/25 chips plus a custom field in
  Settings) plus the total count so older files stay in the folder; row detail
  `<hostName> ? <startedText> ? <sizeText>` or `<startedText> ? <sizeText>` when host is blank;
  missing directory is empty; read errors show "Could not read the recordings folder.".
- Parity differences: Windows has an "Open recordings folder" button; Android shows the folder
  path and provides per-recording **Share** via FileProvider (`ACTION_SEND` with a narrow
  FileProvider grant) because app-specific external folders are not browsable through a standard
  file-manager intent on scoped storage; older files beyond the configured list limit stay in
  the folder. Android has in-app confirmed Delete; playback is an in-app dialog rather than a
  separate Windows window; errors report the same friendly messages.
- Logs deletion: the Android Diagnostics & logs card shows stored file count/size and supports
  delete older than N days (`RotatingLog.deleteOlderThan` deletes older rotated files and trims
  older active lines by timestamp), keep only the latest N files, delete all, or delete one file
  after confirmation, matching the Windows Logs page.

### Host system audio implementation notes (Windows `fa63138` / `490fa2f`)

- Wire format: packet kind 6, raw PCM 48 kHz, 16-bit signed little-endian stereo (`FrameBytes` = 4),
  20 ms `ChunkBytes` = 3840, `MaxChunkBytes` = 16 KiB, volume 0..100 default 80; no
  controller -> host audio. `AudioRules.isValidChunk`/`SessionPacketCodec` drop empty, misaligned
  and oversized packets without failing the session. `session_info.supportsAudio` is absent/false
  unless the Windows host enabled **Share system audio** and capture started; legacy hosts stay
  silent. View-only does not disable audio (`supportsAudio = sessionInfo.supportsAudio ?: false`).
- Core (`f463b80`): `ControllerSession.audioChunks` is a `MutableSharedFlow(extraBufferCapacity = 64,
  DROP_OLDEST)` emitted only when `info.supportsAudio`; tests cover delivery in view-only and
  ignoring chunks when unadvertised.
- App (`747587d`, `ae981d6`): `AndroidAudioPlayback` builds a streaming `AudioTrack`
  (`USAGE_MEDIA`/`CONTENT_TYPE_MUSIC`, `CHANNEL_OUT_STEREO`, `ENCODING_PCM_16BIT`, buffer
  `max(minBufferSize, 500 ms)`, `WRITE_NON_BLOCKING`, volume `clamped / 100f`, best-effort
  exception handling). `SessionAudioController` mirrors Windows viewer behavior: playback starts
  lazily on the first valid chunk at volume 80, starts only when unmuted, Mute sets volume 0 and
  drops chunks, Unmute restores 80, invalid chunks are ignored, a failed start emits
  `Audio playback is unavailable on this PC.` once and ignores later chunks for that session, and
  playback stops on session close and disposes once in `onCleared`.
- UI: viewer top bar shows `Mute`/`Unmute` only when `audioState.isSupported`, with TalkBack
  descriptions `Mute/Unmute the remote PC's system audio`; button is present in view-only sessions.
  Notices use the existing Toast stream (`audioMessages`).
- Privacy: PCM exists only in memory; audio is never written to `.drishtirec` recordings, logs,
  clipboard or diagnostics, and no microphone permission was added.
- Parity differences: Android uses `AudioTrack` with `USAGE_MEDIA` (the OS media volume and audio
  routing apply); there is no in-app volume slider (same 0/80 toggle as Windows), no audio-focus
  ducking/pause handling or output-device picker yet, and hardware playback is not JVM-tested
  (`AndroidAudioPlayback` needs on-device QA; controller logic is covered by
  `SessionAudioControllerTests`). Windows' host capture/converter (NAudio/WASAPI) is host-only and
  not applicable to the Android controller.

### Other follow-ups from Windows

- Host chat has an unread count and ephemeral transcript; Android matches the controller side.
  Android does not need host-side transcript storage.
- Updater parity note: Android's manual "Check now" runs in the ViewModel with immediate status
  and download-in-UI; WorkManager handles opt-in background checks/auto-downloads. Windows checks
  at startup + hourly timer. Re-check whether Windows adds a "check on app start" behavior when
  auto checks are off (Android currently follows Windows: no background check when opt-in off).
- Windows changes through `81a9b00` make `ViewerViewModel` clipboard access injectable and add UI
  dispatcher/view-model test harness files plus the session-recording/playback view models; re-check
  them on the next sync for new viewer behavior or clipboard edge cases. Windows `fa63138`
  additionally makes audio playback injectable (`IAudioPlayback`) and adds host audio capture; the
  controller side is mirrored in Milestone 7.
- Windows `80d9fd5` / `fd403d9` / `86ccdf2` / docs `42ed555` (Direct P2P UDP hole punching + server
  UDP reflection) are mirrored on Android in Milestone 9 (commits `c52dc36`, `38996c8`,
  `879668d`). See the Direct P2P implementation notes below for details and remaining
  cross-network QA.
- Android Milestone 8 polish (after the last Windows sync, Android-only):
  - `acd6970`: Settings Recordings **Delete** action with confirmation dialog, canonical
    recordings-folder path check, "Recording deleted." / "Could not delete the recording." status,
    and tests.
  - `1216435`: saved-device ids no longer include the relay URL (`relay:<deviceId>`,
    `direct:<host>:<port>`); legacy ids migrate and duplicate rows merge when settings load.
  - `1cbb45c`: sending files of 8 MiB or more shows a "Preparing <name>..." notice while the
    resume hash is computed.
  - Milestone 10 resumable final-copy progress/cancellation: core `33e2046` (run `51916523519`)
    adds `FileTransferProgress.finalizing`, `FileTransferTarget.commitWithProgress`,
    `FileTransferCopy`, `FileTransferCanceledException`, immediate `cancelReceive` flagging and
    finalizing progress/cancel handling in `FileTransferEngine`; app `9129751` (run
    `51916989154`) wires the Android receive target copy, viewer "Finishing" card and notification
    title through `FileTransferCopy`. Residual temporary disk duplication and MediaStore staging
    remain tracked in known limitation #1.
  - Milestone 11 resume-hash progress/cancellation/cache: core `bd9b31e` + fix `cfb9589` (run
    `51923546388`) adds `FileTransferProgress.preparing`, `FileTransferHash.computeResumeKey`,
    `ResumeKeyCache`, `FileTransferSource.computeResumeKeyWithProgress`, and preparing
    progress/cancel handling in `FileTransferEngine.send`; app `f45c3bb` (run `51923963437`)
    wires `ContentUriFileSource` (progress, cancellation, memory LRU cache keyed by URI + size +
    last-modified) and viewer/notification "Preparing" states. Providers without a positive
    timestamp and process-restart persistence remain tracked in known limitation #2.
  - Milestone 12 audio-focus handling: app `f165d82` (run `51927870552`) adds
    `AudioFocusChange`/`AudioFocusManager`/`NoOpAudioFocusManager`,
    `AndroidAudioFocusManager` (API 26 `AudioFocusRequest`, main-looper callbacks),
    `SessionAudioController` focus request/abandon/duck/transient-pause-resume/permanent-loss
    behavior, injectable `SessionViewModel.audioFocus` seam, and 4 new
    `SessionAudioControllerTests`. Permanent focus loss requires Mute -> Unmute (or reconnect) to
    resume; on-device focus callbacks still need manual QA (see audio limitations).
  - Milestone 13 Android host MVP (Android-specific): core `HostHandshake` (SRP host side,
    one-time code, consent callback, `accepted`/`rejected`, view-only), `HostSession`
    (`session_info` for platform android with clipboard/file/audio false; ping/pong, set_stream,
    select_display, mouse/key/text input blocked in view-only, chat callback, file_start
    rejection, outbound JPEG frames), `HostTcpServer`, `LanDiscoveryAnnouncer`, `RelayHost`
    (`/ws/host` registration, `incoming`, per-session transport, `close_session`, reconnect
    handled in app). App `host/` adds `HostScreenCapture` (MediaProjection foreground capture
    capped at 1280 px longest side, JPEG config from set_stream), `HostAccessibilityService` +
    `AndroidHostInput` (tap/swipe/long-press/wheel/Back/Home/Recents/best-effort text),
    `HostEngine` (rotating 5-min OTP, direct/LAN/relay, consent 60 s, frame broadcast, active
    sessions), `HostRuntime` + `AndroidHostService` foreground `mediaProjection` service with
    Stop notification action, `HostScreen` Host tab + global consent dialog, DataStore host
    settings/device ID and `HostRules`. Green run `52030103689` on `9cfe010` (core tests, debug
    APK, app unit tests, lint, unsigned R8). Host limitations (no unattended password, no host
    clipboard/file/audio, no host P2P, gesture-only input, no controller host history) are
    tracked in known limitation #11 and the QA checklist. Manual device QA pending.

### Direct P2P implementation notes (Windows `80d9fd5` / `fd403d9` / `86ccdf2` / docs `42ed555`)

- Wire compatibility (Android matches Windows exactly; current version 2 adds IPv6 + multiple candidate ports):
  `UdpReflection` sends 20-byte `DRR1` + 16-byte nonce and parses 26-byte `DRA1` IPv4 or 38-byte
  `DRA6` IPv6 observed endpoint/port responses. `UdpTransport` uses
  `DRU1` datagrams <= 1200 bytes, 16-byte header, 28-byte data header (seq/messageId/fragment
  index/fragment count), 36-byte ACK (cumulative seq + 128-bit SACK), 180 ms initial RTO backing
  off to 1 s, 128 in-flight fragments, 64-message reorder window, 32 MiB buffered cap, keepalive
  and idle timeout, `bye` close. `P2PNegotiator` binds up to two sockets per available family,
  exchanges `drishti-p2p:` JSON offers (`version:2`, hex nonce, up to 8 public/local IPv4/IPv6
  candidates), derives the 64-bit token `SHA-256("drishti/p2p/v1" || hostNonce ||
  controllerNonce)[0..8]`, probes with 15-byte `DRP2` `P`/`A` packets (socket ids) every 70 ms,
  selects an acked socket pair, commits `{socket, peerSocket}` with host-authoritative convergence
  (35 ms grace), or aborts and waits for the peer abort (600 ms) before falling back; any
  non-P2P frames consumed during negotiation are replayed via `ReplayTransport`. Version 1 peers
  use 13-byte `DRP1` probes and plain commits over one IPv4-preferred socket.
- Signaling: `connect` carries `supportsP2P: true`; `session_created` supplies optional `p2p` and
  `udpPort`. P2P is attempted only for relay routes when both the server advertised P2P with a valid
  UDP port and `RelaySession.supportsP2P` is true; `ControllerSession.connect(enableP2P = true,
  p2pTimeoutMs = 3000)` performs the upgrade before SRP, closes the relay on success and owns the
  resulting `UdpTransport` (`TransportKind.DirectUdp`) for the session. Failed negotiation falls
  back to relay with no user-visible error; legacy servers/controllers that omit the optional
  fields keep working unchanged.
- Core/app layout: `UdpReflection.kt`, `UdpTransport.kt`, `P2PNegotiator.kt` in `core/transport`
  (with `SignalMessage` fields and `P2PRelayEndpoint` on `RelaySession`);
  `ControllerSession` imports the negotiator; `SessionUiState.Connected/Closed` carry
  `transportKind`, `SessionViewModel` logs and labels Direct P2P (`Direct P2P • <target>`), stores
  `SessionRecord.p2p = true` for history, and diagnostics report `Direct P2P connection`;
  `ViewerScreen` ended overlay and `SessionsScreen` show Direct P2P via `SessionFormat.routeLabel`.
- Tests: `UdpReflectionTests` (6), `UdpTransportTests` (11), `P2PNegotiatorTests` (3),
  `P2PSessionTests` (3: loopback upgrade + full handshake/ping over `DirectUdp`, relay fallback
  when the server does not advertise P2P, relay fallback when P2P is disabled) and
  `SessionFormatTests.routeLabelsShowDirectP2PForHolePunchedSessions`. Green CI runs:
  `51910791768` (core, `c52dc36`), `51912519904` (session upgrade, `38996c8`),
  `51912977713` (app labels/history, `879668d`) — core tests, debug APK, app unit tests, lint and
  unsigned R8 release check.
- Limits: IPv6 and multi-port candidate gathering (2 ports per family) are implemented; networking
  refinements (Milestone 35) add v3 failover offers, retained relay session + `DRF1` mid-session
  replay/dedup fallback, optional HTTP/HTTPS proxy for relay WebSockets, and happy-eyeballs
  IPv6/IPv4 direct TCP. P2P depends on the
  relay server exposing its UDP reflector port (`DRISHTI_UDP_PORT` / published `47800/udp`) and
  the Windows host keeping **Direct peer-to-peer** enabled. Symmetric NAT or UDP-blocked networks
  simply stay on the relay.

## Known Android bugs / limitations

1. **Resumable final copy still duplicates disk space (progress/cancel added in Milestone 10)**:
   `ResumableAndroidTarget.commitWithProgress` now copies the app-private partial into
   MediaStore/Downloads (or the legacy file) in 64 KiB chunks, reports `finalizing` progress
   ("Finishing" in the viewer card and "Finishing download" in the notification) and polls
   cancellation between chunks; cancel/error aborts the pending destination while preserving a
   resumable partial. Milestone 11 added resume-hash progress/cancel and caching for sending.
   The copy still needs temporary space for both the partial and final file, and MediaStore
   pending entries are not yet used as the staging destination itself. Future: stream network
   chunks into the MediaStore pending entry while mirroring the resumable partial, or
   rename/reuse where the platform allows; also verify very large copies against the Windows
   host's 30 s `host_file_done` wait.
2. **Resume hashing requires a full pre-offer read (progress/cancel/cache added in Milestone 11)**:
   `FileTransferSource.computeResumeKeyWithProgress` now hashes in 64 KiB chunks with bounded
   progress ("Preparing" in the viewer card/notification, or the >= 8 MiB toast), can be canceled
   from the viewer or notification before `file_start` is sent, and `ContentUriFileSource` caches
   the SHA-256 key in a process-wide 32-entry in-memory LRU keyed by URI + size + last-modified
   timestamp. The source is still read once before the first offer; providers that do not expose
   a positive last-modified timestamp always re-hash, and the cache does not persist across
   process restarts. Future: persist hashes safely keyed by document metadata if a provider offers
   a stable revision.
3. **Clipboard file copy URI grants**: clipboard copied files received from the host are published
   back with their saved MediaStore download URIs (API 29+) or external-storage FileProvider URIs
   (API 26-28, requires `file_paths.xml` `<external-path name="downloads" path="Download/DrishtiRemote/">`).
   On some Android versions other apps pasting a MediaStore download URI may still need storage or
   MediaStore access; verify on-device during clipboard file QA. Received clipboard-file failures
   are intentionally silent after the group is cleared (matching Windows); the partial file is
   deleted and later files in the batch are not applied.
4. **Android 8-9 receive permission**: API 26-28 requires `WRITE_EXTERNAL_STORAGE` granted at
   accept time; denial leaves the offer unaccepted (timeout/decline). Consider an app-specific
   Downloads fallback or a clearer error if permission is permanently denied. API 29+ needs no
   storage permission.
5. **LAN route stored alongside Direct**: Android's `ConnectionRoute.Lan` saved rows sort and
   look up like Direct rows; Windows only has relay/direct. Milestone 8 canonicalizes saved-device
   ids to `direct:<host>:<port>` for both routes and merges duplicates, so editing/reconnecting
   no longer creates parallel rows.
6. **Viewer top bar crowding (improved)**: host info + Keys + Chat + Disconnect now wraps into a
   compact two-row layout below 480 dp width with a horizontally scrollable action row, and the
   host labels ellipsize; panels are width-capped on tablets. A future overflow menu could
   replace the buttons entirely on phones.
7. **Transfer notice stream reused for chat**: `SessionViewModel.transferMessages` now emits both
   transfer results, clipboard-file failure notices and "New chat message from ..." notices;
   rename/split to `notices` when touching that code to avoid confusion.
8. **Clipboard auto-sync relies on foreground clipboard access**: Android 10+ restricts
   background clipboard reads; the listener only works while the viewer is active, which matches
   the app's foreground-only session model. File snapshots and image reading/PNG re-encoding run
   on `Dispatchers.IO`; very large source images (>64 MiB) or batches outside clipboard limits are
   skipped (and fall through to image/text like Windows).
9. **No lint/test coverage for AndroidReceiveTargets / AndroidClipboard**: these depend on
   Android framework APIs (MediaStore, FileProvider, Bitmap). Pure helpers
   (`TransferFileNames`, `ClipboardRules`, `ChatRules`, `AddressBookRules`, engine, protocol) are
   JVM-tested; device/instrumentation QA is still required for MediaStore/legacy paths,
   FileProvider URI grants and clipboard images/files.
10. **Direct P2P cross-network QA pending**: JVM/loopback tests cover UDP reflection, reliable UDP
    transport, negotiation abort/fallback, controller and Android host relay→DirectUdp upgrades,
    but real carrier/office NATs, symmetric NAT, firewall prompt behavior and simultaneous
    bidirectional traffic over a mobile network still need manual testing on a phone with the
    Windows/Android host and a relay advertising `udpPort`. IPv6 and multi-port candidates are
    implemented; Milestone 35 adds mid-session `DRF1` replay/dedup relay fallback (retained relay
    session), optional HTTP/HTTPS proxy for relay WebSockets, and happy-eyeballs IPv6/IPv4 direct
    TCP. Live UDP-only failover QA (2026-12-31) passed with Windows host + Android 16 controller on
    NetBird; public carrier-NAT/public-relay Drishti P2P still needs a public testbed. `ControllerSession.connect`
    and the Android host each add up to `p2pTimeoutMs` / `HOST_P2P_TIMEOUT_MS` (3 s) before falling
    back when hole punching is impossible.
11. **Android host MVP limitations**: attended one-time-code sessions require approval; optional
    unattended password auth is available when a password verifier is set in the Host tab
    (password connections skip approval, missing verifier gets `unattended_disabled`);
    host advertises `supportsClipboard=true` for **plain text, PNG images (≤12 MiB) and copied-file
    batches (≤8 files, ≤16 MiB each, ≤32 MiB total; files → image → text)** — Android 10+ blocks
    background clipboard reads so host polling works only while the app is foreground (image and
    file reads cached by clip timestamp/URI); host receives controller file transfers (regular
    files prompt Accept/Decline in the global Android dialog for up to 60 s, with an
    auto-accept-for-session option or global Host setting; clipboard batches
    auto-accept) into `Downloads/DrishtiRemote`
    when `fileReceiver` is configured and not view-only (`supportsFileTransfer=true` except
    view-only, resumable partials in app-private `filesDir/transfer-partials`, 2 GiB cap, unique
    final names via MediaStore on Android 10+ or legacy Downloads after storage permission on
    Android 8-9); controller clipboard file batches are applied to the Android clipboard as a URI
    list only after the final file commits (`filesSignature` echo suppression); host sends
    regular files to the connected controller from the Host tab
    (**Send file to <controller>** SAF picker -> `host_file_start` with SHA-256 `resumeKey` ->
    `host_file_accept {fileName, resumeOffset}` -> chunks -> `host_file_complete` ->
    `host_file_done`/`host_file_error`, progress with bytes/total, Pause/Resume, Cancel and Retry,
    2 GiB cap, one active send at a time, hidden and blocked in view-only); host chat replies
    (`HostSession.sendChat`, HostScreen Chat dialog, ephemeral HostRuntime transcript/unread,
    own bubbles right/incoming left); controller background continuity via
    `ControllerSessionHolder` reattach; reconnect auth-failure code/password prompt; video-frame
    collection isolated in `RemoteVideoSurface`; and host clipboard copied files are sent as a
    `host_file_start` clipboard batch with `clipboardGroup`/`clipboardLast` automatically while
    the host clipboard poller sees a change (or on `clipboard_get`); host system audio sharing is
    opt-in off by default (Android 10+ only, needs `RECORD_AUDIO`, advertised via
    `session_info.supportsAudio=true` only while AudioPlaybackCapture started; captures
    media/game playback, never the microphone, works in view-only, never logged/recorded; Android
    9 and older report unsupported); host Direct P2P relay→UDP upgrade is available with the
    Host tab **Direct P2P (UDP hole punching)** toggle on by default
    (`register.supportsP2P=true`, `incoming.p2p`/`udpPort`, host-side offer/probe/commit before
    SRP, relay transport kept open on success for failover-capable peers, active session/consent
    logs show "Direct P2P"; fallback to relay on failure; IPv4/IPv6 multi-port candidates,
    mid-session `DRF1` relay failover (Milestone 35), and optional HTTP/HTTPS relay proxy Settings);
    host session
    history records each established controller session into the shared local Sessions list
    (Milestone 23: Host session rows with controller name, route/P2P, view-only, auth mode,
    duration, outcome; Connect recent list shows controller sessions only); controller
    host-side `host_file_*` receiving works as in Windows;
    screen capture uses a configurable longest-side cap (1280/1920/2560, default 1920) and
    handles rotation/display-size changes by resizing the VirtualDisplay and re-announcing
    `session_info` (controllers refresh display choices live, preserving selection), so rotation
    updates are announced; input relies on AccessibilityService
    gestures (tap/swipe, right-click long press, wheel swipes, best-effort text append on focused
    append on focused editable fields; no raw key injection), so it does nothing until the user
    enables Accessibility; controller chat only updates a transient Host status line; host
    sessions are recorded in the local Sessions list as Host session rows (controller name, route,
    P2P, view-only, auth mode, duration, outcome; shared 100-entry cap; no frame/byte stats; Connect
    recent list only offers controller sessions for reconnect); input now covers raw key controls
    best-effort via Accessibility (Milestone 24 `f92e115`/`3580d0f`): printable US-layout text
    insertion, Backspace/Delete/Enter/Tab/arrows/Home/End/PageUp/PageDown editing on focused
    editable fields, Ctrl+A/C/X/V clipboard shortcuts, global Back/Home/Recents/lock/screenshot,
    volume/media keys; secure fields or apps blocking accessibility editing may ignore edits, and
    no root/IME key injection exists; consent requires the app UI (60 s
    timeout while backgrounded); Android 14+ requires the foreground media-projection service
    order implemented in `AndroidHostService` and still needs real-device verification.

### Audio limitations (Android)

- Host-to-controller only and host opt-in: audio plays only when a Windows host or an Android 10+
  host with **Share system audio** enabled advertises `supportsAudio`. The Android host uses
  `AudioPlaybackCaptureConfiguration` bound to its MediaProjection (`RECORD_AUDIO` permission,
  opt-in off by default); it captures media/game/unknown playback, not the microphone, and apps
  that disallow capture (DRM/protected audio) stay silent. Android 9 and older cannot share host
  audio and show a disabled note. Microphone capture, compressed codecs, controller -> host audio
  and device selection are not implemented. Manual QA pending for Android host audio capture,
  permission denial/grant, restart-to-apply, multiple controllers and Mute/Unmute.
- Playback uses `AudioTrack` `USAGE_MEDIA` with a 500 ms buffer and non-blocking writes; underruns
  or bursts drop/skip silently. Milestone 12 (`f165d82`, run `51927870552`) adds API 26
  `AudioFocusRequest` handling: can-duck lowers volume to 16 (20% of default) and restores on
  gain; transient loss pauses/stops playback and resumes on gain; permanent loss pauses and
  abandons focus until the user toggles Mute -> Unmute or reconnects; focus denial drops chunks
  without hammering the AudioManager; muting abandons focus and unmuting re-requests it. There is
  still no delayed focus gain and no volume slider beyond Mute/Unmute (0/80, matching Windows).
- `AndroidAudioPlayback`/`AndroidAudioFocusManager` depend on Android framework APIs and are
  covered only by build/lint plus controller JVM tests; on-device audio output, audio-focus
  callbacks and the one-time unavailable notice still need manual QA. Audio is never recorded in
  `.drishtirec` files.

### Recording limitations (Android)

- Recordings are unencrypted local `.drishtirec` video-only files in app-specific external
  storage; they are removed on uninstall and can be played, shared, deleted (with confirmation)
  or exported to MP4 from Settings. There is still no open-folder action. MP4 export is
  video-only (no audio) and re-encodes raw JPEG frames with H.264 via `MediaCodec`; the device must
  have an H.264 encoder, dimensions are capped at the selected longest side (1920/1280/720 px) and
  rounded to even numbers, average frame rate 1..60 fps is used for encoder configuration while
  frame timestamps preserve the recording's variable spacing by default (or the constant-rate
  choice), and exporting temporarily stages a `.part` file in the app cache before copying to the
  user-picked SAF URI. Export runs on a background coroutine with progress/Cancel; a canceled or
  failed export removes the temp file and leaves the recording and any existing destination
  untouched.
- Only video frames with JPEG format are recorded (the Windows host sends JPEG frames; Android
  host recording taps its own captured JPEG frames before broadcast and works even with no
  controller connected). Audio is never captured or exported. Android-host recording is local
  only, never announced to controllers, and finalizes when hosting stops or the host engine is
  disposed. Recording finalization on process death (`onCleared` is best-effort) can leave an
  orphaned `.part` file, matching Windows crash behavior. MP4 export and host recording were
  verified on Android 16 A015 on 2027-01-01 (playable 864x1920 H.264 MP4 recognized by Windows,
  and a host recording that saved 86 frames and appeared in Settings), with MediaCodec encoder
  availability, long recordings, SAF copy and external-player playback covered by that smoke QA.
- The player decodes frames on demand with BitmapFactory and keeps one frame in memory; very large
  resolutions use corresponding memory, and playback does not loop automatically.

## Cross-network testing (NetBird)

- Topology: Windows laptop on one mobile hotspot and Android 16 on mobile data (different
  networks, both behind carrier NAT) joined through a NetBird mesh network (Windows NetBird client
  + F-Droid **JetBird** with management server URL `https://api.netbird.io`, a setup key from the
  NetBird dashboard, and Android VPN permission). Android 9 and the laptop share the same LAN and
  use direct TCP `47821` without NetBird.
- NetBird setup: onboarding **Peer-to-Peer Network**; Windows `netbird status --ipv4` gives the
  host address (ignore `/16`); allow inbound TCP `47821` from `100.64.0.0/10`; connect in Drishti
  with **Connect -> Direct** and `<Windows NetBird IP>:47821` (or the reverse: Android **Host**
  tab -> Windows **Connect -> Direct** to `<phone NetBird IP>:47821`).
- Keep-awake / sleep: while the Android host is hosting, its foreground service holds a partial
  wake lock so CPU and network stay alive when the screen sleeps; an active Android viewer
  session keeps the screen on via `FLAG_KEEP_SCREEN_ON`. **Android 15 QPR1+ / Android 16 OS
  policy:** locking the phone or pressing the power button makes the system automatically stop
  MediaProjection and call `MediaProjection.Callback.onStop()` (the same happens if the phone
  auto-locks in the background); Drishti then stops hosting by design. Foreground service, partial
  wake lock, background-unrestricted battery status, and JetBird staying connected cannot override
  this. Keep the Host screen open and the phone unlocked, lower brightness manually if needed, and
  do not press power during a hosted session. Android 9 does not have this lock-stop policy and
  was verified 2026-12-27: viewer `KEEP_SCREEN_ON` flag present; hosting `PARTIAL_WAKE_LOCK
  'DrishtiRemote:host'` remained held while the screen was asleep and released on stop; status bar
  clock/icons visible in viewer. On Android 16, confirm manual power/lock stops projection as
  documented and that the app shows the keep-unlocked warning; record any OEM battery-optimization
  exemptions needed for Drishti/JetBird (host still requires unlocked/foreground operation).
- Security code entry: typing letters/digits without a separator auto-inserts the `XXXX-XXXX`
  hyphen after the fourth character; lowercase, spaces, extra hyphens and pasted formatted codes
  are accepted on both Android and Windows; password mode is unchanged.
- Keep-screen-awake while minimized: grant **Display over other apps** from the Host tab so
  `HostKeepAwakeOverlay` can add a 1x1 transparent non-touchable overlay with
  `FLAG_KEEP_SCREEN_ON` while hosting and remove it on stop (so minimizing Drishti to another app
  keeps the screen on). Android 9 verified 2026-12-27: the 1x1 `TYPE_APPLICATION_OVERLAY` with
  `KEEP_SCREEN_ON`/`NOT_TOUCHABLE` persists after Home and is removed on force-stop; verify the
  same on Android 16, and that manual power/lock still ends screen sharing. An earlier Modify-system-settings/`SCREEN_OFF_TIMEOUT` approach was replaced after
  the ColorOS Android 9 device refused/ignored the write.
- Host gestures: `HostAccessibilityService` uses real display bounds
  (`maximumWindowMetrics`/`getRealMetrics`) so taps/swipes align with the MediaProjection frame
  rather than inset-adjusted `resources.displayMetrics`; verify taps near top/bottom edges and in
  apps with edge-to-edge layouts on Android 9 and Android 16.
- Viewer chrome: during a connected session the Android status bar stays visible (clock, battery,
  connectivity) with light icons over the black background while only the navigation bar is
  hidden; check on Android 9 and Android 16, including dark/light themes and after disconnect
  (status-bar icon color restores).

## Manual QA checklist before the next preview tag

- Resumable round-trip both directions with a file > 64 KiB: cancel mid-transfer, reconnect, send
  the same file again, verify "Resuming" and final content/name.
- Resumable final copy (Milestone 10): receive a large resumable file and confirm the viewer card
  and notification switch to "Finishing"/"Finishing download" with advancing percent; cancel
  mid-copy from the viewer and from the notification, confirm the pending MediaStore/legacy
  download is removed, the partial remains, a retry resumes and finishes, and the final file
  appears in Downloads/DrishtiRemote. Also verify a non-canceled large file completes and observe
  whether the host 30 s completion wait is a problem for very large copies.
- Resume hashing (Milestone 11): send a large SAF file and verify "Preparing" percent advances in
  the viewer card and "Preparing to send" appears in the notification; cancel mid-hash from the
  viewer and notification, confirm "Transfer canceled." and that no offer reaches the host; resend
  the unchanged file in the same process and verify the cached hash skips the re-read (offer
  appears immediately); then modify the file (different size/timestamp) and confirm it re-hashes
  and resumes correctly; test a provider without last-modified metadata to confirm it re-hashes
  (still with progress/cancel).
- Resumable partial cleanup: protocol errors/cancel/session close, and confirm partials older
  than 14 days are pruned.
- Clipboard text and PNG images both directions (explicit and auto-sync), echo suppression, and
  view-only blocking.
- Clipboard copied-file batches both directions (1 file and multiple files, up to limits; >8 files
  or >16 MiB/32 MiB skipped with Windows-matching messages), auto-sync precedence files -> image ->
  text, echo suppression after applied files, "Copy files to phone", pasting received files into
  another app, API 26-28 FileProvider locations and API 29+ MediaStore locations, view-only
  blocking, and cancel/failure leaving earlier batch files saved without applying the batch.
- Connection quality label thresholds on the stats pill and Copy diagnostics not syncing to the
  host clipboard; logs export from Settings, rotation/retention, privacy review of log contents.
- In-session chat in normal and view-only sessions, multi-line text, 2000-char limit, unread badge,
  focus isolation (typing in chat must not send remote keys).
- Address book: groups, search, filters, favorite, edit custom name/group/relay, reconnect
  preserving fields.
- File transfer final copy to `Downloads/DrishtiRemote` on Android 8-9 and Android 10+.
- Updates: enable/disable automatic checks, change schedule/custom days, beta channel toggle, Check
  now on a real tagged release, SHA-256 mismatch rejection, download progress/cancel, Install
  over an older signed release (data preserved), unknown-sources permission guidance, skip version,
  and background auto-download notification (release build only; debug key cannot update a release
  install).
- Accessibility (TalkBack): headings in screen/section titles, switch rows announced as one
  toggle control with state, unique saved-PC/LAN/recent action labels, transfer cancel labels,
  chat/keyboard field labels, stats pill 48 dp target with "Copy diagnostics" action, touch
  surface input-mode description.
- Tablet/foldable and large fonts: navigation rail at >= 600 dp, destination content capped at
  840 dp and centered, viewer panels capped in width, compact top-bar layout on narrow screens,
  horizontally scrollable chip rows, no clipped controls at 200% font scale.
- Session recording: connect and Record (button becomes "Stop recording" and REC mm:ss shows in
  the host header), verify "Recording started/saved" notices, record in view-only and confirm input
  stays blocked, stop with Stop recording, confirm auto-save on Disconnect, confirm no-frame stop
  deletes the partial, verify the Settings Recordings list (newest first, Refresh), Play with
  play/pause/seek/end-restart/restart button, Share a file, Delete a recording (confirm and cancel
  paths, outside-folder rejection), and corrupt/missing recording errors. Verify the saved file
  appears under `Android/data/dev.drishti.remote/files/Movies/DrishtiRemote/Recordings` and opens
  in the Windows app.
- Host system audio: with Windows **Share system audio** off, confirm no Mute/Unmute button and no
  audio; enable it and connect (also view-only), verify audible phone playback, Mute silences and
  Unmute restores, mute-before-first-sound stays silent until unmuted, Disconnect/reconnect stops
  audio, recordings stay audio-free, and an unavailable-playback device/emulator shows
  "Audio playback is unavailable on this PC." once. Audio focus (Milestone 12): play remote audio
  and trigger a notification/navigation duck (volume drops then restores), a call/alarm transient
  loss (pauses then resumes after), and permanent focus loss from another media app (pauses until
  Mute -> Unmute, then resumes); confirm Mute releases focus for another app and Disconnect
  releases focus.
- Direct P2P: connect through a relay server advertising UDP (`udpPort`/`DRISHTI_UDP_PORT`) to a
  Windows host with **Direct peer-to-peer** enabled; verify the viewer header and ended overlay
  show **Direct P2P**, diagnostics report "Direct P2P connection", and Sessions history shows
  **Direct P2P** while Reconnect still uses the relay device ID/URL. Block UDP or use a
  symmetric-NAT network and confirm the session falls back to Relay within ~3 s; toggle Windows
  P2P off and confirm Relay; test a legacy relay without `udpPort`.
- Android host (Milestone 13): enable Accessibility, open the Host tab, save name/port/optional
  relay URL, Start hosting, approve screen capture, then connect from a Windows and/or Android
  controller via a shown direct address (LAN discovery), and via the relay 9-digit device ID;
  verify consent Allow, Deny and timeout, view-only input blocking, screen update and rotation,
  quality/FPS/scale/paused from controller presets, tap/swipe/drag/right-long-press/wheel/
  Back/Home/Recents/text input, chat status line, controller -> host file transfers
  (`file_start`/`file_accept` with resume offset/chunks/`file_done`, resumable partials, unique
  names, 2 GiB limit, cancel, Host tab Accept/Decline prompt for regular files with optional
  auto-accept-for-session or global **Auto-accept files from controllers**, incoming/outgoing
  progress with bytes in Host UI/notification/viewer, view-only
  `file_start` rejection, Android 8-9 storage permission,
  Android 16 MediaStore save into `Downloads/DrishtiRemote`), host -> controller file sends
  (Host tab **Send file to <controller>**, SAF picker, progress/cancel, resume, decline, 2 GiB
  cap, view-only hidden/blocked), copied-file clipboard batches both directions (copy files on
  Android → paste on controller; copy files on controller → paste on Android; ≤8 files, ≤16 MiB
  each, ≤32 MiB total; files → image → text precedence; echoed files suppressed; view-only
  blocked), Android host system audio (Host tab **Share system audio** toggle + Android 10+
  `RECORD_AUDIO` permission, play media on the phone while hosting, verify controller audio and
  Mute/Unmute, view-only receives audio, permission deny/regrant, toggle off/restart, Android 9
  disabled note, stop releases capture), Android host Direct P2P (Host tab toggle on/off, relay
  advertising `p2p`/`udpPort`, connect from Android or Windows controller, verify active session
  shows **Direct P2P** and consent/logs record direct P2P; block UDP or disable host/controller
  P2P and confirm relay fallback within ~3 s; toggle off and restart gives relay-only), host
  session history (approve controller, disconnect/close/host-stop, verify Host session row shows
  controller name, route/P2P, view-only, auth mode, duration and outcome; clear history; Connect
  recent list excludes host rows), host raw keys (type text, Backspace/Delete, Enter, arrows/
  Home/End, Ctrl+A/C/X/V, Back/Home/Recents, volume/media keys, lock/screenshot; verify modifiers
  clear after disconnect and view-only blocks all input), host capture resolution/rotation
  (select 1280/1920/2560 and restart hosting; rotate during streaming and verify controllers get
  the updated display label/layout and input stays aligned), host plain-text and
  PNG-image clipboard sync both ways (`clipboard_set`, `clipboard_get`, binary text/image
  packets, host polling while foreground, image-before-text precedence, >12 MiB image ignored,
  echo suppression, view-only blocking, background read restriction), unattended password
  set/remove (only salted verifier stored, password connections skip approval, wrong password
  fails, one-time code still prompts approval, setting applies next hosting start), code rotation
  after approval and 5-minute expiry, session end/disconnect, system-UI screen-share stop
  cleaning up hosting, notification Stop action, host settings/device ID persistence after
  restart, and no UI/ANR when hosting in background or while Android 14+ requires the
  mediaProjection foreground service.
- Release (R8) build smoke test: install the signed release APK, then verify saved devices/history
  load after restart (kotlinx.serialization keep rules), update Check now/download/install
  (serialization + WorkManager worker keep rules), and one connect/view/input transfer session.
