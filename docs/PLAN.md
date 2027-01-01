# Plan

Goal: a modern Android controller for Drishti Remote that feels native, connects over LAN, direct
TCP or relay, and updates itself safely from GitHub Releases. Work is split into milestones; each
milestone is a sequence of small commits that keep CI green.

Commit style: `type(scope): summary` with a short body when the "why" is not obvious. One feature,
fix, test group or doc update per commit. Never mix unrelated work.

## Milestone 0 - Foundation (done in initial repo)

| Commit theme | Contents |
|---|---|
| Repo hygiene | `.gitignore`, `.gitattributes`, `.editorconfig`, AGPL-3.0 license, branding assets |
| Docs | `README.md`, `AGENTS.md`, `docs/PLAN.md`, `ARCHITECTURE.md`, `PROTOCOL.md`, `UPDATES.md`, `CONTRIBUTING.md` |
| Build skeleton | Gradle wrapper (now 9.9.4; originally 9.6.0), version catalog, AGP 9.5.3, Kotlin 2.5.0, Compose BOM 2026.12.00, `:core` and `:app` modules |
| Core primitives | SRP-6a client/host, HKDF key derivation, AES-256-GCM secure channel, one-time code rules + tests |
| Core codecs | Control messages, session packets (video/control/clipboard/file chunk), file rules, signaling, .NET GUID wire layout + tests |
| Core session | Controller handshake state machine, secure session wrapper, in-memory handshake tests |
| Core transports | Direct TCP transport, relay controller transport (OkHttp WebSocket), LAN discovery listener + tests |
| App shell | Material 3 theme (dynamic color, dark/light/system), adaptive navigation bar/rail, Home/Connect/Sessions/Settings destinations |
| CI | `ci.yml`: core tests, debug APK, app unit tests, lint, artifact upload |
| Release | `release.yml`: tag-driven signed APK + SHA-256 + GitHub Release; keystore in repo secrets |

Acceptance: CI green on `main`; `:core:test` covers crypto/codec/handshake/discovery; a signed
release APK can be built by `workflow_dispatch` and installed on a device.

Status: **verified.** CI run `50728288566` is green; `workflow_dispatch` run `50728523773` and
tag `v0.1.0-preview.1` run `50728924607` produced a signed, checksum-verified pre-release APK.

## Milestone 1 - Connect and view (first usable release)

1. **Controller session client** (`feat(core): add controller session client`) - **done**
   - `ControllerSession`: open transport (direct or relay) -> `ControllerHandshake` -> send
     `hello {name, version, platform}` control -> wait for `session_info` -> expose flows for
     video frames, control messages, clipboard, file events, and connection state.
   - Ping/pong latency probe (every 2 s), disconnect control + transport close.
   - Tests with an in-memory host that mirrors the Windows handshake/session.
2. **Settings and history store** (`feat(app): add DataStore settings and session history`) - **done**
   - DataStore preferences: controller name, theme, stream defaults, saved devices, session history
     (JSON-encoded), update preferences. No personal data leaves the device.
   - Verified by CI run `51222499107` (commit `395915d`): 12 app unit tests cover defaults,
     normalization/clamping, device and history operations, corrupt JSON fallback and update prefs.
3. **Connect screen** (`feat(app): add connect screen with relay, direct and LAN routes`) - **done**
   - Route selector: Relay (device ID + relay URL), Direct (`host[:port]`), LAN (discovered PCs).
   - Auth selector: one-time code / unattended password; view-only switch; connect button with
     validation, progress ("Connecting...", "Waiting for approval on the PC..."), and clear errors
     mapped from `HandshakeErrors`.
   - Saved devices (add/remove/favorite) and "recent" list.
   - Verified by CI run `51223695124` (commit `a975f91`).
4. **LAN discovery on Android** (`feat(app): discover hosts on the local network`) - **done**
   - `LanDiscoveryListener` from core + `WifiManager.MulticastLock`; lifecycle-aware start/stop.
   - Verified by CI run `51224193923` (commit `862d32b`).
5. **Viewer screen** (`feat(app): add viewer with live video and connection stats`) - **done**
   - Decode JPEG frames off the main thread, keep-latest-frame conflation, aspect-fit rendering,
     stats overlay (resolution, fps, kbps, ping), immersive fullscreen, connection-lost overlay,
     reconnect/disconnect actions.
   - Verified by CI run `51225911775` (commit `7cb7a31`).
6. **View-only + stream presets + monitor switch** (`feat(app): add view-only badge, stream presets and display picker`) - **done**
   - Presets: Balanced, High quality, Text & office, Low bandwidth -> `set_stream`.
   - Display picker -> `select_display`; honor negotiated `viewOnly`, `supportsClipboard`,
     `supportsFileTransfer` from `session_info`.
   - Verified by CI run `51225911775` (commit `7cb7a31`).
7. **Sessions screen** (`feat(app): add session history screen`) - **done**
   - Outcome, duration, route, host name, bytes/frames stats, clear history.
   - Verified by CI run `51225911775` (commit `7cb7a31`).

Acceptance: phone on the same LAN and over relay can view and disconnect from a Windows host;
view-only suppresses all input; errors are human-readable. Implementation is complete; manual
device QA on a real phone + Windows host is still pending before tagging a preview release.

## Milestone 2 - Control and input

1. **Input protocol helpers** (`feat(core): add input control builders and Windows virtual-key map`) - **done**
   - `mouse_move`, `mouse_button`, `mouse_wheel`, `key` (VK + extended), `text`.
   - Kotlin port of the Windows `VirtualKeys` mapping for hardware keyboards and shortcuts.
   - Verified by CI run `51234701413` (commit `5e6e914`).
2. **Touch and trackpad surface** (`feat(app): add direct-touch and trackpad gesture control`) - **done**
   - Direct mode: tap = left click, long-press = right click, drag, two-finger scroll, pinch zoom
     (local zoom or Ctrl+wheel).
   - Trackpad mode: relative cursor, tap/double-tap drag, two-finger scroll, right-click button.
   - Never send input when view-only or when the session is not interactive.
   - Commit `9131c98`; pointer-scope compile fixes in `8b46e17`, `c0289fb`; accumulator test fix
     `8f081b8`.
3. **Keyboard** (`feat(app): add on-screen keyboard, IME text and modifier bar`) - **done**
   - IME commit text -> `text`; hardware keyboard key events -> `key`; sticky Ctrl/Alt/Shift/Win,
     function keys, Esc/Tab/Enter/arrows/Delete/Home/End/PgUp/PgDn.
   - Commit `f14c7d4` (compile fixes landed in `78f25bf`).
4. **Clipboard** (`feat(app): add clipboard text sync with explicit user action`) - **done**
   - Get/set host clipboard, copy remote clipboard locally; opt-in auto-sync; disabled in view-only.
   - Commit `78f25bf`.
   - Verified by CI run `51236967830` (commit `8f081b8`).

Acceptance: full control of a Windows host from phone and tablet, including shortcuts and text
input in non-Latin scripts. Implementation is complete; manual device QA on a real phone +
Windows host is still pending before tagging a preview release.

## Milestone 3 - File transfer

1. **Transfer engine in core** (`feat(core): add file transfer send/receive engine`) - **done**
   - Sequential 64 KiB chunks, 2 GiB limit, one active transfer per direction, offset validation,
     partial-file cleanup, progress flows, cancel.
   - `ControllerSession.fileEvents` delivers file controls and chunks in arrival order;
     `FileTransferEngine` handles local sends, host offers (accept/decline/60 s expiry), receive
     validation, host cancel, response timeouts, `file_cancel`, and view-only/host-capability
     rejection. `LocalFileReceiveTargets` uses `name (1).ext` collision naming.
   - Verified by CI run `51251185923` (commit `a6a1ff2`; engine in `e03cd04`, compile/style fixes
     in `075f576`, `948783d`): JVM engine tests cover round-trip reassembly, chunk order, busy and
     oversize rejection, timeouts, cancel paths, partial-file cleanup, collision naming, offer
     decline/expiry and view-only rejection.
2. **Send files from Android** (`feat(app): send files to the host with progress`) - **done**
   - Storage Access Framework picker (multiple files, sequential queue), progress notification and
     in-viewer progress, cancel.
   - `ContentUriFileSource` streams picked documents; `SessionViewModel` owns the per-session engine,
     ordered send queue and transfer messages; viewer Files section queues sends, shows active
     transfers with Cancel, and an ongoing notification offers Cancel. Sends are hidden/disabled in
     view-only or non-capable sessions.
3. **Receive files from host** (`feat(app): accept and save files offered by the host`) - **done**
   - Offer prompt with file name/size, accept/decline, save to `Downloads/DrishtiRemote` (MediaStore
     on API 29+, direct file on API 26-28) with sanitized collision-free names.
   - `AndroidReceiveTargets` uses MediaStore pending entries and clears `IS_PENDING` on commit or
     deletes on abort; Android 8-9 requests `WRITE_EXTERNAL_STORAGE` at accept time. Partial files
     are deleted on cancel, errors, host cancel and session close. Steps 2 and 3 landed in commit
     `364503e`, verified by CI run `51251602150` (including `TransferFileNamesTests`).

Acceptance: round-trip transfers of small and large files, cancel leaves no partial files, view-only
blocks transfers. Implementation is complete; manual device QA on a real phone + Windows host for
small/large round-trips, cancel cleanup and view-only blocking is still pending before tagging a
preview release.

## Milestone 3.5 - Windows parity sync (2026-12-24)

Synced against Windows `main` at `877500f` (`docs/WINDOWS-PARITY.md` is the living tracker for
remaining gaps and bugs).

1. **Chat** (`feat(core): add chat rules, clipboard image packets and protocol fields`,
   `feat(app): add encrypted in-session chat panel`) - **done**
   - `ChatRules` normalization/2000-char limit, `chat {chatText}` controls, `ControllerSession`
     validation + flow, app ephemeral transcript (max 200, never persisted), unread badge/toast,
     viewer chat panel with focus isolation, available in view-only.
   - Verified by CI run `51557999204` (commit `579feaa` core) and run `51559389931` (commit
     `a8ace0f` app).
2. **Address book** (`feat(app): add address book groups, search and saved PC editing`) - **done**
   - Groups (32 chars), search over name/target/group/relay URL, All/Favorites/groups/Ungrouped
     filter chips, Windows-style favorite/group/recent sorting, edit dialog for name/group/favorite/
     per-device relay URL, successful connects preserve custom fields.
   - Verified by CI run `51562533295` (commit `45ef492`, feature `d22a4e3`; first run failed only
     on a test expectation that was corrected).
