# Drishti Remote for Android

<p align="center">
  <img src="assets/branding/drishti-256.png" width="112" height="112" alt="Drishti Remote icon">
</p>

**दृष्टि** (Drishti) means *vision*. Drishti Remote for Android is the Android controller for
[Drishti Remote](https://github.com/NaveenKumarYeluri/drishti-remote): connect from an Android
phone or tablet to a Windows or Linux PC and view its screen, control mouse and keyboard, sync
the clipboard, and transfer files, with end-to-end encryption.

> **Status:** Android remote desktop now works in **both directions** (Milestones 1-27
> implemented or in polish, covered by JVM tests plus CI build/lint/R8 checks): controller sessions mirror
> the latest Windows controller-visible features through Direct P2P UDP hole punching (`86ccdf2`)
> plus IPv4/IPv6 multi-port P2P candidates, release polish (cancellable resume-hash progress with an in-memory key cache, cancellable
> final-copy progress, audio-focus handling), and Android can now **host** screen-sharing
> sessions for controllers (attended one-time code + approval or optional unattended password
> verifier, direct TCP, LAN discovery and
> self-hosted relay, MediaProjection screen capture, Accessibility gesture/text/raw-key input). Manual QA
> on a real phone + Windows host and the `v0.1.0` tag are the remaining release steps. A signed
> preview APK is available on the
> [Releases page](https://github.com/NaveenKumarYeluri/drishti-remote-android/releases)
> (`v0.1.0-preview.2`, pre-release).

## What the app does

- **Controller for Drishti Remote hosts** (Windows today, Linux when available). Android can also
  host screen-sharing sessions for Windows/Android controllers from the **Host** tab.
- **Host this device (MVP)** - 9-digit device ID, rotating one-time code + approval dialog,
  optional unattended password (only a salted SRP verifier is stored; password connections skip
  the Allow prompt), direct TCP (`47821`) + LAN discovery + optional relay (`/ws/host`), MediaProjection screen
  capture (JPEG, quality/FPS/scale/pause from `set_stream`, configurable longest-side cap
  1280/1920/2560 px defaulting to 1920; rotation/display-size changes automatically resize the
  virtual display and re-announce `session_info` so controllers refresh display choices),
  AccessibilityService tap/swipe/long-press/wheel input plus best-effort keyboard control
  (Back/Home/Recents/lock/screenshot global actions, volume/media keys, text editing
  Backspace/Delete/Enter/arrows/Home/End in focused fields, Ctrl+A/C/X/V clipboard shortcuts;
  secure fields/some custom apps may restrict accessibility editing),
  plain-text, PNG-image (≤12 MiB) and copied-file clipboard sync both ways (≤8 files, ≤16 MiB
  each, ≤32 MiB total; precedence copied files → image → text;
  controller `clipboard_get`/`clipboard_set`/binary text and image packets plus 700 ms host
  clipboard polling with echo suppression; image and file reads cached by clip timestamp/URI; works while
  the Android app is foreground — Android 10+ blocks background clipboard reads), incoming
  controller file transfers prompt **Accept/Decline** for regular files (with an option to
  auto-accept from that controller for the rest of the session; Host settings also offer
  **Auto-accept files from controllers**; clipboard file batches still apply automatically after
  the final file) and save to `Downloads/DrishtiRemote` (resumable,
  2 GiB cap, unique names, view-only blocked; Android 8-9 asks for storage permission in the Host
  tab; Host tab and the foreground notification show receiving progress with Cancel receive), **Send file** per active controller from the Host tab (SAF picker, progress with bytes/total,
  Pause/Resume, Cancel, Retry and Dismiss, explicit `host_file_cancel` and state cleanup so the controller clears pending/progress and the next send starts immediately, progress reported at the exact sent offset when paused so both sides agree, resumable 2 GiB cap, hidden and blocked for view-only sessions; stale file-send cards/notices/retry state are cleared when the controller session ends so reconnecting starts clean like chat),
  encrypted in-session **host chat** with unread badge, ephemeral transcript and reply box, and
  long response timeouts (75 s) so remote users have time to Accept/Decline file offers, optional **Share system audio** for the host
  (off by default; Android 10+, requires audio capture permission; streams media/game playback
  capture as 48 kHz stereo PCM to controllers, works in view-only, never recorded or logged),
  Direct P2P (relay sessions upgrade to encrypted IPv4/IPv6 UDP hole punching with multiple candidate ports per address family when the relay advertises
  it; Host tab toggle on by default; clean relay fallback; the relay session stays on standby so a later UDP failure continues over the relay with replay/dedup and updates labels/history to Relay), host session history (each accepted
  controller session is recorded in the local Sessions list with controller name, route,
  view-only, auth mode, duration and outcome), manual **Check relay** on the Host tab when the
  relay is offline (one attempt at host start, no background retry loop; tap after starting or
  fixing the relay), and an ongoing foreground-service
  notification; view-only controllers are supported (and clipboard/file transfer is blocked in
  view-only). **Keep the phone
  unlocked and Drishti Remote open while hosting:** on Android 15 QPR1+ / Android 16 the system
  automatically stops MediaProjection when the screen is locked or the power button is pressed,
  ending the hosted session; a partial wake lock and battery-unrestricted background status keep
  the CPU and network alive but cannot override this OS policy. To keep the screen awake after
  minimizing Drishti to use another app, grant **Display over other apps** (Settings -> Special
  app access -> Display over other apps) from the Host tab: while hosting, Drishti shows a tiny
  invisible non-touchable overlay that keeps the screen on, and removes it when hosting stops
  (manual power/lock still ends screen sharing on Android 16). MediaProjection may also show
  black frames while the physical screen is locked.
- **All three connection routes** from the Windows app:
  - **LAN discovery** - nearby PCs appear automatically (UDP `47825`, `DRISHTI_DISCOVERY_V1`).
  - **Direct TCP** - `host` or `host:port` (default `47821`).
  - **Relay** - 9-digit device ID through a self-hosted relay server (`ws://` or `wss://`).
- **Direct P2P (UDP hole punching)** - relayed sessions upgrade automatically to an encrypted
  direct UDP path (`DRU1`, IPv4 or IPv6) when the relay advertises P2P and the host allows it
  (Windows host, or Android host with **Direct P2P** enabled in Hosting settings, on by
  default), falling back cleanly to the relay if hole punching fails. Each peer gathers up to
  four UDP candidate ports (two per available address family) and probes all IPv4/IPv6 candidates;
  older version 1/2 peers stay compatible. Viewer, host and history label the route
  **Direct P2P**. If UDP stops making progress mid-session (for failover-capable peers), frames
  replay over the retained relay session with duplicate suppression and the route switches to
  **Relay** without reconnecting (IPv6 needs IPv6 connectivity on the relay and both peers).
- **HTTP proxy support** - an optional HTTP/HTTPS proxy URL in **Settings → Network** routes relay
  WebSocket connections (hosting and connecting) through an HTTP CONNECT proxy. Leave it blank for
  a direct connection; proxy credentials and URL paths are rejected. Local direct-address hints
  now include bracketed IPv6 addresses, and direct TCP connections race IPv6/IPv4 addresses so a
  filtered family does not stall the connection.
- **End-to-end security** - SRP-6a (RFC 3526 2048-bit group, SHA-256) with the host's one-time code
  or unattended password, then AES-256-GCM session packets with directional keys and counter
  nonces. The relay only forwards ciphertext. The security-code field auto-inserts the
  `XXXX-XXXX` hyphen, uppercases letters, ignores spaces/extra hyphens, caps at eight characters
  and accepts pasted formatted codes; the unattended-password field is unchanged.
- **Keeps the device awake while active** - the viewer keeps the screen on while a session is
  connected, and Host mode keeps the screen on while the app is visible and holds a partial wake
  lock in its foreground service so CPU/network work survives screen timeout. **Android 15 QPR1+ /
  Android 16 policy:** locking the phone or pressing the power button stops MediaProjection and
  therefore ends Android hosting; keep the Host screen open and the phone unlocked while hosting
  (background/battery settings cannot override this). Exempt Drishti (and NetBird/JetBird) from
  aggressive OEM battery optimization if background sessions are still suspended.
- **Modern Compose UI** - Material 3 with dynamic color, dark/light/system theme, adaptive
  navigation bar/rail for phones and tablets, TalkBack labels, and compact layouts.
- **Viewer and input** - live JPEG stream, view-only mode, direct-touch and trackpad gestures,
  keyboard/IME text and sticky modifiers, multi-monitor switching with live display-list refresh
  when the host re-announces its layout, quality presets, file transfer with percent and byte progress,
  Pause/Resume, Cancel and Retry after failures (including unknown-size content providers spooled
  to a temporary cache copy), encrypted chat with unread count (own messages right-aligned,
  incoming left-aligned), reconnect code/password prompt on authentication failure, and a
  process-wide controller session holder that keeps the connection alive across Activity
  recreation/backgrounding. Video frames are collected inside a dedicated surface composable so
  only that subtree recomposes per frame.
  quality labels and copyable diagnostics. The viewer keeps the Android status bar (clock,
  battery, connectivity) visible with light icons on the black background and hides only the
  navigation bar.
- **Clipboard and chat** - clipboard text, PNG images and copied-file batches with optional
  auto-sync and echo suppression; encrypted in-session chat with unread badge, focus isolation,
  and own/incoming bubbles aligned right/left in both viewer and host chat.
- **File transfer both ways** - 2 GiB limit, 64 KiB chunks, progress and cancel, safe file names,
  resumable transfers with staged partials, cancellable "Preparing" resume-hash progress with an
  in-memory per-file key cache, a cancellable "Finishing" final-copy progress stage for large
  saves, and clipboard copied-file batches. Android hosts show incoming and outgoing transfer
  progress in the Host tab, the foreground notification, and the viewer card; regular offers can
  be trusted for the rest of the session or auto-accepted globally on Android hosts. Cancel and
  Dismiss send `host_file_cancel`, clear the retry card/notice, and release the outgoing transfer
  slot so the next send never reports another transfer in progress. Paused sends report their
  current offset so the phone and controller show the same byte count, and file-transfer notices,
  failed/retry cards, and progress state are cleaned up when the controller session ends (chat
  and transfer UI are session-scoped and not carried into a reconnect). Background clipboard/file
  errors are isolated from the session loop, and host session/setup failures are logged by
  exception type for diagnosis. Host system audio capture tries the device's native sample rate
  and mono/stereo formats with a 48 kHz stereo converter fallback, logs start/stop failures, and
  warns in the Host tab when audio sharing is not active; Android 10+ and capturable media/game
  playback are required (apps can opt out of playback capture).
- **Session recording, MP4 export, and playback** - local video-only `.drishtirec` recordings
  from the viewer **Record** button and from the Android host **Host** tab (**Record host screen**),
  with REC indicator, auto-save, Settings list with a configurable latest-N limit (5, 10, 25, or
  custom 1–500; older recordings stay in the folder), Play, Share, and delete with confirmation,
  in-app player and FileProvider sharing. Each recording can be exported to an H.264 MP4 with
  **Export MP4** (Android `MediaCodec` + `MediaMuxer`, video-only, original variable frame timing
  by default or constant rate, re-encoded to 1920/1280/720 px longest side, progress/Cancel,
  saved through the system file picker).
- **Host system audio playback and sharing** - optional host **Share system audio** (Windows, or
  Android 10+ hosts via Host tab playback capture with `RECORD_AUDIO`); 48 kHz stereo PCM over
  packet kind 6, or negotiated IMA ADPCM (packet kind 7, ~4:1 smaller) when both peers support it
  with automatic PCM fallback, Mute/Unmute in the viewer, Android audio-focus pause/duck/resume
  handling, view-only allowed, never recorded or logged.
- **Address book and history** - saved PCs with names, groups, favorites, search/filter, inline
  editing, per-device relay URL overrides, stable target ids, and session history for both
  controller connections and hosted controller sessions (Host session/Controller session labels,
  auth mode, route, duration, outcome, clearable).
- **Diagnostics** - rotating privacy-safe logs with SAF export; no secrets, clipboard, chat, screen
  or file contents logged. The Logs card can delete logs by age (older rotated files and trimmed
  active lines), keep only the latest N files, delete all, or delete individual files, and shows
  the stored file count/size.
- **Auto-update from GitHub Releases** - optional, with daily, weekly (default), monthly, or custom
  every-N-days checks; SHA-256 verified APK; in-place updates with no package conflicts.

## Connect across networks without a VPS or public IP (NetBird mesh VPN)

If the Windows host and this Android phone are on different networks (for example phone on mobile
data and laptop on a mobile hotspot) and neither has a public IPv4 address, use a private
[NetBird](https://netbird.io) mesh VPN. It is a free/open-source WireGuard-based overlay (Cloud
Free tier: up to 5 users and 100 machines, no VPS or public IP needed). NetBird sees connection
metadata, but WireGuard and Drishti's SRP-6a + AES-256-GCM encryption protect your screen, input,
clipboard, files, chat and audio end to end.

1. **Create the network:** sign up at `https://app.netbird.io` and choose **Peer-to-Peer Network**
   (not Remote Network Access; that mode is for reaching a whole LAN with a routing peer).
2. **Windows host:** install the official NetBird Windows client and connect it. Find the PC's
   NetBird IP with `netbird status --ipv4` (for example `100.112.185.212`; the `/16` shown in the
   app is only the prefix length). Then allow Drishti's direct port (PowerShell as Administrator):
   ```powershell
   New-NetFirewallRule -DisplayName "Drishti Host 47821 (NetBird)" `
     -Direction Inbound -Protocol TCP -LocalPort 47821 `
     -RemoteAddress 100.64.0.0/10 -Action Allow
   ```
3. **Android controller:** install **JetBird** from F-Droid (`dev.bg.jetbird`; the official NetBird
   app also works, but do not mix signing sources). In the NetBird dashboard create a setup key
   (**Setup Keys -> Create**). In JetBird enter the management server URL
   `https://api.netbird.io` (not `app.netbird.io`), choose **Add this device with a setup key**,
   paste the key, connect, and accept Android's VPN permission. Android permits only one active
   VPN at a time.
4. **Connect with Drishti:** start the Windows host, then in this app open **Connect -> Direct**,
   enter `<Windows NetBird IP>:47821` (for example `100.112.185.212:47821`), enter the host's
   one-time code and approve the request on the PC. No relay server, Caddy, domain, certificate,
   DDNS, public IP, or router port forwarding is needed.
5. **Reverse direction (Android as host):** start hosting from the **Host** tab and approve
   MediaProjection/Accessibility, then on Windows Drishti choose **Connect -> Direct** and enter
   `<phone NetBird IP>:47821`. Keep the Android host awake: Drishti now holds the screen on and a
   host wake lock while hosting; also disable aggressive battery optimization for Drishti and
   JetBird if the tunnel drops while the screen is off.

If NetBird cannot punch through carrier NAT it automatically falls back to its own encrypted
relay; sessions still work with slightly higher latency and mobile-data usage. Keep JetBird
connected for the duration of the session.

## Install and updates

Signed builds are published on the
[GitHub Releases page](https://github.com/NaveenKumarYeluri/drishti-remote-android/releases) as
`DrishtiRemote-android-<version>.apk` plus a `.sha256` checksum. Install the first APK manually;
later versions update in place from inside the app (same `applicationId`, same signing key,
higher `versionCode`). Tags with a suffix such as `v0.1.0-preview.1` are published as pre-releases.

**Debug vs release builds:** release APKs from GitHub Releases share one signing key and update in
place. CI **debug** APK artifacts are signed with a separate persistent debug key; they update
other CI debug builds in place but cannot update (or be updated by) release builds. If a package
conflict is reported, you are switching between tracks or coming from a debug artifact built
before 2026-12-27 (which used ephemeral signing keys): uninstall the old app once (this clears its
local data), then install the new APK. The in-app updater also blocks signature-mismatched updates
with a clear message instead of failing at the system installer.
See [docs/UPDATES.md](docs/UPDATES.md).

## Future transport direction (libp2p)

Drishti Remote Android does **not** currently use libp2p. The shared custom transport stack (direct TCP with happy-eyeballs IPv6/IPv4, self-hosted relay WebSockets, UDP hole punching, and mid-session P2P to relay failover) already works cross-network without NetBird or a hosted third-party service; NetBird remains an optional WireGuard overlay documented in the Windows README.

[libp2p](https://libp2p.io) is recorded as a later-stage architectural option. A future R&D milestone could evaluate libp2p QUIC/TCP/WebTransport, circuit relay, and DCUtR to complement or replace the custom relay/P2P layer and to ease a future browser client. It is deferred because libp2p still requires a reachable relay/bootstrap node, app-level authentication (one-time code, approval, SRP verifier) and SRP/AES-GCM session security remain Drishti's responsibility, the C#/.NET libp2p ecosystem is less mature than the shared Windows/Linux core needs, and the migration would be a large cross-platform transport rewrite. See the Windows repo's `docs/ROADMAP.md` for the full deferred-option note.

## Build

GitHub Actions is the authoritative build. Locally you need JDK 17+ (JDK 21 recommended) and the
Android SDK (platform 37.1, build-tools 37+).

```bash
./gradlew :core:test                 # pure-JVM protocol/crypto tests (fast)
./gradlew :app:assembleDebug         # debug APK
./gradlew :app:lintDebug             # Android lint
./gradlew :app:assembleRelease       # unsigned unless release env vars are set
```

Local builds are resource-heavy. If you build on a low-memory machine, cap Gradle:
`GRADLE_OPTS="-Dorg.gradle.workers.max=2 -Dorg.gradle.jvmargs=-Xmx2g"` (already the default in
`gradle.properties`) and prefer `:core:test` while iterating.

## Repository layout

```
app/                     Android app (Jetpack Compose, Material 3)
core/                    Pure Kotlin/JVM library: SRP-6a, AES-GCM channel, protocol codecs,
                         handshake, TCP/relay/UDP transports, P2P hole punching, LAN discovery
assets/branding/         Shared Drishti icon assets
docs/                    Architecture, protocol notes, update design, plan, contributing
gradle/libs.versions.toml Pinned toolchain and dependency versions
.github/workflows/       CI and signed release workflows
AGENTS.md                Compact handoff guide for AI contributors
```

## Documentation

- [AGENTS.md](AGENTS.md) - project state and handoff notes for AI contributors
- [docs/PLAN.md](docs/PLAN.md) - milestones, small-commit breakdown, acceptance criteria
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) - modules, session lifecycle, app layers
- [docs/PROTOCOL.md](docs/PROTOCOL.md) - Android implementation notes for protocol v1
- [docs/UPDATES.md](docs/UPDATES.md) - seamless updates and auto-update design
- [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md) - commit, privacy and resource rules
- Windows host, relay server and full protocol reference:
  [NaveenKumarYeluri/drishti-remote](https://github.com/NaveenKumarYeluri/drishti-remote)

## Privacy

The app has no accounts, no analytics, and no telemetry. Settings, saved devices and history stay
on the device. The only outbound requests are to the host/relay you choose and, when update checks
are enabled, GitHub's public Releases API. Signing keys and local configuration never enter git.

## License

Licensed under the **GNU Affero General Public License v3.0 or later (AGPL-3.0-or-later)**. See
[LICENSE](LICENSE).
