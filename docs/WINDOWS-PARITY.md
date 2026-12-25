# Windows parity tracker and known issues

The Windows repository (`NaveenKumarYeluri/drishti-remote`, local sibling checkout
`../windows-remote-access-application`) is the protocol source of truth. This file tracks which
Windows features are already mirrored in the Android controller, what is still missing, and known
Android bugs/limitations so the next session can pick up without re-reading the whole Windows app.

Last synced: **2026-12-25**, Windows `main` at `7f186a3` (plus uncommitted session-recording
work-in-progress, not released and not part of the protocol). Android `main` includes the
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
| Clipboard copied-file batches (`a7675b5`, part 2) | **Pending** | Core fields and `ClipboardRules` validation/signatures exist, but app does not read/write clipboard file lists and `FileTransferEngine` does not send `clipboardGroup`/`clipboardLast` or auto-accept host batches. See "Pending feature details" below. |
| Encrypted in-session chat (`3d8af09`) | Done | Core `ChatRules` + `chat`/`chatText` + validated `ControllerSession.chatMessages`/`sendChat` (`579feaa`); app ephemeral transcript (max 200, never persisted), unread badge/toast, viewer panel with focus isolation, allowed in view-only (`a8ace0f`). Pending manual QA. |
| Address book groups, favorites, search, filters, custom names, per-device relay URLs (`877500f`) | Done | `d22a4e3`, test fix `45ef492`. Saved device `group` (32 chars), name/relay limits, search across name/target/group/relay URL, All/Favorites/groups/Ungrouped chips, Windows-style sort, edit dialog, connect preserves custom name/group/favorite/relay override. See known differences below. |
| Relay pause mode + error mapping (`82f87a2`, `48b451c`) | Controller side done | Host-side local relay controls are Windows-only. Android `ConnectErrors` maps `relay_paused` to a user message (`5788e76`). |
| Local direct address display (`95b9c87`, `0dbe35e`) | Not applicable | Host-only information on the Windows "This PC" page. |
| Local relay helper / beginner relay guide / bundled relay in release zip (`6445171`, `fb760c4`, `19cc933`) | Not applicable | Android is a controller only; no bundled relay or server controls. |
| Connection quality labels + copyable session diagnostics | **Pending** | Android stats pill shows resolution/fps/kbps/ping only. Add quality labels (Excellent <=40 ms, Good <=100, Fair <=200, Poor) and a copy-diagnostics action (plain-text report with app version, host, route, auth mode, quality, stream, stats, duration, close reason); copying diagnostics must not sync to the host clipboard (set applied signature). |
| Rotating privacy-safe app logs / export | **Pending** | Android has no diagnostics log yet. Follow Windows rules: never log passwords, one-time codes, SRP material, clipboard/chat contents, screen content or file bytes. |
| Opt-in in-app updater (`aefdfab`, `e0329ac`, `497d0e3`, `bda3c12`, `7f186a3`) | Done (manual release QA pending) | Android Milestone 4: pure `UpdateVersion`/`UpdateRules`/`GitHubReleaseParser` + tests (`7fab65f`); GitHub service, SHA-256 + APK metadata/signer verification, staging cache, PackageInstaller + status receiver, `updates` notifications, WorkManager periodic/catch-up checks + auto-download (`1bf42d1`); Settings Updates card, launch scheduling/wiring, ViewModel tests (`0e08b3f`). Automatic checks now opt-in off by default like Windows. No protocol changes. |
| Session recording (`.drishtirec`) | **Pending (Windows WIP)** | Uncommitted Windows work as of 2026-12-25: `SessionRecording.cs` (`DRIREC01` container with metadata/frame/footer records, partial `.part` staging), default folder `Videos\DrishtiRemote\Recordings`, viewer record toggle/indicator, recordings list/player view models and `RecordingWindow`. Wait until it is committed/released upstream and the file format is stable before mirroring on Android (likely replay of recorded JPEG frames locally with saved-file list/player). |

## Pending feature details

### Clipboard copied files

Already available in core: `ClipboardRules.MaxFiles = 8`, `MaxFileBytes = 16 MiB`,
`MaxFilesTotalBytes = 32 MiB`, `validateFileCandidates`, `tryValidateLocalFiles`,
`filesSignature`; `ControlMessage` fields `clipboardGroup`/`clipboardLast`; tests in
`ClipboardRulesTests`.

Remaining work:

1. **Android clipboard snapshot**: read `ClipData` URIs (`content://` items) from the local
   clipboard, query `OpenableColumns.DISPLAY_NAME`/`SIZE`, validate count/per-file/total limits,
   and build `ContentUriFileSource` entries. Keep precedence files -> image -> text like Windows.
   Signature = `ClipboardRules.filesSignature(uriStrings)`.
2. **Send to host**: extend `FileTransferEngine.send(...)` with `clipboardGroup: UUID? = null`
   and `clipboardLast: Boolean = false`, include the fields only when a group is set, and have
   the app send the batch sequentially through the existing send queue; hold the per-batch gate
   so a second clipboard batch does not race. Host applies files to its clipboard after the last
   file completes.