3. **Resumable file transfers** (`feat(core): support resumable file transfers in both directions`)
   - **done** - `resumeKey`, `resumeOffset` seek/validation, app-private Android partial staging,
     `.drishti-partials` core targets, unique final naming at commit, 14-day pruning, preserve
     partials on cancel/teardown, delete on protocol/write errors, viewer resume UI.
   - Verified by CI run `51567030392` (commit `853788a`); cleanup follow-up in `5788e76`.
4. **Clipboard PNG images** (`feat(app): sync clipboard PNG images with the PC`) - **done**
   - Core packet kind 5 + `ClipboardRules` (`579feaa`); Android clipboard image read/write via
     FileProvider cache URI, explicit buttons and auto-sync signature echo suppression; fixed
     failed-commit cleanup and `relay_paused` error mapping (`5788e76`).
   - Verified by CI run `51571566939` (commit `a2ce60e` includes `5788e76`).
5. **Clipboard copied-file batches** - **done** - core `820be98` (engine `clipboardGroup`/
   `clipboardLast` send + auto-accept/receive groups, limits, single files-received event, JVM
   tests); app `cfb0234` + fix `9c3ee4e` (`AndroidClipboard` URI-list read/write, serialized batch
   send queue, saved MediaStore/FileProvider receive locations, remote files state + "Copy files
   to phone", auto-sync files -> image -> text with signature echo suppression, explicit send
   files-first without coercing file URIs to text; green CI run `51725695516` at `7446279`).
   Pending manual QA.
6. **Quality labels / copyable diagnostics / rotating logs** - **done** - core/app `459063f`
   (quality label on stats pill, plain-text `SessionDiagnostics` copy without echo; run
   `51723414968`); logs `93ea1d2` + fix `1c703fc` (rotating privacy-safe app logs, SAF export in
   Settings "Diagnostics & logs"; run `51724211965`). See `docs/WINDOWS-PARITY.md`.

Acceptance: every Windows controller feature added through 2026-12-24 has either an Android
implementation or an explicit tracked gap, and `docs/PROTOCOL.md` matches the Windows protocol.
Manual device QA for all Milestone 3 and 3.5 features remains pending before the next release.

## Milestone 4 - Auto-update from GitHub Releases (implementation complete; manual release QA pending)

Mirrors the Windows opt-in updater (`aefdfab`, `e0329ac`, `497d0e3`, `bda3c12`, `7f186a3`);
automatic checks are off by default, manual "Check now" always works. No protocol changes.

1. **Update rules and release selection** (`feat(app): add update version, rules and GitHub release selection`) - **done**
   - Pure `UpdateVersion` SemVer parsing/ordering + `versionCode` scheme, `UpdateRules` schedule
     (opt-in, daily/weekly/monthly/custom 1..365), checksum parsing, HTTPS GitHub asset URL checks,
     SHA-256 helper; `GitHubReleaseParser` selects highest verified release (draft/prerelease/beta,
     APK + `.sha256` assets only, size caps, skip-version, notes truncation) with friendly errors.
   - JVM tests in `UpdateRulesTests`; `UpdatePreferences.autoUpdateEnabled` default now `false`.
   - Commit `7fab65f`.
2. **Runtime layer** (`feat(app): add GitHub update service, verified download and installer`) - **done**
   - `GitHubUpdateService` (public Releases API, no credentials/IDs, 403/429/rate-limit/timeout/
     malformed error mapping), `UpdateApkDownloader` (streamed `cacheDir/updates/<code>.apk.part`,
     size cap, checksum verification, staging store, 24h stale partial pruning),
     `UpdateApkVerifier` (package name, versionCode gates, signing cert match API 26-27
     `GET_SIGNATURES` / API 28+ `GET_SIGNING_CERTIFICATES`), `UpdateInstaller` + exported=false
     `UpdateInstallReceiver` (PackageInstaller session, mutable PendingIntent on Android 12+,
     pending-user-action intent, friendly failure mapping), `UpdateNotifications` (`updates`
     channel), `UpdateScheduler`/`UpdateCheckWorker`/`UpdateDownloadWorker` (opt-in unique periodic
     work, launch catch-up, connected/unmetered constraints, auto-download).
   - Commit `1bf42d1`; receiver extra fix `fa3abdc`.
3. **Updates settings UI and wiring** (`feat(app): add updates settings card and startup wiring`) - **done**
   - `SettingsViewModel` + `UpdateGateway` seam (`AndroidUpdateGateway` production, fake in tests):
     installed version, last check, automatic-check toggle, schedule/custom-days field, beta
     channel, auto-download, metered downloads, Check now, verified download progress/cancel,
     Install/Skip, unknown-sources permission guidance, installed/staged/settings state.
   - `SettingsScreen` Updates card; `MainActivity` creates the gateway, cleans cache and syncs the
     scheduler on preference changes; update notifications open Settings via `DrishtiRoot`.
   - ViewModel tests in `SettingsViewModelUpdateTests`; test fixes `9bd4c57`.

Acceptance (manual QA pending on a real tagged release): a newer tag published on GitHub is
detected by Check now or the opt-in schedule, passes checksum/metadata/signer verification, and
installs in place over the previous signed release with data intact; daily/weekly/monthly/custom
intervals persist and reschedule; debug builds are rejected with the official-release message.

## Milestone 5 - Release hardening (implementation complete; manual QA + tag pending)

- **R8/minify with keep rules** - done (`3476b92`): release build enables `isMinifyEnabled` and
  `isShrinkResources` with `proguard-android-optimize.txt` + `app/proguard-rules.pro`
  (kotlinx.serialization models/serializers, app/core enum names, WorkManager worker classes,
  OkHttp optional TLS provider `-dontwarn`). CI now assembles the unsigned release APK on every
  push to catch R8 issues before tagging.
- Baseline profile (optional) - skipped for now; can be added once a device/emulator is available
  to generate it.
- **Accessibility pass** - done (`0b5c7ee`): heading semantics on screen/section titles, shared
  `ToggleRow` (whole row toggleable, single TalkBack control, 48 dp target) used by Connect and
  Settings, unique content descriptions for saved/LAN/recent PC actions and transfer cancels,
  chat/keyboard field labels, stats pill 48 dp target with "Copy diagnostics" action, touch
  surface input-mode description, live-region status announcements, scrollable chip rows.
- **Tablet/foldable layouts** - done (`0b5c7ee`): navigation rail at >= 600 dp, destination
  content centered and capped at 840 dp, viewer panels capped at 640/720 dp, compact two-row
  viewer top bar below 480 dp with scrollable actions and ellipsized host labels.
- **Privacy review** - done (`docs/PRIVACY.md`): audited storage, network, logging, permissions and
  dependencies; no secrets/clipboard/chat/screen/file contents are persisted or logged, no
  analytics; `allowBackup=false`; rotating privacy-safe logs exported only via SAF.
- **Manual end-to-end test matrix** - checklist updated in `docs/WINDOWS-PARITY.md`; on-device
  pass (LAN discovery, direct TCP, relay, unattended password, view-only, multi-monitor,
  clipboard, both file directions, auto-update, TalkBack, tablet/large font, R8 release smoke)
  still pending on the owner's phone + Windows host.
- **Tag `v0.1.0` and publish release notes** - pending after manual QA passes.

## Milestone 6 - Local session recording + in-app playback (implementation complete; manual QA pending)

Mirrors Windows `2b59a51` / `81a9b00` (local-only, no protocol or host changes).

- **Core `.drishtirec` codec** - done (`856a6f5`, run `51864458524`): exact Windows container
  (`DRIREC01`, metadata/frame/footer records), `.part` staging + atomic rename, unique naming,
  500,000-frame / 4 GiB limits, flush policy, strict reader validation with Windows error strings,
  summary reading, and JVM tests porting the Windows recorder/reader suite.
- **Viewer recording** - done (`4af828a`, fixes `52408a4`, `a9d3f7e`, `6e94cec`, `1ade919`, `76e6f58`, green
  run `51866166905`): Record/Stop recording top-bar button (also in view-only), REC mm:ss chip,
  Windows-matching notices/logs, JPEG video frames only, auto-save on session end and dispose,
  app-specific external recordings folder (no storage permission).
- **Recordings list + in-app player** - done: Settings "Recordings" card (folder path, Refresh,
  newest 50 valid rows, Play, Share via FileProvider) and full-screen Compose player mirroring
  Windows `RecordingPlayerViewModel` timing/seek/frame-index/decode rules; app JVM tests cover
  playback, list rules, manager lifecycle/notices and Settings open/refresh/error paths.
- **Manual QA** - pending on a real phone + Windows host (view-only recording, stop/auto-save,
  playback/seek/Share, corrupt/missing files, Windows-readable output).

## Milestone 7 - Host-to-controller system audio playback (implementation complete; manual QA pending)

Mirrors Windows `fa63138` / `490fa2f` (host opt-in **Settings -> Hosting & network -> Share
system audio**, off by default; Android is playback-only and never captures phone audio).

- **Core audio protocol** - done (`f463b80`): `AudioRules` (48 kHz, 16-bit signed little-endian
  stereo, 20 ms = 3840 bytes, 16 KiB max, volume 0..100 default 80, frame-aligned non-empty
  validation), `PacketKind.Audio` kind 6 with `SessionPacket.Audio`/decoder validation and
  `encodeAudio`, `ControlMessage.supportsAudio`, `ControllerSessionInfo.supportsAudio` default
  false and unaffected by view-only, and `ControllerSession.audioChunks` bounded drop-oldest flow
  emitted only when advertised. JVM tests cover rules, codec valid/invalid, control
  camelCase/case-insensitive handling, view-only delivery and unadvertised-drop behavior.
- **App audio playback + mute** - done (`747587d`, test fix `ae981d6`, green run `51885003778`):
  `AudioPlayback` interface + `AndroidAudioPlayback` (`AudioTrack` streaming, USAGE_MEDIA/MUSIC,
  48 kHz stereo PCM16, 500 ms buffer, volume clamp, non-blocking writes, best-effort errors) +
  `SessionAudioController` (lazy start on first valid chunk at volume 80, mute drops chunks and sets
  volume 0, unmute restores 80, one-time `Audio playback is unavailable on this PC.` notice, stop
  on session close, idempotent dispose). `SessionViewModel` owns the controller and collects
  `audioChunks`; `ViewerScreen` adds the Mute/Unmute button only when supported (also in view-only)
  with `Mute/Unmute the remote PC's system audio` descriptions and Toast notices. App JVM tests
  (`SessionAudioControllerTests` with fake playback) cover supported/unsupported, invalid chunks,
  start failure notice once, mute-before-first-chunk, session close and dispose.
- **Privacy** - audio stays in memory only, is never written to `.drishtirec` recordings or logs,
  and no microphone permission or new dependency was added (`docs/PRIVACY.md`).
- **Manual QA** - pending on a real phone + Windows host (host opt-in off/on, audible playback,
  Mute/Unmute, view-only, close/reconnect stops audio, unavailable notice, recordings remain
  audio-free).

