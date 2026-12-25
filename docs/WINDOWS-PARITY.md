# Windows parity tracker and known issues

The Windows repository (`NaveenKumarYeluri/drishti-remote`, local sibling checkout
`../windows-remote-access-application`) is the protocol source of truth. This file tracks which
Windows features are already mirrored in the Android controller, what is still missing, and known
Android bugs/limitations so the next session can pick up without re-reading the whole Windows app.

Last synced: **2026-12-26**, Windows `main` at `81a9b00` (local session recording + playback
committed in `2b59a51`, docs `81a9b00`; no wire-protocol delta). Android `main` includes the
follow-up commits listed below; verify the latest CI run with `gh run list --limit 5`.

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
| Resumable file transfers both directions (`7a676fc`) | Done | `853788a`, fixes `5788e76`. `resumeKey` SHA-256 hex, `resumeOffset` seeking, `.drishti-partials` core targets, app-private `filesDir/transfer-partials` Android staging, final unique naming at commit, 14-day pruning, preserve on cancel/teardown, delete on protocol/write errors, viewer resume percentage/toasts. Pending manual QA. |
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
| Session recording (`.drishtirec`) + playback (`2b59a51`, `81a9b00`) | Done (manual QA pending) | Core `856a6f5` (run `51864458524`): exact `DRIREC01` writer/reader, `.part` staging/atomic rename, 500k-frame/4 GiB limits, unique session names, strict corruption validation and Windows error strings, JVM tests. App `4af828a` + fixes `52408a4`, `a9d3f7e`, `6e94cec`, `1ade919`, `76e6f58` (green run `51866166905`): viewer Record/Stop recording (view-only allowed), REC mm:ss indicator, Windows-matching notices/logs, auto-save on session close/dispose; Settings "Recordings" card (newest 50, Refresh, folder path, Play in-app, Share via FileProvider); full-screen Compose player mirroring Windows timing/seek/frame-index rules; JVM tests. See deviations below. |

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
- Android recordings list: `RecordingsList.load` keeps valid summaries only, sorts `startedUtc`
  descending then filename descending (case-insensitive), caps at 50; row detail
  `<hostName> ? <startedText> ? <sizeText>` or `<startedText> ? <sizeText>` when host is blank;
  missing directory is empty; read errors show "Could not read the recordings folder.".
- Parity differences: Windows has an "Open recordings folder" button; Android shows the folder
  path and provides per-recording **Share** via FileProvider (`ACTION_SEND` with a narrow
  FileProvider grant) because app-specific external folders are not browsable through a standard
  file-manager intent on scoped storage. Android has no in-app delete/open-folder action; users
  remove files from the folder via the system Files app or uninstall. Playback is an in-app dialog
  rather than a separate Windows window; errors report the same friendly messages.

### Other follow-ups from Windows

- Host chat has an unread count and ephemeral transcript; Android matches the controller side.
  Android does not need host-side transcript storage.
- Updater parity note: Android's manual "Check now" runs in the ViewModel with immediate status
  and download-in-UI; WorkManager handles opt-in background checks/auto-downloads. Windows checks
  at startup + hourly timer. Re-check whether Windows adds a "check on app start" behavior when
  auto checks are off (Android currently follows Windows: no background check when opt-in off).
- Windows changes through `81a9b00` make `ViewerViewModel` clipboard access injectable and add UI
  dispatcher/view-model test harness files plus the session-recording/playback view models; re-check
  them on the next sync for new viewer behavior or clipboard edge cases.

## Known Android bugs / limitations

1. **Resumable final copy has no progress and doubles disk I/O**: `ResumableAndroidTarget.commit`
   copies the app-private partial into MediaStore/Downloads (or the legacy file) in one pass
   without progress reporting or cancellation checks. Large (up to 2 GiB) files can look stalled
   during that copy and need temporary space for both copies. Future: report a "Finishing"
   phase, check cancellation, or use MediaStore pending entries as the staging destination where
   possible.
2. **Resume hashing delays the offer**: `FileTransferSource.computeResumeKey()` reads the entire
   source once before `file_start`; large SAF files pause with no "Preparing" progress and
   streams must be re-openable. `ContentUriFileSource` opens a fresh stream for hashing and
   sending. Future: cache the key per URI + size/mtime (when available), and expose a
   preparing/hashing state in the UI.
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
5. **Saved device identity includes relay URL**: `SavedDevice.id` is
   `relay:<deviceId>@<relayUrl>` (or `direct:<host>:<port>`), while Windows keys saved devices by
   mode + target. Connects now look up existing rows by target so custom name/group/favorite and
   relay override survive reconnects, but changing a saved relay URL keeps the old id. Consider a
   migration to stable target-based ids and a global default relay URL setting if Android adds
   one (Windows uses `ws://127.0.0.1:47800` as default; Android currently relies on the relay URL
   typed on Connect or stored per saved device).
6. **LAN route stored alongside Direct**: Android's `ConnectionRoute.Lan` saved rows sort and
   look up like Direct rows; Windows only has relay/direct. No wire impact.
7. **Viewer top bar crowding (improved)**: host info + Keys + Chat + Disconnect now wraps into a
   compact two-row layout below 480 dp width with a horizontally scrollable action row, and the
   host labels ellipsize; panels are width-capped on tablets. A future overflow menu could
   replace the buttons entirely on phones.
8. **Transfer notice stream reused for chat**: `SessionViewModel.transferMessages` now emits both
   transfer results, clipboard-file failure notices and "New chat message from ..." notices;
   rename/split to `notices` when touching that code to avoid confusion.
9. **Clipboard auto-sync relies on foreground clipboard access**: Android 10+ restricts
   background clipboard reads; the listener only works while the viewer is active, which matches
   the app's foreground-only session model. File snapshots and image reading/PNG re-encoding run
   on `Dispatchers.IO`; very large source images (>64 MiB) or batches outside clipboard limits are
   skipped (and fall through to image/text like Windows).
10. **No lint/test coverage for AndroidReceiveTargets / AndroidClipboard**: these depend on
    Android framework APIs (MediaStore, FileProvider, Bitmap). Pure helpers
    (`TransferFileNames`, `ClipboardRules`, `ChatRules`, `AddressBookRules`, engine, protocol) are
    JVM-tested; device/instrumentation QA is still required for MediaStore/legacy paths,
    FileProvider URI grants and clipboard images/files.

### Recording limitations (Android)

- Recordings are unencrypted local `.drishtirec` video-only files in app-specific external
  storage; they are removed on uninstall, cannot be opened in a file manager without Share, and
  have no in-app delete action yet.
- Only host video frames with JPEG format are recorded (the Windows host sends JPEG frames);
  audio is not captured and there is no MP4 export. Recording finalization on process death
  (`onCleared` is best-effort) can leave an orphaned `.part` file, matching Windows crash behavior.
- The player decodes frames on demand with BitmapFactory and keeps one frame in memory; very large
  resolutions use corresponding memory, and playback does not loop automatically.

## Manual QA checklist before the next preview tag

- Resumable round-trip both directions with a file > 64 KiB: cancel mid-transfer, reconnect, send
  the same file again, verify "Resuming" and final content/name.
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
  play/pause/seek/end-restart/restart button, Share a file, and corrupt/missing recording errors.
  Verify the saved file appears under `Android/data/dev.drishti.remote/files/Movies/DrishtiRemote/
  Recordings` and opens in the Windows app.
- Release (R8) build smoke test: install the signed release APK, then verify saved devices/history
  load after restart (kotlinx.serialization keep rules), update Check now/download/install
  (serialization + WorkManager worker keep rules), and one connect/view/input transfer session.
