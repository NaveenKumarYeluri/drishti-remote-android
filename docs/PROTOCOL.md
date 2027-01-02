# Protocol notes for the Android controller (protocol v1)

The authoritative specification lives in the Windows repository:
`docs/PROTOCOL.md` and `src/DrishtiRemote.Core/` in
[NaveenKumarYeluri/drishti-remote](https://github.com/NaveenKumarYeluri/drishti-remote). This file
records what the Android implementation must match and the traps that are easy to get wrong. If
anything here disagrees with the Windows code, the Windows code wins - then fix this file.

## Conventions

- Text frames are UTF-8 JSON with camelCase names; `null` properties are omitted.
- Binary integers are little-endian unless stated otherwise.
- Base64 is standard with padding.
- Limits: TCP frame and relay WebSocket message <= 16 MiB; plaintext session packet <= 16 MiB;
  video dimensions <= 32768; file chunk 1..65536 bytes; file size <= 2 GiB; chat message <= 2000
  characters; clipboard PNG image <= 12 MiB; clipboard copied-file batch max 8 files, 16 MiB per
  file, 32 MiB total.

## Routes

| Route | Endpoint | Framing |
|---|---|---|
| Direct TCP | `host:port`, default `47821` | `[kind:1][length:4 BE][payload]`, kind 1 = UTF-8 text, 2 = binary sealed packet |
| Relay | `ws(s)://<relay>/ws/control` | JSON text messages; binary messages `[16-byte session GUID][sealed packet]` |
| LAN discovery | UDP `47825`, multicast `239.255.47.82` + broadcast | JSON announcement, `magic = "DRISHTI_DISCOVERY_V1"` |

Relay URL normalization: strip a trailing `/ws/host` or `/ws/control`, then append `/ws/control`
for controllers. Accept `http(s)://` by mapping to `ws(s)://`.

## Relay controller flow

1. Open WebSocket to `/ws/control`. Keep-alive ping every 20 s (OkHttp `pingInterval`).
2. Send:
   ```json
   {"type":"connect","targetId":"123456789","requestId":"<32 hex>","controllerName":"Phone","supportsP2P":true}
   ```
   `supportsP2P` is optional (omitted when disabled); legacy relays ignore it.
3. Wait up to 20 s for either:
   - `{"type":"session_created","requestId":"...","sessionId":"<32 hex>","hostName":"Office PC","p2p":true,"udpPort":47800}`
     (`p2p` is true only when the relay has a bound UDP reflector and both peers advertised
     support; `udpPort` is the server's UDP reflection port, dual-stack IPv4/IPv6 when available)
   - `{"type":"connect_failed","requestId":"...","code":"offline","message":"..."}`. Codes: `offline`,
     `host_busy`, `host_unreachable`, `rate_limited`, `server_busy`, `invalid_request`,
     `message_too_large`.
4. Session text frames (handshake):
   `{"type":"relay","sessionId":"<32 hex>","data":"<base64 of the UTF-8 text frame>"}`.
   Incoming relay text carries `from: "host"`.
5. Session binary frames: `[16-byte session GUID][sealed packet]`, where the GUID is the .NET
   `Guid.ToByteArray()` layout of the session ID (see below).
6. Close with `{"type":"close_session","sessionId":"<32 hex>"}`. The peer receives
   `peer_left {sessionId, reason}`. Closing the WebSocket also ends the session.

## Direct P2P (UDP hole punching)

When `session_created` advertises `p2p: true` and a valid `udpPort`, the controller (with P2P
enabled) attempts to upgrade the relayed session to a direct IPv4 or IPv6 UDP path before the SRP
handshake. Batches/relay binary frames use the existing framing; P2P negotiation uses relay text
frames prefixed `drishti-p2p:` (JSON `{type, version, failover, nonce, candidates, socket,
peerSocket}` where `type` is `offer`, `commit` or `abort`; `nonce` is 32 hex chars; `candidates`
are up to 8 `ip:port` or `[ipv6]:port` strings; version 2+ commit includes socket ids; version 3
offers include `"failover": true`). If negotiation fails or aborts, the session continues over the
relay unchanged. When both offers advertise `"failover": true` the relay session is kept open and
the session runs inside `FailoverTransport` (`DRF1` wrapper): mid-session UDP failure replays
unacknowledged frames over the relay with duplicate suppression (legacy v1/v2 upgrades still close
the relay session and end if UDP later drops). An offer with `version` omitted or `< 2` is handled
with the legacy single-socket `DRP1` path.

- `DRR1` request (20 bytes): magic `DRR1` + 16-byte nonce. Responses: `DRA1` (26 bytes) = magic
  `DRA1` + nonce + observed IPv4 (4 bytes) + UDP port (uint16 BE), or `DRA6` (38 bytes) = magic
  `DRA6` + nonce + observed IPv6 (16 bytes) + UDP port. Send from the same UDP socket used for
  probes; retry until the reflection timeout. Each peer binds up to two UDP sockets per available
  address family (up to four candidate ports) and reflects them in parallel.
- `DRP2` probe/ack (15 bytes, version 2): magic `DRP2` + opcode `P` (probe) or `A` (ack) + 8-byte
  session token + 2-byte socket id (BE). Probes carry the sender socket id, acks the responder
  socket id; peers probe all same-family candidates from all sockets every 70 ms, record observed
  paths, and select the first acked pair. Token = first 8 bytes (big-endian `long`) of
  `SHA-256("drishti/p2p/v1" || hostNonce || controllerNonce)`. Commits carry
  `{type:"commit",socket:<own>,peerSocket:<peer>}`; if both sides selected different first-ack
  pairs, the host's commit wins and the controller adopts/re-commits the host pair after verifying
  the observed path. Both commit after a 35 ms grace, or send `abort` and wait up to 600 ms for the
  peer's `abort` echo before falling back (preserving any non-P2P frames consumed during
  negotiation via replay). Legacy version 1 peers use 13-byte `DRP1` probes and plain commits over
  a single IPv4-preferred socket.
- **Post-SRP token re-keying:** when the controller sends `supportsP2PRekey: true` in SRP `hello`
  and the session runs over a UDP/failover transport, the host replies `p2pRekey: true` in `ok` and
  both peers rotate the 64-bit `DRU1` session token to the big-endian `long` from
  `HKDF-SHA256(ikm=K, salt=32 zero bytes, info="drishti/p2p-token/v1" || uint64_be(oldToken), len=8)`.
  Pre-rekey `DATA`/`ACK`/`KEEP_ALIVE` packets remain accepted until the first packet bearing the
  new token arrives (which clears `previousSessionToken`); `bye` is rejected on the deprecated
  pre-SRP token. Legacy peers without `supportsP2PRekey`/`p2pRekey` keep the initial token.
- `DRU1` reliable UDP datagrams (<= 1200 bytes): 16-byte header (`DRU1`, type `1` data / `2` ack /
  `3` bye / `4` keepalive, flags bit 0 = binary, 2 reserved, 64-bit BE session token). Data
- `DRF1` mid-session failover wrapper (when both peers offer version 3 `failover:true`): each
  session text/binary frame is sent as a binary frame on the underlying transport with a 14-byte
  header: magic `DRF1`, type (1 text, 2 binary, 3 ack), reserved 0, 8-byte big-endian sequence,
  then payload. ACKs carry the next expected sequence with no payload; receivers deliver in
  order, drop duplicates (re-acking current state), buffer at most 512 frames/16 MiB out of order,
  and send cumulative ACKs. Senders retain unacknowledged frames (up to 512 frames/16 MiB) and on
  ~4 s without ACK progress, a send failure, or unexpected UDP close switch to the retained relay,
  silently abort the UDP socket without sending `bye` (`UdpTransport.abort()`), and replay from
  the last cumulative ACK. A received graceful UDP `bye` also triggers relay failover while the
  retained relay remains open instead of closing the session; the encrypted disconnect control
  ends the session. The relay session stays paired for the whole session when failover is enabled.
  datagram = header + `seq u32 BE`, `messageId u32 BE`, `fragmentIndex u16 BE`,
  `fragmentCount u16 BE` + up to 1172 payload bytes. ACK datagram = header + `ackSeq u32 BE` +
  128-bit SACK bitmap (two 64-bit words). Reliable ordered delivery uses a 128-fragment window,
  retransmit from 180 ms doubling to 1 s, 64-message reorder window, 32 MiB buffered cap,
  keepalive every 5 s, 30 s idle timeout, and `bye` on close; frames up to 16 MiB (max 14,314
  fragments). Session packets are already end-to-end encrypted by `SecureSession`, so `DRU1`
  only adds framing/reliability.

### .NET GUID byte layout (critical)

`Guid.TryWriteBytes` / `new Guid(byte[])` use mixed endianness. For session ID
`00112233-4455-6677-8899-aabbccddeeff` the 16 wire bytes are:

```
33 22 11 00  55 44  77 66  88 99 aa bb cc dd ee ff
```

Use `dev.drishti.core.protocol.UuidWire` (`toDotNetBytes`, `fromDotNetBytes`, `fromHex32`,
`toHex32`) for relay session IDs and file-chunk transfer IDs. Do not write raw `UUID` longs.

## End-to-end handshake (SRP-6a)

Identity `I = "drishti"`. Secret = normalized one-time code (`auth: "code"`; strip spaces/dashes,
uppercase) or unattended password as typed (`auth: "password"`). Group: RFC 3526 2048-bit MODP
(group 14), g = 2, SHA-256, PAD = 256-byte big-endian unsigned.

1. Controller -> host (text):
   `{"t":"hello","v":1,"auth":"code"|"password","name":"<trimmed, max 64, default Controller>","viewOnly":false,"supportsAdpcmAudio":true,"supportsP2PRekey":true,"supportedKdfs":["pbkdf2-sha256-v1","sha256-v1"]}`
2. Host -> controller (text):
   `{"t":"challenge","salt":"<b64 16B>","b":"<b64 256B>","kdf":"pbkdf2-sha256-v1"?,"kdfIterations":210000?}`
   or `{"t":"error","code":"...","message":"..."}`. Unattended passwords use `pbkdf2-sha256-v1`
   (omitted for legacy `sha256-v1` verifiers and rotating one-time codes); legacy clients that do
   not advertise `pbkdf2-sha256-v1` receive `version_unsupported`.
3. Controller -> host (text): `{"t":"proof","a":"<b64 256B>","m1":"<b64 32B>"}`.
   Host replies `{"t":"error","code":"auth_failed",...}` and closes on failure (with per-peer
   lockout after repeated failures and OTP rotation after 5 consecutive failed `code` attempts).
4. Host -> controller (text): `{"t":"ok","m2":"<b64 32B>","p2pRekey":true?}`. Verify M2 before
   proceeding. When `p2pRekey` is `true` on a UDP/failover transport, both sides rotate the `DRU1`
   session token using `K`.
5. Both sides switch to AES-256-GCM session packets. Controller waits up to 90 s for the first
   encrypted control message:
   - `accepted {viewOnly}` -> success; negotiated view-only = `accepted.viewOnly`.
   - `rejected {reason}` -> failure with `reason` (`rejected` or `approval_timeout`).

SRP formulas (all hashes SHA-256, `|` = concatenation):

```
k  = H(N | PAD(g))
x  = H(salt | H(I | ":" | P))                                        (sha256-v1)
x  = PBKDF2-HMAC-SHA256(ascii(hex_lower(H(I | ":" | P))), salt,
                        iterations, 32)                              (pbkdf2-sha256-v1)
v  = g^x mod N
A  = g^a mod N                         a = random 32-byte scalar > 1
B  = (k*v + g^b) mod N                 b = random 32-byte scalar > 1
u  = H(PAD(A) | PAD(B))
S  = (B - k*g^x)^(a + u*x) mod N       (controller)
K  = H(PAD(S))
M1 = H((H(N) XOR H(g)) | H(I) | salt | PAD(A) | PAD(B) | K)
M2 = H(PAD(A) | M1 | K)
c2h = HKDF-SHA256(ikm=K, salt=32 zero bytes, info="drishti/c2h/v1", len=32)
h2c = HKDF-SHA256(ikm=K, salt=32 zero bytes, info="drishti/h2c/v1", len=32)
```

PBKDF2 defaults to `210,000` iterations (`10,000..1,000,000` allowed). Stored unattended
verifiers use `pbkdf2-sha256-v1:<iterations>:<base64>` (legacy unprefixed Base64 parses as
`sha256-v1`); Android additionally encrypts the stored verifier at rest with an Android Keystore
AES-256-GCM key (`ks1:` prefix).

Scheme-less relay URLs default to `wss://` for public hostnames/IPs and `ws://` for loopback,
`.local`, and private/link-local LAN addresses (`127.*`, `10.*`, `172.16-31.*`, `192.168.*`,
`169.254.*`, `::1`, `fc00::/7`, `fe80::/10`). Explicit `ws://`, `wss://`, `http://`, and
`https://` remain supported.

Handshake timeout 20 s; approval timeout 90 s (host UI shows 60 s). Error codes and user-facing
messages live in `HandshakeErrors`.

## Secure session packets

Binary transport payload = AES-256-GCM(`[kind:1][payload]`) with 16-byte tag appended, no AAD,
nonce = `0x00000000 || uint64_be(counter)`. Separate key and counter per direction, both starting
at 0. Frames must be processed strictly in order; a mismatch, tamper or replay closes the session.

| kind | Payload |
|---|---|
| 1 | Video frame: `int32 LE width, height, x, y`, `uint8 format` (0 = JPEG), `int32 LE frameId`, `int64 LE timestampMs`, then JPEG bytes. Header = 29 bytes. |
| 2 | Control message JSON (UTF-8). |
| 3 | Clipboard text (UTF-8). |
| 4 | File chunk: 16-byte transfer GUID (.NET layout), `int64 LE offset`, then 1..65536 bytes. Header = 24 bytes. |
| 5 | Clipboard image: PNG bytes (8-byte PNG signature, 1..12 MiB `ClipboardRules.MAX_IMAGE_BYTES`). Invalid/oversized packets are skipped, not fatal. |
| 6 | Host system audio (host -> controller): raw PCM 48 kHz, 16-bit signed little-endian stereo (4 bytes per frame); non-empty, frame-aligned, <= 16 KiB (`AudioRules.MAX_CHUNK_BYTES`), normal chunks 20 ms = 3840 bytes. Sent only after `session_info.supportsAudio: true`. Invalid/empty/misaligned/oversized packets are skipped, not fatal. |

## Control messages

Flat JSON object with `type` plus optional fields; unknown fields are ignored; keys are matched
case-insensitively for robustness (`id`, `ID`, `timestampMs`).

Controller -> host: `hello {name, version, platform}`, `select_display {display}`,
`set_stream {quality 30-95, maxFps 5-30, scale 0.25-1.0, paused?}`, `mouse_move {nx, ny}`,
`mouse_button {button left|right|middle, down, nx?, ny?}`, `mouse_wheel {delta}` (multiples of
120), `key {vk, down, extended}`, `text {text}`, `clipboard_get`, `clipboard_set {text}`,
`ping {id}`, `disconnect`, `chat {chatText}`, `file_start {transferId, fileName, fileSize,
resumeKey?, clipboardGroup?, clipboardLast?}`, `file_complete {transferId, fileSize}`,
`file_cancel {transferId}`, `host_file_accept {transferId, fileName, resumeOffset?}`,
`host_file_reject {transferId, message}`, `host_file_done {transferId, fileName, fileSize}`,
`host_file_error {transferId, message}`.

Host -> controller: `session_info {hostName, platform, version, displays[], supportsClipboard,
supportsFileTransfer, supportsAudio?, viewOnly, protocolVersion}`, `accepted {viewOnly}`, `rejected {reason}`,
`pong {id, hostTimeMs}`, `clipboard {text}`, `chat {chatText}`, `notice {message, level?}`,
`error {code, message}`, `file_accept {transferId, fileName, resumeOffset?}`, `file_done
{transferId, fileName, fileSize}`, `file_error {transferId, message}`, `host_file_start
{transferId, fileName, fileSize, resumeKey?, clipboardGroup?, clipboardLast?}`,
`host_file_complete {transferId, fileSize}`, `host_file_cancel {transferId}`.

`displays[]` entries: `{index, name, x, y, width, height, primary}`.

## Android host implementation notes

The Android host uses the same v1 wire protocol as the Windows host; no new control or packet
types were added. Direct TCP uses `[kind:1][length:4 BE][payload]` on port `47821` (editable in
Hosting settings), LAN discovery emits `DRISHTI_DISCOVERY_V1` announcements with
`platform: "android"`, and relay hosting connects to `/ws/host` with `register {deviceId, name,
platform:"android", version, supportsP2P?}` (`supportsP2P: true` unless host Direct P2P is
disabled), handles `registered`, `incoming {sessionId, controllerName, p2p?, udpPort?}`, `relay`
text (base64), binary `[16-byte .NET GUID][sealed packet]`, `peer_left` and sends
`close_session`. When the incoming session advertises `p2p: true` with a valid `udpPort`, host P2P
is enabled, and the relay host is known, the host runs the same `drishti-p2p:` offer/probe/commit
negotiation as the controller (host role, IPv4/IPv6 multi-port version 3 offer with failover
support and legacy v1/v2 fallback) before `HostHandshake`, keeps the relay transport open for
failover-capable peers (`FailoverTransport` with `DRF1` replay/dedup over the relay if UDP stops
making progress mid-session, updating the active session/history label to Relay) or closes it for
legacy upgrades (session traffic then uses `DRU1` UDP over IPv4 or IPv6), and falls back to the
relay/replay transport on any failure. `HostHandshake`
accepts one-time-code (`auth: "code"`) sessions with approval, and optional unattended password
(`auth: "password"`) sessions when a stored `SrpVerifier` is configured; password sessions skip
the approval callback, missing verifier returns `unattended_disabled`, wrong password returns
`auth_failed`. `session_info` advertises `supportsClipboard: true`
when not view-only (plain text ≤1 MiB, PNG images ≤12 MiB, copied-file batches ≤8 files/≤16 MiB
each/≤32 MiB total), `supportsFileTransfer` true when not view-only (regular files and clipboard
file batches in both directions), `supportsAudio = audioSupported` (true only while the opt-in
Android 10+ playback capture is running), one display
(capped capture dimensions) and negotiated `viewOnly`. Host audio uses packet kind 6 raw PCM
chunks from `HostSession.sendAudio` (invalid/oversized/unsupported/closed chunks ignored; audio
works in view-only). Clipboard follows the Windows wire flow with
files → image → text precedence: controller `clipboard_set {text}` or binary packet kind 3
updates the Android clipboard (truncated to 1 MiB, echo suppressed); binary packet kind 5 updates
the Android clipboard image when it passes `ClipboardRules.isValidImage` (PNG ≤12 MiB);
controller `file_start` clipboard batches (validated GUID, ≤8 files, ≤16 MiB each, ≤32 MiB
total) are staged into `Downloads/DrishtiRemote` and applied to the Android clipboard as a URI
list only after the final (`clipboardLast`) file commits via `file_done`; `clipboard_get`
answers with a kind 3 `ClipboardText`, kind 5 `ClipboardImage` packet, or a background host
clipboard file batch (`host_file_start` with shared `clipboardGroup` and `clipboardLast` on the
final file, auto-accepted by controllers and applied after final commit); a 700 ms host poller
sends host clipboard changes after the initial snapshot (1.5 s applied-echo window, `t:`/`i:`/`f:`
content signatures). Android 10+ background clipboard read restrictions mean host polling only
sees changes while Drishti is foreground. View-only ignores clipboard controls/text/image packets
and rejects clipboard file batches. Controller -> host files
use the standard `file_start`/`file_accept {fileName, resumeOffset}`/kind 4 `FileChunk`/
`file_complete`/`file_done` or `file_error` flow: the Android host validates transfer ID,
single-active transfer, ≤2 GiB size, safe name, optional SHA-256 `resumeKey`, clipboard batch
limits, stages resumable bytes under app-private
`filesDir/transfer-partials/<resumeKey>.part`, writes into `Downloads/DrishtiRemote` (MediaStore
pending on Android 10+, legacy Downloads with storage permission on Android 8-9), commits to a
unique final name on `file_complete`, and preserves non-empty partials on cancel/teardown while
deleting them on protocol/write errors. Host -> controller files use the standard
`host_file_start {transferId, fileName, fileSize, resumeKey}` ->
`host_file_accept {transferId, fileName, resumeOffset?}` or `host_file_reject {message}` ->
kind 4 chunks from `resumeOffset` -> `host_file_complete {transferId, fileSize}` ->
`host_file_done {fileName}` or `host_file_error {message}` flow; the Android host sends
one file at a time per session, hashes the whole file (SHA-256) before offering, reports
progress, sends `host_file_cancel` on cancellation, and refuses sends in view-only sessions.
The host re-sends `session_info` (same capabilities/view-only, updated `displays`) whenever the
Android screen rotates/resizes; controllers replace their display list on repeated `session_info`
messages without restarting the session. `session_info` may therefore arrive more than once per
session. View-only raw `file_start` returns `file_error`; mouse controls map to Accessibility gestures,
and controller `key`/`text` controls map to Accessibility text editing, node actions
(SelectAll via selection, Copy/Cut/Paste, Click for Enter on non-editable focus), global
Back/Home/Recents/lock/screenshot, `AudioManager` volume/media, or are ignored in view-only
sessions. Text editing is best effort and cannot modify secure fields or apps that block
accessibility editing. `set_stream` quality/FPS/scale/paused apply to JPEG
capture/encoding (longest side capped at 1280 px).

## View-only

Requested in `hello.viewOnly`. The host answers `accepted {viewOnly}` and `session_info {viewOnly,
supportsClipboard:false, supportsFileTransfer:false}`. The Android controller must compute
`effectiveViewOnly = request.viewOnly || handshake.viewOnly || sessionInfo.viewOnly` and, when
true, block all input, clipboard text/image/file operations, and file offers locally (also reject
`host_file_start`), while still allowing `set_stream`, `select_display`, `ping`, `disconnect`,
in-session `chat`, and host-to-controller audio playback/mute (communication/output, not remote
control). Audio stays available even when `supportsClipboard`/`supportsFileTransfer` are forced
off; `supportsAudio` is taken only from `session_info.supportsAudio ?: false`.

## File transfer

- One active transfer per direction per session. Chunks must arrive in exact offset order with no
  gaps or overlap; receivers reject wrong offsets, chunks past the announced size, and chunks
  larger than 64 KiB.
- Controller -> host: `file_start {transferId, fileName, fileSize, resumeKey}` -> host replies
  `file_accept {transferId, fileName, resumeOffset?}` (possibly renamed to avoid collisions) ->
  chunks -> `file_complete {transferId, fileSize}` -> `file_done` or `file_error`. Regular
  controller->host offers on Android hosts prompt Accept/Decline for up to 60 s and reply
  `file_error` on decline; the prompt can auto-accept that controller for the rest of the session,
  and the Host settings toggle can auto-accept all regular offers; clipboard batches stay automatic.
- Host -> controller: `host_file_start {transferId, fileName, fileSize, resumeKey?}` -> controller
  replies `host_file_accept {transferId, fileName, resumeOffset?}` or `host_file_reject` -> chunks
  -> `host_file_complete {transferId, fileSize}` -> controller replies `host_file_done {transferId,
  fileName, fileSize}` or `host_file_error`. Offers expire after 60 s. A host cancel while the
  offer is pending or the transfer is active sends `host_file_cancel`; receivers clear the
  pending offer/incoming transfer and progress, preserve a resumable partial, and accept the next
  offer immediately. Android host cancel/dismiss uses the same `host_file_cancel` path and never
  leaves a stale retry card or busy transfer slot.
- `resumeKey` is the lowercase SHA-256 hex hash of the whole file (64 hex chars). Senders compute
  it before offering; receivers validate it (`The resume key is not valid.` when malformed) and
  stage bytes under `<receive folder>/.drishti-partials/<resumeKey>.part` (Windows host) or
  app-private `filesDir/transfer-partials/<resumeKey>.part` (Android). Receivers inspect any
  reusable non-empty partial not larger than the announced size, report `resumeOffset` in
  `file_accept`/`host_file_accept`, and only allocate the final collision-free name
  (`name (1).ext`) at completion. Senders seek to `resumeOffset` (rejecting an out-of-range offset
  with `file_cancel` and "The remote PC sent an invalid resume position.") and report progress
  with `Resumed` starting at that offset.
- Cancel/decline/session teardown preserves non-empty resumable partials for a retry (empty ones
  are deleted). Protocol/write errors (`The file data arrived out of order.`, `The file was larger
  than announced.`, `The file size did not match the announcement.`) delete the partial. Stale
  partials older than 14 days are pruned when a resumable transfer opens. Offers without
  `resumeKey` (legacy peers) keep direct-to-final-file behavior and delete partials on cancel,
  error or disconnect.
- Clipboard copied-file batches reuse `file_start`/`host_file_start` with `clipboardGroup` (GUID)
  and `clipboardLast` on the final file. Limits: max 8 files, <= 16 MiB each, <= 32 MiB total per
  group; receivers enforce them independently. Host -> controller batches bypass the per-file
  prompt and are applied to the clipboard only after the final file completes; controller -> host
  batches are applied by the host after the final file completes. Failed/rejected/cancelled files
  clear the pending group without deleting earlier saved files.
- File names are sanitized with `FileTransferRules.sanitizeFileName` (strip directories, replace
  `< > : " / \ | ? *` and control characters with `_`, trim trailing dots/spaces, prefix Windows
  reserved device names with `_`, truncate to 120 chars keeping a short extension).

## In-session chat

- `chat {chatText}` controls travel in either direction over the encrypted session and are allowed
  in view-only sessions.
- `ChatRules.normalize`: CRLF/CR -> LF, strips control characters other than tab/newline, trims
  outer whitespace, rejects blank/whitespace-only messages, caps at 2000 characters. Both sides
  validate on send and receive; invalid/oversized messages are ignored.
- Transcripts are in-memory only (last 200 lines), never persisted or logged; unread counts exist
  only in the UI.

## Clipboard sync

- Plain text: `clipboard_set {text}` / `clipboard {text}`; `clipboard_get` asks the host for its
  current clipboard (text, image, or copied-file batch).
- Images: packet kind 5 (PNG <= 12 MiB) in either direction; `ClipboardRules.isValidImage`
  validates the PNG signature and size. Invalid/oversized packets are skipped.
- Copied files: up to 8 existing files, <= 16 MiB each and <= 32 MiB total, sent sequentially over
  the resumable file path with a shared `clipboardGroup` GUID and `clipboardLast` on the final
  file. Implemented on the Android controller and Android host in both directions; host clipboard
  snapshot precedence is files → image → text with `filesSignature` echo suppression.
- Echo suppression uses content signatures: `t:`+SHA-256(text), `i:`+SHA-256(png),
  `f:`+SHA-256(joined file list). Remote updates record the applied signature so the local
  clipboard listener does not echo them back.

## System audio (host -> controller, opt-in)

- `AudioRules`: 48 kHz, 16-bit signed little-endian stereo (`FRAME_BYTES` = 4), `BYTES_PER_SECOND`
  = 192000, 20 ms `CHUNK_BYTES` = 3840, `MAX_CHUNK_BYTES` = 16 KiB, volume 0..100 with default 80.
  There is no controller -> host audio.
- The Windows host streams when its user enables **Settings -> Hosting & network -> Share system
  audio** (off by default) and capture starts; the Android 10+ host streams when its user enables
  Host tab **Share system audio** (off by default), grants `RECORD_AUDIO`, and the MediaProjection
  playback capture starts. `session_info.supportsAudio` is omitted/false otherwise. Legacy hosts
  omit the field and the controller keeps audio silent.
- Packet kind 6 carries raw PCM; `AudioRules.isValidChunk` / `SessionPacketCodec` enforce non-empty,
  whole stereo frames and the 16 KiB cap. Invalid packets are skipped, not fatal. The core
  `ControllerSession.audioChunks` flow emits chunks (bounded drop-oldest buffer) only when the host
  advertised `supportsAudio`.
- The Android viewer starts playback lazily on the first valid chunk at volume 80, exposes a
  Mute/Unmute button (volume 0 / 80; muted chunks are dropped and do not start playback), shows
  `Audio playback is unavailable on this PC.` once if playback cannot start, and stops playback
  when the session closes or the viewer is disposed. Audio is never recorded in `.drishtirec`
  files or logged.

## LAN discovery

Announcement datagram (JSON, <= 4096 bytes):

```json
{"magic":"DRISHTI_DISCOVERY_V1","deviceId":"123456789","name":"Office PC","platform":"windows","directPort":47821,"version":"0.1.0"}
```

Validate magic, `deviceId` length 3..32, `directPort` 1..65535; trim name to 64 chars. Hosts
announce every 2 s to the multicast group, `255.255.255.255`, loopback, and each interface's
subnet broadcast; devices expire after 12 s without an announcement. On Android, hold a
`WifiManager.MulticastLock` while listening and fall back to broadcast reception if multicast join
fails. The source address of the datagram is the host's direct TCP address.

## Timing and failure behavior

- SRP handshake timeout 20 s; approval wait up to 90 s; relay `connect` response 20 s.
- File transfer: sender waits 75 s for accept (covering a 60 s user prompt) and 30 s for final
  confirmation after `file_complete`; host file offers expire after 60 s. Active outgoing sends can
  be paused/resumed between chunks (`FileTransferProgress.paused`). Unknown-size Android
  content URIs are spooled to a temporary cache file before `file_start` so the exact size is known.
  Cancel/dismiss sends `host_file_cancel` and clears pending/incoming state and progress on the
  peer, so a following transfer is not rejected as busy.
- Viewer reconnect reuses the in-memory request; if authentication fails (for example a rotated
  attended one-time code), Android asks for the current one-time code or unattended password and
  retries with it in memory only.
- Ping every ~2 s with `{type:"ping", id}`; host replies `pong {id, hostTimeMs}`; latency =
  now - send time.
- Invalid messages, oversized frames, failed decryption, or unexpected packets close the session
  and record a failure reason in history; unknown packet kinds, invalid clipboard image packets,
  and invalid/unaligned/oversized audio packets are skipped for forward compatibility.