## Milestone 8 - Controller release readiness / polish (implementation complete; manual QA + tag pending)

Focused pass to make the Android controller feel finished before porting Windows Direct P2P and
before tagging a release.

- **Recording deletion** (`acd6970`): Settings Recordings rows add **Delete**, with a confirmation
  dialog; `SettingsViewModel.deleteRecording` only deletes regular files inside the recordings
  folder (canonical path check), logs only generic metadata, refreshes the list, reports
  "Recording deleted." or "Could not delete the recording.", and tests cover deletion, outside-path
  rejection and already-missing files.
- **Stable saved-device ids** (`1216435`): relay saved devices are keyed by `relay:<deviceId>`
  instead of including the relay URL; direct/LAN rows canonicalize to `direct:<host>:<port>`.
  `normalizeSavedDevices` migrates legacy ids and merges duplicates (keeping newest connection
  route/metadata, favorite, group, non-blank name and relay URL), so editing a saved relay URL
  keeps the same address-book entry. Tests cover legacy relay merge/editing and direct/LAN
  canonicalization.
- **Large-file preparing notice** (`1cbb45c`): sending a file of 8 MiB or more emits a "Preparing
  <name>..." notice while the resume hash is computed before the offer, so large SAF files no
  longer pause with no feedback. Full resumable-final-copy progress/cancellation remains tracked.
- **Documentation refresh**: README status/features now describe the implemented controller instead
  of Milestone 0; `docs/WINDOWS-PARITY.md` records Windows `42ed555` as the sync point, notes P2P
  is deferred until after release polish, and updates the known-limitations/QA checklist.
- **Release gate**: run the manual QA checklist in `docs/WINDOWS-PARITY.md` on a real phone +
  Windows host, do the R8 release APK smoke test, then tag `v0.1.0`.
- **Next feature after release**: Direct P2P was implemented in Milestone 9 (below).

## Milestone 9 - Direct P2P UDP hole punching parity (implementation complete; manual QA pending)

Mirrors Windows `80d9fd5` / `fd403d9` / `86ccdf2` / docs `42ed555`: a relayed controller session
can upgrade to an encrypted direct UDP path before the SRP handshake, falling back cleanly to the
relay if hole punching fails.

- **Core UDP reflection, reliable UDP transport and negotiator** (`c52dc36`, green run
  `51910791768`): `UdpReflection` (`DRR1` 20-byte request / `DRA1` 26-byte response, IPv4 and
  IPv4-mapped normalization), `UdpTransport` (`DRU1` header, 1200-byte datagrams, fragmentation,
  128-fragment sliding window, cumulative + 128-bit SACK ACKs, 180 ms -> 1 s retransmit backoff,
  keepalive, idle timeout, `bye`), `P2PNegotiator` (`drishti-p2p:` JSON offer/commit/abort,
  `DRP1` 13-byte probe/ack, `SHA-256("drishti/p2p/v1" || hostNonce || controllerNonce)` token,
  candidate exchange of public reflection + local IPv4 endpoints), `ReplayTransport` fallback,
  `TransportKind.DirectUdp`, and signaling fields `supportsP2P` / `p2p` / `udpPort` in
  `SignalMessage`. JVM tests cover reflection round-trips/validation, reliable UDP ordering,
  fragmentation, loss/reorder/duplicates, idle timeout and token filtering, negotiator abort/replay
  and loopback upgrade.
- **Controller session upgrade and fallback** (`38996c8`, green run `51912519904`):
  `RelaySession.open` sends `supportsP2P: true` (unless disabled) and stores the server's `p2p`
  and `udpPort` capabilities plus the relay host; `P2PRelayEndpoint` exposes them to
  `ControllerSession.connect`, which runs `P2PNegotiator.tryUpgradeAsync` before SRP when enabled
  (`enableP2P` / `p2pTimeoutMs`), closes the relay transport on upgrade and uses the upgraded
  `UdpTransport` for the whole session. Failed negotiation leaves the relay in place (replaying
  any frames consumed during negotiation) and active transports are closed on failure/cancel.
  `P2PSessionTests` cover a loopback relay -> Direct P2P upgrade with full handshake and ping over
  UDP, plus relay fallback when the server does not advertise P2P or P2P is disabled.
- **App labels and history** (`879668d`, green run `51912977713`): `SessionUiState` carries the
  negotiated `TransportKind`; connected headers and the ended overlay show **Direct P2P** and
  diagnostics report "Direct P2P connection"; `SessionRecord.p2p` records upgraded sessions so
  Sessions history shows **Direct P2P** while keeping the relay target/URL for reconnecting
  (`SessionFormat.routeLabel`). Details stay on relay/direct routes unchanged.
- **Docs**: README, `docs/PLAN.md`, `docs/PROTOCOL.md`, `docs/ARCHITECTURE.md`,
  `docs/WINDOWS-PARITY.md` and `AGENTS.md` describe the Android P2P implementation.
- **Manual QA** - pending on a real phone + Windows host with a relay advertising UDP
  (`udpPort`): confirm Direct P2P label/history/diagnostics when hole punching succeeds across
  networks, relay fallback when UDP is blocked, and unchanged behavior for hosts with P2P
  disabled or legacy relays without `udpPort`.

## Milestone 10 - Resumable final-copy progress and cancellation (implementation complete; manual QA pending)

Addresses known Android limitation #1 in `docs/WINDOWS-PARITY.md`: large resumable downloads no
longer look stalled while the app-private partial is copied into `Downloads/DrishtiRemote`, and
that final copy can now be canceled from the viewer or the transfer notification.

- **Core finalize hook and copy helper** (`33e2046`, green run `51916523519`):
  `FileTransferProgress.finalizing` distinguishes the final-copy stage while keeping
  `bytesTransferred`/`totalBytes`/`percent` meaningful; `FileTransferTarget.commitWithProgress`
  defaults to `commit()` and lets copying targets report progress and poll `isCanceled`;
  `FileTransferCopy.copy` copies in 64 KiB chunks with bounded progress (~1% steps, at least
  64 KiB, plus start/end) and checks cancellation between chunks, throwing
  `FileTransferCanceledException`. `FileTransferEngine` marks the receive state volatile,
  `cancelReceive` flags an in-flight final copy immediately, `handleHostFileComplete` drives the
  finalize hook, emits finalizing `Progress` updates and active-transfer state, and on user
  cancellation preserves a resumable partial, aborts the final destination, sends `host_file_error`
  ("The file transfer was canceled.") and emits `Canceled`; engine close during copy is handled
  by `cleanupOnClose`. New `FileTransferCopyTests` (4) and two `FileTransferEngineTests` cover
  finalizing progress events, cancellation preservation/events, chunk copying and size mismatch.
- **App finalizing copy and UI** (`9129751`, green run `51916989154`):
  `AndroidReceiveTargets.ResumableAndroidTarget.commitWithProgress` copies the app-private partial
  into the MediaStore pending download (API 29+) or legacy Downloads file via `FileTransferCopy`,
  aborts the incomplete destination on cancel/error (deleting MediaStore pending rows/legacy
  files), keeps the partial when the engine cancels, and still removes the partial only after the
  final target commits. The viewer progress card shows **Finishing** with overall percent and a
  "Cancel finishing <file>" action; `TransferNotifications` titles a finalizing receive
  "Finishing download"; Cancel from either path now sets the immediate flag checked by the copy
  loop. No wire-protocol change (`host_file_done` is still sent after the final file commits).
- **Remaining trade-offs**: the final copy still temporarily uses space for both the partial and
  the destination, and MediaStore pending entries are not yet used as the staging destination
  itself; a copy that outlasts the Windows host's 30 s completion wait may still fail host-side.
- **Manual QA** - pending on a real phone + Windows host: receive a large file (hundreds of MB / a
  few GB), verify the progress card/notification switch to Finishing with advancing percent, and
  cancel mid-copy from both the viewer and the notification; confirm the pending download is
  removed, the resumable partial remains, a retry resumes and finishes, and the saved file appears
  in `Downloads/DrishtiRemote`.

## Milestone 11 - Per-byte resume-hash progress and cache (implementation complete; manual QA pending)

Addresses known Android limitation #2 in `docs/WINDOWS-PARITY.md`: large outgoing files no longer
pause silently while their SHA-256 resume key is computed, hashing can be canceled, and unchanged
SAF files reuse a cached key instead of being re-read before every offer.

- **Core hash/progress/cache** (`bd9b31e`, fix `cfb9589`, green run `51923546388`):
  `FileTransferProgress.preparing` marks the pre-offer hashing stage; new
  `FileTransferHash.computeResumeKey(input, totalBytes, onProgress, isCanceled)` hashes in 64 KiB
  chunks with bounded progress (~1% steps, min 64 KiB, start/end) and checks cancellation between
  chunks, producing the same SHA-256 as `FileTransferRules.computeResumeKey`; new
  `ResumeKeyCache` is a thread-safe 32-entry in-memory LRU keyed by source id + size + positive
  last-modified timestamp (invalid keys/entries without a timestamp are ignored, keys normalized
  to lowercase hex); `FileTransferSource.computeResumeKeyWithProgress` is the new overridable
  entry point (the existing `computeResumeKey()` delegates to it).
  `FileTransferEngine.executeSend` reports preparing progress (`Progress` events + active
  transfers) before `file_start`, polls cancellation while hashing (`cancelSend` sets an immediate
  flag and cancels the job), and returns a canceled outcome with no `file_start`/`file_cancel`
  sent when canceled during hashing. Tests: `FileTransferHashTests` (3), `ResumeKeyCacheTests`
  (2), and `FileTransferEngineTests` covering preparing progress events and cancel-during-hash.
- **App SAF source and UI** (`f45c3bb`, green run `51923963437`):
  `ContentUriFileSource` implements `computeResumeKeyWithProgress` with a process-wide
  `ResumeKeyCache` (cached hit emits start/end progress without reopening the stream; new hashes
  are cached after completion), reads last-modified from `DocumentsContract.Document` with a
  MediaStore `DATE_MODIFIED` fallback, and rehashes when the timestamp/size changes or is
  unavailable. Viewer progress card shows **Preparing** with a "Cancel preparing <file>"
  description; transfer notification titles the stage "Preparing to send". Cancel from the viewer
  or notification works while hashing; the existing >= 8 MiB "Preparing <name>..." toast remains.
- **Limits**: hashing still reads the source once before the offer (now with progress/cancel);
  caching is memory-only for the current process and requires a positive last-modified timestamp
  (providers without one re-hash); the cache is keyed by URI + size + timestamp, not content.
- **Manual QA** - pending on a real phone + Windows host: send a large SAF file and verify the
  Preparing progress in the viewer card/notification, cancel mid-hash (no offer reaches the host)
  and confirm "Transfer canceled.", then resend the unchanged file and confirm the cached key
  offers immediately without re-reading; verify a modified file (different size/timestamp)
  re-hashes and still resumes correctly.

