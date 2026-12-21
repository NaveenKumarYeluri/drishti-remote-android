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
  video dimensions <= 32768; file chunk 1..65536 bytes; file size <= 2 GiB.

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
   {"type":"connect","targetId":"123456789","requestId":"<32 hex>","controllerName":"Phone"}
   ```
3. Wait up to 20 s for either:
   - `{"type":"session_created","requestId":"...","sessionId":"<32 hex>","hostName":"Office PC"}`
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
   `{"t":"hello","v":1,"auth":"code"|"password","name":"<trimmed, max 64, default Controller>","viewOnly":false}`
2. Host -> controller (text): `{"t":"challenge","salt":"<b64 16B>","b":"<b64 256B>"}` or
   `{"t":"error","code":"...","message":"..."}`.
3. Controller -> host (text): `{"t":"proof","a":"<b64 256B>","m1":"<b64 32B>"}`.
   Host replies `{"t":"error","code":"auth_failed",...}` and closes on failure.
4. Host -> controller (text): `{"t":"ok","m2":"<b64 32B>"}`. Verify M2 before proceeding.
5. Both sides switch to AES-256-GCM session packets. Controller waits up to 90 s for the first
   encrypted control message:
   - `accepted {viewOnly}` -> success; negotiated view-only = `accepted.viewOnly`.
   - `rejected {reason}` -> failure with `reason` (`rejected` or `approval_timeout`).

SRP formulas (all hashes SHA-256, `|` = concatenation):

```
k  = H(N | PAD(g))
x  = H(salt | H(I | ":" | P))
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

## Control messages

Flat JSON object with `type` plus optional fields; unknown fields are ignored; keys are matched
case-insensitively for robustness (`id`, `ID`, `timestampMs`).

Controller -> host: `hello {name, version, platform}`, `select_display {display}`,
`set_stream {quality 30-95, maxFps 5-30, scale 0.25-1.0, paused?}`, `mouse_move {nx, ny}`,
`mouse_button {button left|right|middle, down, nx?, ny?}`, `mouse_wheel {delta}` (multiples of
120), `key {vk, down, extended}`, `text {text}`, `clipboard_get`, `clipboard_set {text}`,
`ping {id}`, `disconnect`, `file_start {transferId, fileName, fileSize}`,
`file_complete {transferId, fileSize}`, `file_cancel {transferId}`,
`host_file_accept {transferId, fileName}`, `host_file_reject {transferId, message}`,
`host_file_done {transferId, fileName, fileSize}`, `host_file_error {transferId, message}`.

Host -> controller: `session_info {hostName, platform, version, displays[], supportsClipboard,
supportsFileTransfer, viewOnly, protocolVersion}`, `accepted {viewOnly}`, `rejected {reason}`,
`pong {id, hostTimeMs}`, `clipboard {text}`, `notice {message, level?}`, `error {code, message}`,
`file_accept {transferId, fileName}`, `file_done {transferId, fileName, fileSize}`,
`file_error {transferId, message}`, `host_file_start {transferId, fileName, fileSize}`,
`host_file_complete {transferId, fileSize}`, `host_file_cancel {transferId}`.

`displays[]` entries: `{index, name, x, y, width, height, primary}`.

## View-only

Requested in `hello.viewOnly`. The host answers `accepted {viewOnly}` and `session_info {viewOnly,
supportsClipboard:false, supportsFileTransfer:false}`. The Android controller must compute
`effectiveViewOnly = request.viewOnly || handshake.viewOnly || sessionInfo.viewOnly` and, when
true, block all input, clipboard, and file operations locally (also reject `host_file_start`),
while still allowing `set_stream`, `select_display`, `ping` and `disconnect`.

## File transfer

- One active transfer per direction per session. Chunks must arrive in exact offset order with no
  gaps or overlap; receivers reject wrong offsets, chunks past the announced size, and chunks
  larger than 64 KiB.
- Controller -> host: `file_start` -> host replies `file_accept {transferId, fileName}` (possibly
  renamed to avoid collisions) -> chunks -> `file_complete` -> `file_done` or `file_error`.
- Host -> controller: `host_file_start` -> controller replies `host_file_accept {transferId,
  fileName}` or `host_file_reject` -> chunks -> `host_file_complete` -> controller replies
  `host_file_done` or `host_file_error`. Offers expire after 60 s.
- File names are sanitized with `FileTransferRules.sanitizeFileName` (strip directories, replace
  `< > : " / \ | ? *` and control characters with `_`, trim trailing dots/spaces, prefix Windows
  reserved device names with `_`, truncate to 120 chars keeping a short extension).
- Partial files are deleted on cancel, error, or session end.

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
- Ping every ~2 s with `{type:"ping", id}`; host replies `pong {id, hostTimeMs}`; latency =
  now - send time.
- Invalid messages, oversized frames, failed decryption, or unexpected packets close the session
  and record a failure reason in history.