3. **Receive from host**: in `FileTransferEngine.handleHostFileStart`, parse/validate
   `clipboardGroup` (GUID) and size <= 16 MiB, track per-group count/byte limits (8 files / 32
   MiB), auto-accept clipboard batches without showing `FileTransferOffer`, suppress per-file
   progress/completion toasts, and emit one files-received result after the final file commits.
   Failed/rejected/cancelled files clear the pending group without deleting earlier saved files;
   view-only keeps rejecting. Tests should mirror Windows `ClipboardSyncIntegrationTests`
   (auto-accept, limit rejection, last-file completion, cancel clears group).
4. **Apply to Android clipboard**: keep the saved content URIs from receive targets (MediaStore
   `content://media/.../downloads/...` on API 29+; FileProvider URIs backed by the saved file on
   API 26-28). Build `ClipData` with one URI item per file (`ClipData.newUri` + `addItem`) and set
   `ClipDescription` MIME `text/uri-list`/each file MIME as Android expects; only set the
   clipboard after the last file of the group completes. Record `filesSignature` as applied to
   avoid echoing back. In auto-sync, listen for local copied files and send them like images.
5. **Echo suppression + view-only**: reuse the existing `ClipboardSyncState` signature tracker;
   ensure the `OnPrimaryClipChangedListener` triggers on URI-list clips (Android 10+ restricts
   background clipboard reads, so only auto-sync while the viewer is in the foreground).

### Session recording (Windows uncommitted WIP)

Tracked from the uncommitted Windows changes as of 2026-12-25 (do not treat as a released format):

- Recording container `.drishtirec` with ASCII magic `DRIREC01`, metadata, frame records and
  footer records; partial files staged as `.part`; default save folder
  `Videos\DrishtiRemote\Recordings`.
- Viewer record start/stop toggle and recording indicator; recordings list and player view models
  plus a separate `RecordingWindow` for playback.
- Android follow-up when upstream commits it: inspect `SessionRecording.cs` for the exact record
  layout, add a pure `:core`/app codec with tests, a foreground-scoped recorder writing received
  JPEG frames to app-accessible storage (`Movies/DrishtiRemote/Recordings` or app-specific
  external files on scoped storage), a recordings list/player screen (replay locally, never send
  recorded content over the wire) and cleanup of partial recordings on cancel/crash.

### Other follow-ups from Windows

- `ConnectionQualityRules` equivalent and diagnostics report/copy action (see matrix).
- Host chat has an unread count and ephemeral transcript; Android matches the controller side.
  Android does not need host-side transcript storage.
- Updater parity note: Android's manual "Check now" runs in the ViewModel with immediate status
  and download-in-UI; WorkManager handles opt-in background checks/auto-downloads. Windows checks
  at startup + hourly timer. Re-check whether Windows adds a "check on app start" behavior when
  auto checks are off (Android currently follows Windows: no background check when opt-in off).
- Windows uncommitted changes as of 2026-12-24 make `ViewerViewModel` clipboard access injectable
  and add UI dispatcher/view-model test harness files; re-check them on the next sync for new
  viewer behavior or clipboard edge cases.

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
3. **Host clipboard-file batches are not recognized yet**: `host_file_start` offers carrying
   `clipboardGroup` are currently treated as ordinary file offers (prompt per file) and
   `clipboardLast` is ignored. This is protocol-compatible with legacy controllers but not full
   parity; fix together with pending copied-file sync above.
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
7. **Viewer top bar crowding**: host info + Keys + Chat + Disconnect can squeeze the host label
   on narrow phones. Polish later with a compact overflow/menu or icons.
8. **Transfer notice stream reused for chat**: `SessionViewModel.transferMessages` now emits both
   transfer results and "New chat message from ..." notices; rename/split to `notices` when
   touching that code to avoid confusion.
9. **Clipboard image auto-sync relies on foreground clipboard access**: Android 10+ restricts
   background clipboard reads; the listener only works while the viewer is active, which matches
   the app's foreground-only session model. Image reading/PNG re-encoding runs on
   `Dispatchers.IO`; very large source images (>64 MiB) are skipped.
10. **No lint/test coverage for AndroidReceiveTargets / AndroidClipboard**: these depend on
    Android framework APIs (MediaStore, FileProvider, Bitmap). Pure helpers
    (`TransferFileNames`, `ClipboardRules`, `ChatRules`, `AddressBookRules`, engine, protocol) are
    JVM-tested; device/instrumentation QA is still required for MediaStore/legacy paths and
    clipboard images.

## Manual QA checklist before the next preview tag

- Resumable round-trip both directions with a file > 64 KiB: cancel mid-transfer, reconnect, send
  the same file again, verify "Resuming" and final content/name.
- Resumable partial cleanup: protocol errors/cancel/session close, and confirm partials older
  than 14 days are pruned.
- Clipboard text and PNG images both directions (explicit and auto-sync), echo suppression, and
  view-only blocking.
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