## Milestone 12 - Audio focus handling (implementation complete; manual QA pending)

Addresses the Android audio-focus limitation in `docs/WINDOWS-PARITY.md`: host system audio now
takes media audio focus and reacts to other apps and calls instead of playing blindly over them.

- **Audio focus adapter** (`f165d82`, green run `51927870552`): new `AudioFocusChange`
  (`Gain`, `Loss`, `LossTransient`, `LossTransientCanDuck`), `AudioFocusManager`, and
  `NoOpAudioFocusManager` (test/non-platform default). New `AndroidAudioFocusManager` uses API 26
  `AudioFocusRequest` with `AUDIOFOCUS_GAIN`, `USAGE_MEDIA` / `CONTENT_TYPE_MUSIC`,
  `setWillPauseWhenDucked(false)`, `setAcceptsDelayedFocusGain(false)`, and a main-looper handler
  for focus callbacks; `abandonAudioFocusRequest` releases the request safely.
- **Controller behavior** (`f165d82`): `SessionAudioController` requests focus before starting
  `AudioTrack`; if focus is denied, chunks are dropped and the blocked state prevents requesting
  on every chunk (retry happens after the user unmutes again or on a new session). Muting
  abandons focus (unmute re-requests); transient loss stops playback and pauses chunks, resuming
  and restarting playback on `Gain`; can-duck lowers volume to `DUCK_VOLUME = 16` (20% of default)
  and restores on `Gain`; permanent loss pauses playback and abandons focus until the user toggles
  mute off again (Mute -> Unmute) or reconnects; session close/dispose/playback-start failure
  abandon focus. `SessionViewModel` wires `AndroidAudioFocusManager` in production and accepts an
  injectable `audioFocus: AudioFocusManager?` constructor seam (no-op when a fake playback is
  injected).
- **Tests**: four new `SessionAudioControllerTests` cover focus request before playback,
  duck/gain volume, transient loss pause/resume with AudioTrack restart, mute/unmute focus
  release/re-request, permanent loss pausing until user Unmute, and focus denial without
  request hammering plus retry after Unmute. Existing audio controller tests stay green with the
  no-op focus manager.
- **Limits**: permanent focus loss requires a user Mute -> Unmute toggle (or new session) to
  resume; delayed focus gain is not accepted; no separate volume slider (0/80 plus duck 16);
  `AndroidAudioFocusManager`/`AudioTrack` output still need on-device QA.
- **Manual QA** - pending on a real phone + Windows host: start remote audio then trigger a
  notification/navigation duck (volume drops then restores), a phone call or alarm transient loss
  (playback pauses and resumes after), permanent focus loss from another music/video app (pauses
  until Mute -> Unmute), mute releases focus so another app can play, and disconnect stops audio
  and releases focus.

## Milestone 13 - Android host MVP (implementation complete; manual QA pending)

Implements Android-as-a-host for the existing protocol so Windows/Android controllers can view
and control this device (attended one-time code + approval; no new protocol version).

- **Core host protocol/transports** (`29230e7`, fixes `88bc25d`/`8a77a6b`/`ed248ec`, green CI
  run `52030103689` on `9cfe010`):
  - `HostHandshake`: host side of SRP-6a (one-time code only; password returns
    `unattended_disabled`), `hello`/`challenge`/`proof`/`ok`, encrypted `accepted`/`rejected`
    with consent callback + approval timeout, `viewOnly` negotiation, safe error/cleanup paths.
  - `HostSession`: receives controller `hello`, sends `session_info` (`platform: "android"`,
    displays, `supportsClipboard`/`supportsFileTransfer`/`supportsAudio` false, `viewOnly`),
    handles ping/pong, `set_stream` (`HostStreamConfig`: quality 30-95, maxFps 5-30, scale
    0.25-1.0, paused), `select_display`, mouse/key/text input via `HostInputSink` (blocked in
    view-only), chat callback, `file_start` rejection (`file_error`), graceful disconnect and
    outbound JPEG video frames.
  - `HostTcpServer` (accept loop with per-connection jobs, port 0 support, clean close),
    `LanDiscoveryAnnouncer` (`DRISHTI_DISCOVERY_V1` multicast/broadcast/loopback every 2 s) and
    `RelayHost` (`RelayHostConnection` persistent `/ws/host` register + `incoming` routing +
    reconnect-friendly close; `RelayHostSessionTransport` per-session relay text/binary framing
    and `close_session`).
  - Tests: `HostIntegrationTests` (4: full direct TCP host + real `ControllerSession` handshake,
    video frame, ping latency, input controls, chat, `set_stream`, file error rejection and
    disconnect; view-only input blocking; wrong code/declined approval; password rejection) and
    `HostTransportTests` (4: relay host URL normalization/session ID parsing, announcer packet
    shape, UDP loopback discovery round-trip).
- **App host runtime** (`9a514c2`, fix `9cfe010`):
  - `host/HostScreenCapture` MediaProjection foreground capture (API 26+, callback registered
    before virtual display, capped 1280 longest side, conflated ImageReader frames, background
    JPEG encode applying quality/FPS/scale/paused config, cleanup on stop/system stop), pinned
    to main-thread start from the service.
  - `host/HostAccessibilityService` + XML config (tap/swipe/long press via `dispatchGesture`,
    Back/Home/Recents global actions, best-effort append text via `ACTION_SET_TEXT` on focused
    editable node; `isEnabled` check and open Accessibility settings helper) and
    `host/AndroidHostInput` mapping protocol mouse/wheel/key/text controls (left drag as swipe,
    right click as long press, wheel as vertical swipes, pointer tracking). Input is ignored when
    the service is not enabled.
  - `host/HostEngine`: rotating 8-char one-time code (5 min and after each approved session),
    direct TCP server + LAN announcer with `MulticastLock`, relay reconnect loop
    (`RelayHostConnection` every 5 s after disconnect/failure), consent prompts via
    `HostRuntime.askConsent` (60 s), per-session `HostSession` map, capture frame broadcast,
    active-session UI updates, generic metadata-only `AppLog` messages, clean stop on capture
    stop or service stop.
  - `host/HostRuntime` process-wide `HostUiState`/`HostConsentUi` StateFlow, `host/AndroidHostService`
    foreground service (`mediaProjection` type, notification channel with Stop action via
    `HostStopReceiver`, notification text updates for consent/connected state) and `HostScreen`
    Host tab UI (start screen-capture permission, device ID, large one-time code + countdown,
    direct/relay status, local addresses, accessibility status/open settings, active sessions,
    stop, host settings: display name/port/optional relay URL; global consent Allow/Deny dialog
    in `DrishtiRoot`).
  - Settings: `AppSettings.hostDeviceId`/`hostName`/`hostRelayUrl`/`hostPort` persisted in
    DataStore; `HostRules` (9-digit ID generation/format, name/port/relay validation, local IPv4
    addresses) with `HostRulesTests` (3). Manifest adds `FOREGROUND_SERVICE`,
    `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `AndroidHostService` (`mediaProjection`) and
    `HostAccessibilityService` (`BIND_ACCESSIBILITY_SERVICE`) + XML metadata.
- **Host scope/limits**: attended one-time code only (no unattended password verifier yet);
  screen capture capped at 1280 px longest side; input is accessibility-gesture based (no raw
  key events; text insertion best-effort on focused editable fields; Accessibility must be
  enabled by the user); host `supportsClipboard=true` for plain text only,
  `supportsFileTransfer=false`, `supportsAudio=false`; Android host omits `supportsP2P` so relay
  sessions stay on relay (no host UDP hole punching yet); controller chat messages appear only as
  a transient Host status line; connected controller history is not recorded into the controller
  session history.
- **Manual QA** - pending on real devices: enable Accessibility, start hosting from the Host tab,
  approve screen capture, connect from Windows/Android controller over LAN/direct, relay, and
  view-only; verify code rotation/expiry, consent Allow/Deny/timeout, screen frames/rotation,
  tap/swipe/drag/right-long-press/wheel/Back/Home/Recents/text input, `set_stream`
  quality/FPS/paused, disconnect/session end, capture stop from system UI, notification Stop,
  and host settings persistence.

## Milestone 27 - Android host chat, file-offer prompt and transfer UX (implementation complete; manual QA pending)

- **Host chat**: core `HostSession.sendChat` (`d29c05a`), `HostRuntime` ephemeral per-session chat
  threads/unread/notices, `HostEngine.sendChat`, `AndroidHostService.ACTION_SEND_CHAT`,
  `HostScreen` Chat button/dialog and notification text (`1fa5a46`, test fix `4589b31`).
- **Incoming file prompt**: `HostSession.onFileOffered`/`acceptIncomingFileOffer`/
  `declineIncomingFileOffer` (`9891a78`) plus global Accept/Decline dialog and notification text
  (`e1165fa`); clipboard batches still auto-sync.
- **Transfer UX**: core pause/resume (`370a893`), 75 s offer response timeout (`aac6829`), app
  Pause/Resume, Retry, byte progress in viewer/host/notifications (`d501ad5`), unknown-size content
  URI spooling (`ContentUriFileSource`).
- **Background continuity**: `ControllerSessionHolder`/reattach in `SessionViewModel` (`b7852f2`)
  keeps live controller sessions across Activity recreation; Windows viewer adds quick Reconnect.
- Limits: manual real-device QA pending for host chat/offer dialog/pause/retry, APK transfer,
  and background behavior (Android OS may still stop background work when the process is killed;
  the host requires keeping the screen/capture alive per Android version policy).

## Milestone 26 - IPv6 UDP and multi-port P2P candidates (implementation complete; manual QA pending)

- **Core** (`bfa4e83`, green CI run `52244089407`): `UdpReflection` adds 38-byte `DRA6` IPv6
  reflection responses alongside 26-byte `DRA1`; `P2PNegotiator` binds up to two UDP sockets per
  address family, reflects them in parallel, offers IPv4 + bracketed IPv6 candidates (max 8),
  probes with 15-byte `DRP2` packets carrying socket IDs, records candidate paths, commits with
  `socket`/`peerSocket` and resolves racing first-ack paths by host-authoritative adoption; legacy
  version 1 offers downgrade to single-socket `DRP1` probes. `UdpTransport` works over IPv6 and
  ignores stale `PortUnreachableException` until timeout. Tests cover IPv6 reflection, IPv4
  multi-port loopback upgrade, and IPv6 loopback upgrade.
- **App** (`baa7583`): Host settings Direct P2P description mentions IPv4/IPv6; session labels and
  history stay **Direct P2P**.
- Limits / manual QA (superseded by Milestone 35, which adds mid-session relay failover and HTTP proxy): IPv6 requires IPv6 connectivity to the relay and on both peers; no
  mid-session relay fallback, no HTTP proxy. Manual cross-network IPv4/IPv6 and firewalled-NAT QA
  pending.

## Milestone 25 - Android host capture resolution and rotation/layout updates (implementation complete; manual QA pending)

- **Core** (`049996f`): `HostSession` accepts updated display lists (`updateDisplays`) and
  re-sends `session_info`; `ControllerSession.displays: StateFlow<List<DisplayInfo>>` refreshes
  on repeated `session_info` messages. Test: `HostIntegrationTests.hostReannouncesUpdatedDisplayLayout`.
- **App** (`9bf1b4e`, green CI run `52231723017`): `hostCaptureMaxDimension` setting (1280/1920/2560,
  default 1920) in DataStore/Host settings; `HostScreenCapture` uses the configured cap, tracks
  `DisplayManager` changes on the default display, resizes the VirtualDisplay and swaps the
  ImageReader on rotation/size changes, and notifies `HostEngine`, which broadcasts updated
  display lists to all active sessions; `SessionViewModel` applies live display updates to the
  viewer/UI and selection fallback. Tests: `HostRulesTests` normalization, `SettingsStoreTests`
  persistence, core re-announcement test.
- **Limits / manual QA**: one display only (Android screen), rotation resizes in place; live
  display list refresh covers both Android and Windows controllers. Manual QA pending on real
  Android devices: rotate while streaming, switch 1280/1920/2560, verify controller updates and
  input alignment.

## Milestone 24 - Android host raw key input (implementation complete; manual QA pending)

- **App** (`f92e115`, compile fix `3580d0f`, green CI run `52222737928`): `HostKeyMapper` tracks
  Shift/Ctrl/Alt/Meta from modifier VKs and maps Windows keys against focused editable state:
  printable US-layout characters (letters, number row, OEM punctuation, numpad, Space, Shift
  variants), text editing (Backspace, Delete, Enter, Tab focus-forward, Left/Right/Up/Down,
  Home/End, PageUp/PageDown), Ctrl+A/C/X/V clipboard node actions, global Back/Home/Recents/
  LockScreen/Screenshot, media PlayPause/Next/Previous/Stop, and volume Up/Down/Mute. The old
  VK_BACK (Backspace) -> Android Back behavior is replaced with real text deletion. Pure
  `HostTextEditing` handles selection replacement, deletion, insertion, cursor movement and
  multiline up/down/page movement. `HostAccessibilityService.handleKey` applies actions to the
  focused node via `ACTION_SET_TEXT`/`ACTION_SET_SELECTION`/`ACTION_COPY`/`ACTION_CUT`/
  `ACTION_PASTE`/`ACTION_CLICK`, global actions, `AudioManager` stream volume and media key
  dispatch; `AndroidHostInput.onKey` delegates to it; `HostEngine` resets held modifiers when a
  session ends/stops. Tests: `HostKeyMapperTests` (6 tests).
- **Limits / manual QA**: best effort via AccessibilityService (no root/IME injection): secure or
  password fields and apps that block accessibility editing may ignore edits; Tab focus moves
  accessibility focus where supported; media dispatch may be restricted by OEM policy; Enter
  inserts a newline in editable fields or clicks focused controls. Manual QA pending on Android
  9/16 with Windows/Android controller: typing, Backspace/Delete, Enter, arrows/Home/End,
  Ctrl+A/C/X/V, Back/Home/Recents, volume/media keys, lock/screenshot, no stuck modifiers after
  disconnect, and view-only input blocking unchanged.

## Milestone 23 - Android host session history (implementation complete; manual QA pending)

- **App** (`d0ab013`, green CI run `52219452330`): `SessionRecord` gains backward-compatible
  `direction: SessionDirection` (`Controller` default, `Host` for hosted controller sessions) and
  `authMode` ("code"/"password"); `SessionOutcomes.fromHostEndReason` maps host end reasons
  (`disconnected` -> Disconnected, `connection_lost` -> ConnectionLost, `security_error` ->
  SecurityError, `protocol_error` -> Failed, otherwise HostClosed). `HostEngine` records every
  established `HostSession` when it ends (including cancellation on host stop) through
  `SettingsStore` inside `NonCancellable`: controller name as display name, route from transport
  label (Relay/Direct), `p2p` for Direct P2P, view-only, auth mode, timestamps; logs only the
  outcome. `SessionsScreen` adds "Host session"/"Controller session" labels and shows host auth
  mode; `ConnectScreen` recent list filters to controller rows so host sessions cannot be
  "reconnected". `SettingsStoreTests.hostSessionHistoryRecordsDirectionAuthAndOutcome` covers
  persistence and outcome mapping.
- **Limits / manual QA**: shared 100-entry history cap with controller history; no packet/frame
  counts for host sessions; local-only DataStore (same privacy rules as controller history). Manual
  QA pending on Android 9/16: approve a controller, end/disconnect/host-stop, verify Host session
  rows (duration, outcome, auth, view-only, Direct P2P/Relay/Direct), clear history, and confirm
  Connect recent excludes host rows. Remaining host gap: raw key injection.

## Milestone 22 - Android host Direct P2P (relay UDP hole punching) (implementation complete; manual QA pending)

- **Core** (`2f3506c`): public `HostP2PResult` and `upgradeHostRelayToP2P(relay, timeoutMs)` wrap
  the internal `P2PNegotiator` in host role; non-capable endpoints return unchanged. `RelayHostConnection`
  gains `enableP2P` (default true) in `open`, sends `register.supportsP2P` when enabled, records
  relay host, parses `incoming.p2p`/`incoming.udpPort` per session; `RelayHostSessionTransport`
  implements `P2PRelayEndpoint` (`supportsP2P`, `udpReflectorPort`, `relayHost`). Tests added in
  `P2PNegotiatorTests` for loopback host upgrade over real `UdpTransport` and legacy fallback.
- **App** (`eadd889`, green CI run `52217550762`): `AppSettings.hostEnableP2P` default on;
  `SettingsStore`/`SettingsViewModel` persistence and generic log; `HostEngine` passes `enableP2P`
  to `RelayHostConnection.open`, attempts host P2P upgrade before SRP on relay sessions when
  enabled, closes the relay transport on success, updates transport label to "Direct P2P" (consent,
  active sessions, logs), and uses the replay/relay transport on fallback; `AndroidHostService`
  forwards the extra; Host settings card adds the toggle; `SettingsStoreTests` covers default/persist.
- **Limits / manual QA**: relay must advertise `p2p: true`/`udpPort` (server UDP reflector bound),
  host toggle on, controller P2P enabled; IPv6 and multi-port candidates landed in Milestone 26;
  no mid-session fallback, no HTTP proxy. Loopback/JVM tests cover negotiation and fallback, while
  real-NAT/cross-network QA is pending.
  Next remaining host gaps: raw key injection and host session history.

## Milestone 21 - Android host system audio sharing (implementation complete; manual QA pending)

- **Core** (`b409def`): `SecureSession.sendAudio(pcm)` encodes packet kind 6 via
  `SessionPacketCodec.encodeAudio`. `HostSession` takes optional `audioSupported` (advertised as
  `session_info.supportsAudio`) and exposes `sendAudio(pcm)`, which ignores closed/unsupported or
  invalid chunks (`AudioRules.isValidChunk`) and sends valid 48 kHz/16-bit/stereo chunks. Audio is
  allowed in view-only sessions. Tests: `HostIntegrationTests.hostAudioStreamsChunksAndWorksInViewOnly`.
- **App** (`29b904b`, green CI run `52214983101`): `HostAudioCapture` (Android 10+, requires
  `RECORD_AUDIO` and the active host MediaProjection) captures media/game/unknown playback via
  `AudioPlaybackCaptureConfiguration` + `AudioRecord` at 48 kHz/16-bit/stereo and emits 20 ms PCM
  chunks; failures disable audio without ending hosting. `HostScreenCapture.activeProjection`
  exposes the projection; `HostEngine` starts one shared capture when the opt-in
  `HostLaunchConfig.shareAudio` is enabled, feeds a 32-slot drop-oldest channel into
  `broadcastAudio` to all active sessions, tells new sessions `audioSupported`, and stops capture
  on stop/start failure. `HostRuntime.audioSharing` shows status in the Host card.
  `AppSettings.hostShareAudio` (default off) + `SettingsStore.setHostShareAudio` +
  `SettingsViewModel.setHostShareAudio`; `AndroidHostService` forwards the `share_audio` extra; Host
  tab **Share system audio** card handles Android-version gating, permission state/request, toggle,
  and applies the change on the next hosting start. Manifest adds `RECORD_AUDIO`;
  `SettingsStoreTests.hostShareAudioDefaultsOffAndPersists`.
- **Limits / manual QA**: Android 10+ only (older devices show a disabled note); playback capture
  excludes apps that block capture (DRM/protected audio) and does not capture the microphone; off
  by default; view-only sessions receive audio; chunks are memory-only and never recorded/logged.
  Host P2P, raw key injection and host session history remain unimplemented. Manual QA pending on
  Android 10+/16 + Windows/Android controller: toggle/permission flow, audio heard, mute/unmute,
  view-only audio, restart-to-apply, stop releases capture.

## Milestone 20 - Android host copied-file clipboard batches (implementation complete; manual QA pending)

- **Core** (`55cd14e`): `HostClipboardFile`/`HostClipboardFileBatch` and
  `HostClipboardSink.readFileBatch`/`writeFileBatch`; `HostSession` clipboard snapshot precedence
  files → image → text. Host → controller: clipboard poller/`clipboard_get` feed a conflated
  background queue that sends each file with `host_file_start` `clipboardGroup` (shared UUID) and
  `clipboardLast` on the final file; `sendFile` accepts optional group/last, enforces 16 MiB per
  clipboard file with "Clipboard sync skips files larger than 16 MB.", suppresses per-file
  progress, and stops the batch on first failure. Controller → host: `file_start` with
  `clipboardGroup` validates UUID, 16 MiB per file, ≤8 files and ≤32 MiB total (Windows-matching
  error strings), records committed target `savedLocation` values per group, sends `file_done`,
  and applies the full location list to the host clipboard after the final file
  (`filesSignature` echo suppression + 1.5 s applied window); cancel/failure clears the pending
  group without deleting earlier saved files; view-only blocks both directions. Tests:
  `HostIntegrationTests.hostClipboardFilesSyncBothWaysAndViewOnlyBlocksIt`.
- **App** (`19ae82f`, green CI run `52212136299`): `AndroidHostClipboard.readFileBatch()` converts
  the validated `AndroidClipboard.readFileBatch` content URIs into `HostClipboardFile` entries with
  `ContentUriFileSource`, caching by clip timestamp + URI list so 700 ms polling is cheap;
  `writeFileBatch(locations)` parses MediaStore/FileProvider URIs and writes an Android URI-list
  clip via `AndroidClipboard.writeUris` on the main looper. Clipboard sync remains automatic while
  hosting in the foreground (Android 10+ background read restriction still applies).
- **Limits / manual QA**: ≤8 files, ≤16 MiB each, ≤32 MiB total, foreground reads only; host
  audio and host P2P remain unimplemented. Manual QA pending on Android 9/16 + Windows/Android
  controller: copy files on Android → paste on controller, copy files on controller → paste on
  Android, oversized/too-many files rejected, echo suppression, view-only block.

## Milestone 19 - Android host sends files to controllers (implementation complete; manual QA pending)

- **Core** (`020e1db`): `HostSession.sendFile(source, onProgress)` implements the standard
  `host_file_start` -> `host_file_accept {fileName, resumeOffset}` -> kind 4 `FileChunk`s ->
  `host_file_complete` -> `host_file_done` / `host_file_error` flow. One active outgoing transfer
  per session; validates safe file name and ≤2 GiB size; computes SHA-256 `resumeKey` with
  `preparing` progress and cancellable hashing; honours `host_file_accept` `resumeOffset` (seeks
  source, rejects out-of-range offsets with `host_file_cancel` and "The remote PC sent an invalid
  resume position."); handles decline/error messages ("The remote PC declined the file." / "The
  remote PC could not receive the file."); cancellation sends `host_file_cancel` and returns a
  canceled outcome; session teardown fails in-flight sends with "The connection was lost.";
  view-only returns "File transfer is disabled in view-only sessions.". Tests:
  `HostIntegrationTests.hostSendsFileToControllerWithResumeDeclineCancelAndViewOnly` (resumable
  send from staged controller partial, decline, cancel-on-progress, view-only block).
- **App** (`983cc37`, fix `fbad17d`, green CI run `52209071075`): `HostRuntime.HostUiState` adds
  `activeFileSend: HostFileSendUi?` and `fileSendNotice`; `HostEngine.sendFile(sessionId, uri)`
  streams a SAF `ContentUriFileSource`, allows one outgoing transfer at a time, wires progress
  into `activeFileSend`, logs only generic outcome metadata, and `cancelFileSend()` cancels the
  job. `AndroidHostService` handles `ACTION_SEND_FILE`/`ACTION_CANCEL_FILE` intents without
  restarting/stopping hosting and exposes `sendFile`/`cancelFileSend` helpers. `HostScreen` shows
  **Send file to <controller>** on each non-view-only active session (SAF `OpenDocument` picker),
  a `SENDING FILE` progress row with **Cancel file send**, and a final notice. Changes apply to
  new/active sessions immediately.
- **Limits / manual QA**: regular host -> controller files only; clipboard `clipboardGroup`
  batches, host audio and host P2P remain unimplemented; view-only sessions hide and reject host
  sends. Manual QA pending on Android 9/16 + Windows/Android controller: pick/send file, progress,
  cancel, resume after cancel, decline/timeout, 2 GiB cap, view-only hidden/blocked, screen-off
  or service stop failure notice.

## Milestone 18 - Android host receives controller file transfers (implementation complete; manual QA pending)

- **Core** (`3824c80`): `HostFileReceiveSink` interface and `HostSession` `fileReceiver` parameter;
  `session_info.supportsFileTransfer = !viewOnly && fileReceiver != null`. `HostSession` handles
  `file_start` (validates transfer ID, view-only, concurrent-transfer busy, size <= 2 GiB, safe
  file name, optional SHA-256 `resumeKey`, rejects `clipboardGroup` batches), opens the resumable
  target and replies `file_accept { fileName, resumeOffset }`; writes sequential `FileChunk`
  packets (64 KiB chunks, out-of-order / oversized / write failures return `file_error` and delete
  the partial); commits on `file_complete` and replies `file_done { fileName, fileSize }`;
  `file_cancel` and session teardown preserve non-empty resumable partials. View-only rejects raw
  `file_start` with "File transfer is disabled in view-only sessions." Tests:
  `HostIntegrationTests.hostReceivesResumableControllerFileAndRejectsViewOnly` (controller engine
  resumes a staged partial, verifies saved bytes/name, view-only advertises false and rejects raw
  `file_start`).
- **App** (`968dc9d`, CI green run `52203564274`): `AndroidHostFileReceive` delegates to
  `AndroidReceiveTargets` (MediaStore pending downloads on Android 10+, legacy
  `Downloads/DrishtiRemote` on Android 8-9 with storage permission, app-private resumable partial
  staging and final unique naming) and `HostEngine` passes it to each `HostSession`. Host tab adds
  a "Receive files" status row and an "Allow storage access" button requesting
  `WRITE_EXTERNAL_STORAGE` on Android 8-9.
- **Limits / manual QA**: controller -> host regular file transfers only; host-initiated sends,
  clipboard file batches (`clipboardGroup` rejected with `file_error`), host audio and host P2P
  remain unimplemented. Manual QA pending on Android 9/16 + Windows controller: send single/large/
  multi-file from Windows viewer, resume after cancel, cancel/decline, view-only block, Android 9
  storage permission prompt, Android 16 MediaStore save into `Downloads/DrishtiRemote`, confirm
  unique names and no partial leaks.

## Milestone 17 - Android host unattended password verifier (implementation complete; manual QA pending)

- **Core** (`c6e7e4f`): `HostHandshake.accept` accepts optional `unattendedVerifier`; `auth:"password"`
  uses the stored verifier and skips the approval callback (auto-accept, `viewOnly` preserved),
  while `auth:"code"` still builds a fresh verifier from the rotating one-time code and requires
  approval. Missing verifier returns `unattended_disabled` as before; invalid verifier returns
  `connections_disabled`; wrong password returns `auth_failed`. Tests:
  `HostIntegrationTests.unattendedPasswordConnectsWithoutConsentAndWrongPasswordFails` (existing
  `hostHandshakeRejectsUnattendedPassword` remains).
- **App** (`226d178`, test fix `fa4dfc2`): `HostUnattended` validates password (min 8 chars + confirm),
  creates `Srp.createVerifier`, encodes/parses Base64 salt + verifier and validates sizes.
  `AppSettings.hostUnattendedSalt`/`hostUnattendedVerifier` persist only the salted SRP verifier in
  DataStore (`SettingsStore.saveHostUnattendedVerifier`/`clearHostUnattendedVerifier`);
  `SettingsViewModel.saveHostUnattendedPassword` validates synchronously and stores the verifier,
  `clearHostUnattendedPassword` removes it. Host tab adds an **Unattended access** card (password +
  confirm fields in memory only, stored-state message, remove button) and passes salt/verifier via
  `AndroidHostService` extras to `HostEngine.HostLaunchConfig`; `HostEngine` parses the verifier and
  passes it to `HostHandshake`, logging only auth mode metadata. Changes apply on the next hosting
  start. Tests: `HostUnattendedTests` (validation, verifier round-trip/SRP verify, invalid stored
  values, sanitize) and `SettingsStoreTests.hostUnattendedVerifierPersistsAndClears`.
- **Security/limits**: password connections skip host approval by design; plaintext password is
  never persisted/logged (only Base64 salt + verifier in app-private DataStore); attended code path
  unchanged; view-only negotiation preserved. Manual QA pending on Android 9/16 + Windows
  controller: set/remove password, connect with unattended password, wrong password fails, one-time
  code still prompts approval, restart persistence, hosting applies updated verifier.

## Milestone 16 - Android host clipboard image sync (implementation complete; manual QA pending)

- **Core** (`254159e`): `HostClipboardSink.readImagePng`/`writeImagePng`; `HostSession` uses one
  clipboard snapshot with Windows precedence image before text, handles binary `ClipboardImage`
  packets from the controller (PNG signature + ≤12 MiB validation via `ClipboardRules.isValidImage`),
  answers `clipboard_get` with a binary `ClipboardText` or `ClipboardImage`, and extends the 700 ms
  poller/echo suppression to images. View-only ignores clipboard image packets and `clipboard_get`.
  Tests: `HostIntegrationTests.hostClipboardImageSyncsBothWaysAndViewOnlyBlocksIt` (request image,
  controller image write, no echo, host image change push, view-only blocking).
- **App** (`a297086`): `AndroidHostClipboard` implements `readImagePng`/`writeImagePng` via
  `AndroidClipboard`, caching image reads by clip timestamp/URI so repeated 700 ms polls do not
  re-read/re-encode the same image; writes (text and image) post to the main looper. Copied-file
  clipboard batches remain unimplemented (packets ignored), as do file transfer, host audio and P2P.
- **Manual QA** pending on Android 9/16 + Windows controller: copy image on Windows → paste on
  Android; copy image on Android while Host foreground → paste on Windows; PNG size >12 MiB ignored;
  text/image precedence; echo suppression; view-only blocks images; background-read limitation.

## Milestone 15 - Android host plain-text clipboard sync (implementation complete; manual QA pending)

- **Core** (`abbe42c`, test fixes `c5338c4`, `52be26c`): `HostClipboardSink`
  (`readText`/`writeText`); `HostSession` advertises `supportsClipboard = !viewOnly`, handles
  controller `clipboard_set` and binary `ClipboardText` by writing the text (truncated to 1 MiB)
  and suppressing the echo, answers `clipboard_get` with a binary `ClipboardText` packet, and runs
  a 700 ms clipboard poller for host-side text changes (initial clipboard snapshotted, 1.5 s
  applied-echo window). View-only sessions advertise `supportsClipboard=false` and ignore
  clipboard controls/packets. Tests: `HostIntegrationTests.hostClipboardTextSyncsBothWaysAndViewOnlyBlocksIt`.
- **App** (`9a1643a`): `AndroidHostClipboard` bridges `HostSession` to `AndroidClipboard.read`/
  `write` (writes posted to the main looper); `HostEngine` passes it to each `HostSession`.
  Android 10+ blocks background clipboard reads, so host polling only sees changes while the
  Drishti app is in the foreground; controller->host clipboard writes still work. Clipboard
  images/copied files, file transfer, host audio and P2P remain unimplemented.
- **Manual QA** pending on Android 9/16 with a Windows controller: initial `clipboard_get`,
  controller `clipboard_set`, copy on Android while Host foreground pushes to controller, no
  echo, view-only blocks clipboard, long text truncates at 1 MiB, background-read limitation.

## Milestone 14 - Cross-network polish and device-test fixes (in progress)

Follow-up polish after connecting Windows and Android across networks with a NetBird mesh VPN.

- **One-time code input formatting** (`4b7fa83`, `ed26642`, fix `e785a33`): core
  `OneTimeCode.formatInput` keeps letters/digits, strips whitespace/hyphens, uppercases, caps at 8
  characters and inserts the `XXXX-XXXX` hyphen once the fifth character arrives; the Connect
  security-code field stores a Compose `TextFieldValue` and places the cursor at the end after
  formatting, because a plain `String` field let fast typing insert characters before the newly
  inserted hyphen (`e785a33`; CI run `52086572034`). Password entry is untouched. Tests:
  `SrpTests.OneTimeCodeTests` formatting cases and `ConnectRulesTests` formatted-code validation.
- **Keep Android alive during active use** (`8599449`): `KeepAwakeRules.shouldKeepScreenOn`
  drives `FLAG_KEEP_SCREEN_ON` in `DrishtiRoot` while `SessionUiState.Connected` or
  `HostRuntime.state.isRunning`; `AndroidHostService` acquires a non-reference-counted
  `PARTIAL_WAKE_LOCK` (`WAKE_LOCK` permission) after `startForeground` and releases it on stop or
  failure so Android host sessions survive screen timeout/lock. Tests: `KeepAwakeRulesTests`.
  Limits: MediaProjection may render black frames while the physical screen is locked; aggressive
  OEM battery optimization can still stop background services (document exemption). **Android 15
  QPR1+/Android 16 OS policy (confirmed on Android 16 host, 2026-12-27):** locking the phone or
  pressing the power button automatically stops MediaProjection (`onStop`), so hosting ends even
  with the partial wake lock and unrestricted background; HostScreen now warns to keep the screen
  open/unlocked. Manual QA pending on Android 16 as controller and host with updated APK.
- **Viewer status bar** (`826a6a6`): `ViewerImmersive` keeps `FLAG_KEEP_SCREEN_ON`, shows the
  status bar (clock/battery/connectivity) with light icons over the black video background, hides
  only the navigation bar, and restores the previous status-bar appearance on dispose. Content
  uses `systemBarsPadding()` so the top toolbar sits below the visible status bar. Manual QA:
  verify status bar time/icons remain visible on Android 9/16 during a connected viewer session.
- **Host gesture coordinates and background keep-awake** (`e27132a`, `55de460`):
  `HostAccessibilityService` converts normalized taps/swipes using the real display bounds
  (`maximumWindowMetrics` on API 30+, `getRealMetrics` on older) so gesture coordinates match the
  MediaProjection frame instead of inset-adjusted `resources.displayMetrics`. `HostKeepAwakeOverlay`
  uses the user-granted **Display over other apps** (`SYSTEM_ALERT_WINDOW`) special access,
  requested from the Host tab: while hosting the foreground service adds a 1x1 transparent,
  non-touchable `TYPE_APPLICATION_OVERLAY` window with `FLAG_KEEP_SCREEN_ON` and removes it on
  stop/destroy, so minimizing Drishti to use another app does not let the phone sleep (manual
  power/lock still ends projection on Android 15 QPR1+/16). An earlier `WRITE_SETTINGS` /
  `SCREEN_OFF_TIMEOUT` approach (`4715df6`, `148c28e`) was replaced after the ColorOS Android 9
  device refused/ignored the write. Host UI shows permission status/button. Android 9
  verification (2026-12-27): the 1x1 `TYPE_APPLICATION_OVERLAY` with `KEEP_SCREEN_ON` stays
  present after Home (minimized), the partial wake lock remains held, and force-stop removes
  both. Manual QA pending on Android 16 for minimized keep-awake and tap accuracy.
- **Docs**: README (NetBird + JetBird steps, code-entry and keep-awake behavior), `AGENTS.md`,
  `docs/WINDOWS-PARITY.md` (cross-network test notes + QA), Windows README (NetBird section).

## Milestone 28 — retention, chat alignment, transfer UX, reconnect and auto-accept (2026-12-28)

- Settings **Recordings** list now honors `AppSettings.recordingListLimit` (default 10, 1–500) with
  5/10/25 chips plus a custom field, total-count summary, and confirms Delete; older recordings
  stay in the recordings folder. **Logs** card shows stored file count/size and deletes logs by
  age, keep-latest-N count, all, or one file after confirmation (`RotatingLog`/`AppLog` deletion
  APIs). Host settings add **Auto-accept files from controllers** (`hostAutoAcceptFiles`), and
  regular incoming file/offer prompts offer auto-accept-for-session trust on both host and
  controller. Android host incoming transfers now report progress to the Host tab, foreground
  notification, and a Cancel receive action; outgoing host pause uses authoritative session pause
  state and progress preserves paused state; viewer/host chat bubbles align own messages right
  and incoming left. Reconnect authentication failures restore the closed overlay and ask for the
  current one-time code or unattended password; viewer video frames are collected inside
  `RemoteVideoSurface` so only that composable recomposes per frame. Tests cover retention
  limits/deletion, settings persistence and recording list limits; CI green run `52294746217` on
  `04ba38b`.

## Milestone 29 — outgoing cancel/dismiss cleanup, transfer state and session resilience (2026-12-29)

- Host `HostSession.requestCancelOutgoingFile()` wakes prepare/accept/pause/complete waits, sends
  `host_file_cancel` (including pre-start pending cancel handling), clears `outgoingFile`, and
  lets the next send start immediately; `HostEngine.cancelFileSend()` notifies the remote session
  explicitly and `dismissFailedFileSend()` clears the retry card/notice without it reappearing.
- Clipboard file-sync and clipboard polling child loops isolate exceptions so one bad provider
  entry cannot cancel the whole Android host session; per-packet control exceptions are ignored
  without ending the session, and host session/setup errors log only the exception type. This
  addresses unexpected Android-host session drops (Windows logs showed host-closed sessions
  around 9–11 minutes).
- Tests: core `HostIntegrationTests` covers `requestCancelOutgoingFile()` cancel + next send;
  app `HostRuntimeChatTests` covers session-scoped auto-accept on file-offer prompts. CI run
  `52490512409` green (core tests, debug APK, app unit tests, lint, unsigned release R8 check).
  Docs updated: README, `AGENTS.md`, `docs/PLAN.md`, `docs/WINDOWS-PARITY.md`.

## Milestone 30 — paused byte parity, session-scoped transfer UI and audio capture fallbacks (2026-12-29)

- `HostSession` reports a progress update immediately when an outgoing send pauses so Android's
  paused byte count matches the chunks the controller already received instead of lagging behind
  the 100 ms progress interval.
- `HostEngine` clears `activeFileSend`/`activeFileReceive`/`failedFileSend`/`fileSendNotice`/retry
  state when a controller session ends (new `HostRuntime.clearSessionFileState`), so reconnecting
  starts with clean transfer UI; chat remains intentionally ephemeral per session.
- `HostAudioCapture` tries the device's native output sample rate and 48 kHz/44.1 kHz in
  stereo/mono, converts/resamples to 48 kHz stereo 16-bit chunks through the pure-Kotlin
  `HostAudioPcmConverter`, treats `isRunning` as the capture thread/live record, logs start/stop
  failure reasons, and avoids busy-spinning on zero-length reads. `HostEngine` logs audio start
  failure detail/state; Host tab shows a warning if **Share system audio** is enabled for a run but
  capture is not active. Tests: `HostAudioPcmConverterTests` (48 kHz stereo passthrough, mono
  duplication, 96 kHz/24 kHz resampling, partial-frame carry) and
  `HostRuntimeChatTests.clearSessionFileStateRemovesOnlyEndedSessionUi`.

## Milestone 31 — stabilization QA fixes (2026-12-30)

- `HostRuntime` tracks the session that produced `chatNotice` and `removeChatThread` clears the notice only for that session, preventing a stale "New chat message from ..." banner from surviving reconnect while unread counts reset. Test: `HostRuntimeChatTests.removeChatThreadClearsOnlyItsChatNotice`.
- `HostAccessibilityService` refreshes focused `AccessibilityNodeInfo` text/selection before remote text insertion and cursor edits (including `typeText`), fixing dropped characters when a controller types quickly. Verified on an Android 16 host with rapid digit input; disconnect now logs `disconnected` via the matching Windows graceful-disconnect fix.
- Docs updated: `AGENTS.md`, `docs/PLAN.md`.

## Milestone 32 — relay websocket scheme fix and P2P QA (2026-12-30)

- `WebSocketUrls.kt` converts `ws://`/`wss://` to `http://`/`https://` before OkHttp's `HttpUrl`/WebSocket client, fixing Android relay host registration and relay controller sessions that previously failed synchronously. Used by `RelayHostConnection.open` and `RelaySession.open`; test `HostTransportTests.relayWebSocketUrlsMapToHttpForOkHttp`.
- Real-device Android 16 host + Windows relay QA: relay connected (`onlineHosts: 2`), relayed session upgraded to Direct P2P, and host P2P disabled cleanly fell back to Relay. Windows companion `UdpTransport.CloseAsync` drains queued frames before `bye` so Direct P2P disconnect reports `disconnected` (Windows commit `f2789dd`). Docs updated: `AGENTS.md`, `docs/PLAN.md`.

## Milestone 33 — Android controller to Windows host QA (2026-12-30)

- Direct TCP Android controller session to a Windows host passed: approval, remote touch/mouse (launched a Windows taskbar app), on-screen Keys text entry into Notepad (verified through clipboard), host clipboard file batch saved to Android `Downloads/DrishtiRemote`, manual phone/host clipboard round-trip via `Copy to phone` / `Send phone clipboard`, and graceful disconnect (`disconnected`). No app changes; verified on Android 16 (`0.1.0-dev.160`).

## Milestone 34 — network-change recovery and final device QA (2026-12-30/31)

- `TcpTransport.connect` now uses a 12 s `Socket.connect` timeout with cancellable socket close; `SessionViewModel.openDirectTransport` registers a default-network callback and cancels/retries an in-flight direct/LAN connect when Android switches networks (up to 2 retries). Test: `TransportTests.connectTimeoutMustBePositive`. Verified live: start direct Connect with Wi-Fi disabled, enable Wi-Fi, consent appears on the Windows host and the session connects without tapping Connect again.
- Additional manual QA passed: hardware key events forwarded to Windows Notepad; host background keep-awake overlay kept screen awake past a 5 s screen timeout while minimized; screen lock/power stopped host screen capture; font scale 1.3 and `wm density 480` rendered pages; TalkBack bound and Drishti semantics tree available. All temporary device settings restored.
- Release QA (2026-12-30/31): tagged and published stable `v0.1.0` (Release workflow green; APK and `.sha256` attached). Verified in-app update on device from 0.1.0-preview.2: detected 0.1.0, downloaded and verified, installed over the existing package with data preserved, relaunched as 0.1.0.

## Milestone 35 — networking refinements (2026-12-31)

- **Mid-session P2P→relay failover:** `FailoverTransport` wraps the direct UDP path and a retained
  relay session (`PumpedRelayTransport` backed by the still-running negotiation reader). Frames use
  a 14-byte `DRF1` header with per-direction sequence numbers and cumulative ACKs; out-of-order
  frames (≤512 frames/64 MiB) are buffered, duplicates dropped, and if UDP makes no ACK progress
  for ~4 s, fails a send, or closes unexpectedly the sender switches to the relay, silently aborts
  UDP without a graceful `bye` (`UdpTransport.abort()`), and replays unacknowledged frames from the
  last cumulative ACK. A graceful UDP `bye` from the peer also triggers relay failover while the
  retained relay is alive instead of closing the session. `P2PNegotiator` offers version 3 with
  `failover: true`, keeps the relay reader alive on success (`retainsRelay=true`), and legacy
  v1/v2 upgrades keep the old direct-with-relay-closed path. Host/controller services retain the
  relay transport, and `FailoverAwareTransport.onSwitchedToFallback` updates selected transport,
  active-session labels, viewer state and history to Relay. Tests: `FailoverTransportTests`
  (primary round-trip, blackhole replay/dedup both directions, immediate failover on primary close,
  graceful UDP bye switches both sides to relay, close semantics), updated `P2PSessionTests` (relay
  stays open until session end).
- **HTTP proxy support:** `ProxyRules` normalizes/validates optional `http://`/`https://` proxy URLs
  (blank = direct; rejects credentials/paths/queries/fragments), `AppSettings.proxyUrl` /
  `SettingsStore` persist it, Settings → **Network** exposes the field (save/validation), and
  `RelaySession.open` / `RelayHostConnection.open` configure OkHttp's HTTP proxy when set. Tests:
  `ProxyRulesTests`, `SettingsStoreTests.proxyUrlPersistsNormalizedAndClearsWhenBlank`.
- **IPv6 / NAT polish:** direct TCP connections resolve all addresses and race IPv6/IPv4 with a
  250 ms happy-eyeballs stagger (`TcpTransport.connectAddresses`, cancellable, closes all in-flight
  sockets); host direct-address hints include bracketed IPv6 unique-local/global addresses sorted
  after private/public IPv4 and exclude link-local/loopback. Tests: `TransportTests` fallback +
  localhost connect.
- **Manual relay check (parity with Windows 2026-12-31, commit `1e4043e`):** `HostEngine` makes one relay attempt at host start and does not run a 5-second retry loop; failures/disconnects set `HostUiState.relayCanCheck=true` and status `Relay unavailable`/`Relay disconnected`. Host tab adds **Check relay** (`AndroidHostService.checkRelay` → `ACTION_CHECK_RELAY` → `HostEngine.checkRelay()`), starting a single new attempt when none is active. Test: `HostRuntimeRelayTests`.
- **Live mid-session P2P→relay failover QA + fixes (2026-12-31, commits `7dbd3e2`, `d618e60`, `3f02a7a`; Android CI run `52932334037` green):** Windows host + Android 16 controller (`00116648K001802`) connected Direct P2P over NetBird, with controller relay TCP routed through `adb reverse` + local HTTP proxy. Disabling Android mobile data triggered `Direct P2P path failed; continuing over relay.` in ~4 s, host and Android UI switched to Relay, video kept streaming at ~20 fps, and Android→Windows encrypted chat arrived during the failover session. Mirrored Windows failover fix (abort UDP without `bye`, graceful `bye` triggers failover), fixed `SessionViewModel.reattachHeldSession` to restore failover listener, reconnect logic, `recordingManager.onConnected` (Record button visibility), and current transport label; viewer panels now use `imePadding()` so Chat/Keys move above the keyboard, and stream controls use FlowRow chips (no nested horizontal scroll rows) so vertical scrolling works consistently. Installed CI debug APK `0.1.0-dev.174` on A015 and verified Chat panel moves above keyboard, settings panel scrolls from multiple touch points, and Record is visible. Proxy setting cleared, `adb reverse` removed, session disconnected, temp proxy stopped after QA.
- **Networking refinements (Milestone 35, commit `384401a`):** relay hosting also has optional HTTP proxy support (Settings → Network), happy-eyeballs IPv6/IPv4 direct TCP, IPv6 direct-address hints, and P2P failover.
- CI run `52868324332` green (core tests, debug APK, app tests, lint, unsigned release R8 check).
- **Live HTTP proxy QA (2026-12-31, Android 16 `00116648K001802` `0.1.0-dev.170`):** Android controller and Android host both registered/connected through an HTTP proxy (Settings → Network `http://127.0.0.1:8080`) via adb reverse; OkHttp used absolute-form `GET http://…/ws/control` / `/ws/host` → `101 Switching Protocols`. Windows host + Android controller session streamed video; Windows controller + Android host session streamed Android screen; both disconnected cleanly. Proxy settings/state cleared after testing.
- **Live IPv6/NAT QA over NetBird (2026-12-31):** Android 16 on cellular (Wi-Fi off, JetBird connected) + Windows on Wi-Fi/NetBird connected; Android Direct TCP sessions to Windows over NetBird IPv4 (`100.112.185.212:47821`) and bracketed IPv6 (`[fd7c:60b7:559b:87d5:dcae:8f4d:f0b6:4ed]:47821`) both streamed and disconnected cleanly. Windows Home showed bracketed NetBird/Wi-Fi IPv6 direct addresses and listened dual-stack. NetBird is an overlay, so it validates cross-network direct/IPv6 connectivity but not Drishti public-NAT UDP hole punching or point 2 UDP-only failover; app data cleared afterwards.

## Remaining milestones (planned, starting 2026-12-30)

Ordered cross-platform plan; mirrored in the Windows repo's `docs/ROADMAP.md`.
**Microphone capture is intentionally last.**

1. **Stabilization, manual QA and stable release gate** — Android 16 host + Windows controller QA
   (file cancel/dismiss/next send, paused byte parity, session cleanup after reconnect,
   right-side pane, reconnect formatting, system audio, clipboard, view-only, real-NAT P2P,
   lock/screen-timeout/battery behavior); Windows manual E2E (DPI/multi-monitor, LAN/direct/relay/
   P2P, recording/playback, audio, files, chat, update install on a tagged release); Android manual
   checklist (TalkBack, tablet/large font, audio focus, update over release, R8 smoke test); tag
   stable release.
2. **Networking refinements** — mid-session P2P → relay fallback, HTTP proxy support, broader
   IPv6/NAT polish.
   - Status (2026-12-31): done — mid-session P2P→relay failover, HTTP proxy support for relay WebSockets, and IPv6/NAT polish (happy-eyeballs direct TCP, bracketed IPv6 direct-address hints) are implemented and tested; manual cross-NAT/public-UDP validation still needs a public relay testbed.
3. **Windows service / unattended mode** — Windows service, session-0 capture limitations,
   UAC elevation/secure desktop support.
   - Status (2027-01-01): done on Windows — headless `--host` unattended host, session host presence, `--service` supervisor launching per-user interactive helpers (avoids session-0 capture), `service.ps1`, restart as administrator, secure-desktop pause/notice; capturing the secure-desktop UAC prompt itself intentionally unsupported/documented. Android has no Windows service component.
4. **Linux host + controller** — X11/Wayland capture, uinput/Portal input, shared core/UI
   (Android host/controller already exists).
   - Status (2027-01-01): initial support on Windows repo — shared Avalonia/headless app builds for `net11.0`, native X11 capture/input, Wayland `grim` capture + `/dev/uinput` input, text clipboard via CLI tools, XDG autostart, Linux CI build/publish/smoke job and Linux release tar. Remaining: xdg-desktop-portal/PipeWire Wayland capture, per-monitor selection, Linux audio, clipboard images/files, Wayland non-ASCII text, Linux updater, live Linux hardware QA. Android unchanged.
5. **Media and performance** — compressed audio codecs (Opus), H.264/AV1 hardware encoding,
   WebRTC transport option, recording export (Android MP4) and Android-host recording.
   - Status (2027-01-01): Windows/Linux built-in recording player exports `.drishtirec` to standard Motion JPEG AVI (`RecordingAviExporter`, 3 tests) plus variable-frame-rate QuickTime MOV with optional resolution/JPEG re-encoding (`RecordingMovExporter`); Android adds **Export MP4** (H.264 `MediaCodec` + `MediaMuxer`, video-only, SAF destination, progress/Cancel, JVM tests), **variable-frame-rate/constant timing and 1920/1280/720 px resolution options** for MP4 re-encoding, and **Android-host recording** (Host tab **Record host screen** writes local `.drishtirec` files using the shared recorder/player/export pipeline). Compressed host audio is implemented via negotiated **IMA ADPCM** (packet kind 7, ~4:1, PCM fallback) on Windows and Android; Opus remains future. Remaining: Opus/other modern codecs, H.264/AV1 streaming hardware encoding, WebRTC, and variable-rate AVI (AVI is inherently constant-rate; VFR is offered in MP4/MOV). Android MP4 export and host recording passed manual device QA on Android 16 A015 on 2027-01-01.
6. **Security and release hardening** — external audit, SPAKE2/Noise + post-quantum exploration,
   Windows binary/update code signing, SHA-pinned Actions, dependency review, parser/relay fuzzing.
7. **UX and platform extras** — QR pairing, controller-to-controller sessions/multi-viewer polish,
   custom themes/localization, window-level Avalonia UI tests, MediaStore-pending resumable
   staging, accessibility and large-screen/font polish.
8. **Microphone capture (final milestone)** — opt-in **Android host microphone → Windows
   controller** (explicit consent, Android microphone foreground-service type/privacy indicator,
   alongside or instead of system audio, viewer Mute/Unmute/volume, never recorded/logged unless
   explicitly enabled, view-only allowed); optionally extend to Windows/controller microphone →
   Android host (bidirectional voice audio).

## Later / ideas

Historical milestones 15–30 above are complete; remaining work is tracked in the ordered list
above and mirrored in the Windows repo's `docs/ROADMAP.md`. Additional ideas to revisit later:
Android audio output device controls and Android host device polish.

**Deferred architectural option: libp2p.** libp2p is intentionally deferred to a later stage and
is not implemented now. The current custom transport stack (direct TCP happy-eyeballs, self-hosted
WebSocket relay, UDP hole punching, and retained-relay mid-session failover) supports LAN/NAT and
self-hosted-only operation without NetBird or a hosted third-party service. A future evaluation
could consider libp2p transports (QUIC/TCP/WebTransport), circuit relay, and DCUtR hole punching
to replace or augment the custom relay/P2P layer and to ease a future browser client. Reasons to
defer: a reachable self-hosted relay/bootstrap node is still required; libp2p peer IDs/Noise do not
replace Drishti's one-time code, approval, stored SRP verifier, view-only enforcement, or
SRP/AES-GCM session security; the C#/.NET libp2p ecosystem is less mature than the shared
Windows/Linux core requires; and adoption would be a large cross-platform transport rewrite. Any
future work should be a new protocol version with compatibility and security review. See the
Windows repo `docs/ROADMAP.md` for the full note.
