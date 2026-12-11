# MusikKu — Listen Together

The party server behind **Listen together**: create a six-character code, share
it, and up to five signed-in devices listen to the same thing at the same time.
Anyone in the party can control the music.

Go + a WebSocket per device. Listen Together party state remains in memory.
Community TTML contributions use a separate persistent store and are disabled
unless a durable storage directory is configured.

```bash
go run .
go test -v ./...
```

---

## Community TTML storage

The optional Community Lyrics API shares listener-imported TTML across devices:

- `GET /api/community-lyrics/{trackID}` returns the shared document for the
  exact track ID.
- `POST /api/community-lyrics/{trackID}` accepts `title` and `ttml`. The
  first valid contribution is immutable: an identical retry is idempotent, but
  a different document receives `409` and cannot overwrite the original.
- There is no delete endpoint. The user's device-local TTML import is stored
  separately from the remote cache and is never replaced by a GET response.
- Documents are limited to 1 MiB, validated as timed TTML, addressed by a
  SHA-256-derived filename, and protected by per-IP rate limits and a bounded
  entry count.

Set `MUSIKKU_COMMUNITY_LYRICS_DIR` to a persistent directory to enable the API.
The Oracle/systemd deployment creates `/var/lib/bitchord-jam` and configures
this path in `bitchord-jam.service`. The data survives service restarts and
deploys.

**Render Free cannot use this file store.** Its filesystem is ephemeral and
discards files when the service restarts or spins down. The Render Free
blueprint therefore leaves the API disabled; do not point this setting at
`/tmp` or another ephemeral directory. To enable it on Render, attach a
persistent disk to a paid web service and set the directory to a path under
the disk's mount path. The API returns `503` when persistent storage is not
configured, while local TTML imports and ordinary lyrics providers continue
working normally.

## Spicy Lyrics provider

The Android player can request Spicy Lyrics through the MusikKu backend. The
backend performs an exact title/artist/duration match and only then requests
that recording's best sync. The provider response is returned with
`Cache-Control: no-store`; the Android player keeps it in memory for the active
track only. It is not written into the persistent lyrics cache or downloaded
audio tags, and the lyrics share-card picker is disabled while this provider is
selected. Contributor attribution is rendered at the end of the lyrics scroll.

Set `SPICY_LYRICS_SECRET_KEY` on the backend service (Render Dashboard →
Environment) to the secret key issued for the MusikKu Server application. Do
not commit the key, put it in GitHub source, or add it to Android build config.
The route `GET /api/spicy-lyrics` accepts `title`, `artist`, `duration` in
seconds, and optional `album`; it is intended only for the MusikKu player, not
as a general-purpose lyrics API. Requests are rate-limited per IP and only the
first exact recording match is used.

The Android app derives this route from the active Listen Together backend base
URL (the build's `LISTEN_TOGETHER_SERVER` value, or a custom server selected in
the app). That backend must run this route and have
`SPICY_LYRICS_SECRET_KEY` configured. The key must remain on the server; it is
never included in Android configuration or requests from the app to the
upstream provider.

The provider's terms require in-app display only, contributor credits, and any
stored response to be refreshed or discarded within 30 days. MusikKu currently
avoids persistent storage entirely for this source.

## How devices stay in time

This is the part worth reading before changing anything. Nothing here is
synchronised by broadcasting "play now" — a frame that arrives 40 ms late on one
phone and 300 ms late on another would start them a quarter of a second apart,
and re-sending it more often would not fix that, only re-spread it.

Instead the server holds **a position and the server time that position was true
at**:

```jsonc
{
  "positionMs": 42000,          // where the party was...
  "anchorMs": 1757630001234,    // ...at this instant on the server's clock
  "isPlaying": true
}
```

Each device knows its own offset from that clock, so it can answer "where should
I be *right now*" locally, whenever it likes, without another round trip:

```
serverNow   = deviceNow + clockOffset
playhead    = positionMs + max(0, serverNow - anchorMs)      // while playing
playhead    = positionMs                                      // while paused
```

A delayed frame carries an anchor that is correspondingly further in the past,
so it still lands the device in exactly the right place. That is the whole
trick, and four things protect it:

1. **The clock offset is measured, not assumed.** Each device sends
   `{"type":"ping","clientMs":…}`; the server replies with that stamp untouched
   plus its own. Offset is `serverMs - (t0 + t1) / 2`, error is bounded by half
   the round trip, and keeping the sample with the *smallest* round trip is what
   makes this accurate over mobile data. Same idea as NTP. `GET /api/time` gives
   a client a first estimate before it has a socket.
2. **The server clock never jumps.** `clock/clock.go` reads the wall clock once
   and advances it monotonically after that, so an NTP step on the host cannot
   rewrite the anchor under a room full of phones at once.
3. **Resuming is scheduled slightly ahead.** Play and seek anchor
   `JAM_PLAY_LEAD_MS` (default 350 ms) into the future, so every device aims at
   one common instant and has time to buffer, instead of each starting whenever
   its own packet landed. Before that instant, `PositionAt` holds at the
   position rather than running backwards.
4. **The truth is re-stated on a timer.** Every `JAM_STATE_HEARTBEAT_MS`
   (default 5 s) each party is told again where it is, unprompted. Lost frames,
   a phone coming back from doze, an offset that has wandered — none of those
   announce themselves, so correctness must not depend on anyone asking.

The server's state is the truth. Devices *report* their real playhead
(`{"type":"report"}`), but that is only logged — a party is never averaged
towards a straggler on a bad connection.

## Identity, and what it is worth

Creating or joining sends `userId`, `deviceId`, `displayName` and an optional `avatarUrl`. The current Android client does **not** send a Google/YouTube account ID or profile avatar: it creates a random UUID per app installation, sends that UUID as `deviceId`, derives `userId` as the first 32 characters of `SHA-256("anonymous:" + deviceId)`, uses the locally chosen party nickname (or `Listener`), and sends `avatarUrl: null`.

The server cannot independently verify a participant's identity. It keeps the unguessable membership **token** minted on join and requires it for subsequent party actions. The token is returned only to that client and is not the same as the device ID or the hashed user ID. The server implementation in this repository keeps active party state in process memory rather than a persistent database; that does not prevent the server operator or hosting provider from observing requests and the metadata sent to it.

If that trade ever stops being acceptable, the place to change it is
`Party.Join`: have the client send a short-lived proof from the account layer and
verify it there. Nothing above that function would need to move.

## Capacity and lifecycle

- **Five devices** (`JAM_MAX_MEMBERS`), counted per device rather than per
  account — the same person on a phone and a tablet is two streams.
- **Rejoining reclaims a slot.** Reinstall, force-stop, a socket the grace
  period outlived: all come back through the same path, so a party of five does
  not fill with ghosts of the same five devices.
- **A dropped socket is not a departure.** The membership survives
  `JAM_DISCONNECT_GRACE_MS` (default 45 s), which is what makes a tunnel or a
  screen-off invisible to everyone else.
- **The host is privileged only if it says so.** By default anyone may control
  the music and the role just decides who inherits it, passing on when the host
  leaves rather than ending the party. A host may also set `hostOnlyControl`,
  after which the server refuses every playback and queue action from anybody
  else — see the control actions below. The setting belongs to the party, so a
  new host inherits it rather than being locked out of a party they now own.
- Parties are swept when nobody has been connected for
  `JAM_EMPTY_PARTY_TTL_MS`, and unconditionally after `JAM_PARTY_MAX_AGE_MS`.

## API

All bodies and frames are camelCase — the only client is the Android app, and
matching Kotlin's naming keeps `@SerialName` off every field.

### REST

| | |
|---|---|
| `GET /healthz` | Render's health check. |
| `GET /api/time` | `{"serverMs":…}` — a clock sample before the socket exists. |
| `POST /api/parties` | Create a party and join it as host. Body: `userId`, `deviceId`, `displayName`, `avatarUrl?`. → `201` with `code`, `token`, `you`, `party`. Creation is capped per IP and by the service-wide party limit. |
| `POST /api/parties/{code}/join` | Same body. `404` unknown code, `409` full, `422` no identity, `429` when the client IP exceeds the join-attempt limit. The code is normalised first, so lower case, spaces, and `O`/`I`/`L` typed for `0`/`1` all work. |
| `GET /api/parties/{code}` | Full snapshot. Needs `Authorization: Bearer <token>`. |
| `POST /api/parties/{code}/leave` | Give up the slot. Needs the bearer token. |

### WebSocket — `/ws/parties/{code}`

Pass the party token in `Authorization: Bearer <token>` during the WebSocket
handshake. Tokens are intentionally not accepted in the URL, which prevents
them from being recorded in common HTTP access logs.

A browser cannot set that header on a WebSocket, so the web player offers the
token as a subprotocol instead: `Sec-WebSocket-Protocol: bitchord.v1,
bitchord.token.<token>`. The server answers `bitchord.v1` and never echoes the
token. The browser's `Origin` must be in `JAM_ALLOWED_ORIGINS`.

Client → server:

```jsonc
{"type": "ping",    "clientMs": 1757630000000}
{"type": "sync"}                                   // re-send me the state
{"type": "syncQueue"}                              // my queue copy is stale
{"type": "report",  "positionMs": 42210, "isPlaying": true}
{"type": "control", "action": "play",        "positionMs": 42000}
{"type": "control", "action": "pause",       "positionMs": 42000}   // positionMs optional
{"type": "control", "action": "seek",        "positionMs": 90000}   // required
{"type": "control", "action": "setTrack",    "track": {…}, "positionMs": 0, "isPlaying": true}
{"type": "control", "action": "setQueue",    "queue": [{…}], "queueIndex": 0}
{"type": "control", "action": "queueAdd",    "tracks": [{…}], "playNext": false}
{"type": "control", "action": "queueRemove", "videoId": "…"}
{"type": "control", "action": "queueClear"}
{"type": "control", "action": "queueMove",   "fromIndex": 2, "toIndex": 5, "videoId": "…"}
{"type": "control", "action": "next"}
{"type": "control", "action": "previous"}
{"type": "control", "action": "setHostOnlyControl", "enabled": true}   // host only
```

`setMaxMembers`, `kick` and `setHostOnlyControl` are host-only and answer
`403 host_only` to anybody else. While `hostOnlyControl` is on, so is every
action above them in that list — `play`, `pause`, `seek`, `setTrack`,
`setQueue`, `queueAdd`, `queueRemove`, `queueClear`, `queueMove`, `next`,
`previous` and `setAutoplay` — which is what makes the restriction real rather
than a matter of the app hiding its own buttons.

The flag travels on the `members` frame, alongside `maxMembers`, and in the
snapshot; it is deliberately not on the state frame, which rides the heartbeat.
Absent from either — an older server — it reads as `false`, which is the
behaviour the feature shipped with.

A `bye` frame carries a `reason`: `left` when a member gives up their own slot,
`kicked` when the host removes them. The server holds no grudge — a removed
device may rejoin immediately as far as it is concerned — but the reason lets a
client shut its own door, which is what the Android app does for 24 hours.

A `track` is `{videoId, title, artist, thumbnailUrl, durationMs, fromAutoplay}` — enough to
identify and to *show* a song, and nothing more. Stream URLs, sources, quality
and download state stay each device's own business, so two people in a party can
be on different sources at different bitrates and still be in the same place.

Playback state also carries `startedBy` and `startedByName`, identifying the
member who selected the current track. They change only with the track;
`updatedBy` continues to identify the most recent play, pause, seek, or track
control. Keeping the name in the state preserves the attribution if that member
leaves before the song ends.

Server → client:

```jsonc
{"type": "welcome", "you": {…}, "party": {…}, "serverMs": …}
{"type": "pong",    "clientMs": …, "serverMs": …}
{"type": "state",   "playback": {…}, "serverMs": …}
{"type": "queue",   "queue": {"seq": 3, "index": 1, "items": [{…}]}, "serverMs": …}
{"type": "members", "members": [{…}], "maxMembers": 5, "serverMs": …}
{"type": "error",   "error": "rate_limited", "message": "…"}
{"type": "bye",     "reason": "left"}
```

Every mutation bumps `playback.seq`. **Clients must ignore any state whose `seq`
is not greater than the last one they applied** — that is what makes two people
hitting pause at the same moment settle instead of oscillate. A control is
broadcast to the sender too, so the controlling device re-anchors off the same
frame as everyone else rather than running on a state it predicted locally.

### The queue travels separately

**`state` does not contain the queue.** It carries `queueSeq`, `queueIndex` and
`queueLength`, and that is all. The list itself arrives:

- **whole, in a snapshot** — `welcome` and `GET /api/parties/{code}` both carry
  `party.queue`, because a device that has just arrived has no other way to
  learn it;
- **on change** — a queue control broadcasts a `queue` frame *before* the
  `state` frame, so nobody ever holds a state pointing at an index in a list
  they have not been given;
- **on request** — a client whose `queue.seq` disagrees with the `queueSeq` in a
  state frame sends `syncQueue`. That is the self-healing half: a missed queue
  broadcast is noticed on the very next heartbeat rather than lived with.

This split is the single biggest thing keeping the service cheap. The state
frame goes to every device every few seconds forever, and the queue is the one
field in it that is both large and almost never different — a 50-track queue on
the heartbeat was roughly twenty times the bytes of everything else combined,
paid continuously, on other people's mobile data. Adding a field to `ToWire`
that grows with the queue puts all of that straight back; put it in
`QueueToWire` instead.

### Shared queue limits and delta moves

To keep memory, bandwidth, and latency strictly bounded:

- **Upcoming limit** (`JAM_MAX_UPCOMING_QUEUE`, default 25): A party holds at
  most 25 upcoming songs (excluding the active track). Additions past 25 are
  clamped or rejected with `queue_full`.
- **Delta actions**: Rather than replacing the whole array on every gesture,
  clients send lightweight deltas (`queueAdd`, `queueRemove`, `queueClear`,
  `queueMove`).
- **Race condition resilience**: `queueMove` carries an optional `videoId`
  alongside indices. If concurrent network lag (e.g. 800 ms mobile latency) or
  a track completion shifts indices, the server resolves `fromIndex` from the
  track's `videoId` under the party lock, preventing misplaced drops.
- **Repeated tracks**: the queue keeps its history, so it can hold the playing
  track twice. `setQueue` keeps the sender's `queueIndex` when it names the
  playing track, and `setTrack` without one takes the copy nearest the current
  index (the next slot first) rather than the first copy from the top.
- **AutoPlay de-duplication**: `queueAdd` drops `fromAutoplay` tracks already
  waiting after the current one (or repeated in the batch). A batch that is
  entirely such tracks succeeds without changing the queue. Hand-queued tracks
  are never filtered.

## Deploying to an Oracle Cloud VM (optional)

This optional self-managed deployment runs the MusikKu Listen Together service on a VM and a public domain that you control. Do not point this deployment at an upstream BitChord host. The example below uses a placeholder domain. It can use one Always Free
`VM.Standard.E2.1.Micro` (1 OCPU, 1 GB) on Ubuntu 24.04 in ap-mumbai-1, with
Caddy in front for HTTPS and WebSockets. Files are in `deploy/`.

1. **Create the VM**: Compute -> Instances -> Create. Image *Canonical Ubuntu
   24.04*, shape *VM.Standard.E2.1.Micro* (tagged Always Free), public subnet,
   public IPv4 on, paste your SSH public key.
2. **Open 80/443 in the VCN**: Networking -> VCN -> Security -> *Default
   Security List* -> Add Ingress Rule: source `0.0.0.0/0`, TCP, destination
   ports `80,443`.
3. **DNS**: an `A` record for the host name pointing at the VM's public IP.
   It has to resolve before step 4 can get a certificate.
4. **Install** (from a copy of `backend/` on the VM):

   ```sh
   sudo DOMAIN=jam.example.com bash deploy/setup.sh
   ```

   **One-time migration for an existing VM:** older installs may have a restricted deploy hook that still pulls `kushagrasinghx/BitChord`. Before enabling automatic deployment, check out this MusikKu repository on the VM and rerun the setup script from its `backend/` directory. This replaces the installed forced-command hook with the MusikKu version while keeping the existing SSH key and domain:

   ```sh
   git clone https://github.com/Rulzz77/Musikku.git
   cd Musikku/backend
   sudo bash -c 'DOMAIN="$(cat /etc/bitchord-domain)" bash deploy/setup.sh'
   ```

   Only after that migration, set the repository Actions variable `MUSIKKU_ORACLE_HOOK_MIGRATED` to `true`. Until then the workflow runs Go tests and shell syntax checks but skips the VM deploy. The deploy hook now fetches `Rulzz77/Musikku` and verifies `/healthz` on that same VM; it no longer checks the upstream BitChord domain.

   It installs Go, builds the server into `/opt/bitchord-jam`, runs it as the
   `bitchord-jam` systemd service on `:8000`, installs Caddy for the domain, and
   opens 80/443 in the VM's own iptables. Oracle's Ubuntu images carry a REJECT
   rule besides the security list, so both have to be opened. Re-run the same
   command to deploy a new build.

Check it with `curl https://<domain>/healthz`. Logs are in
`journalctl -u bitchord-jam` and `journalctl -u caddy`.

## Deploying to Render

The blueprint is `render.yaml`, but Render reads blueprints from the repository
root and this one lives in `backend/`. Either copy it up a level, or create the
service by hand — which is one screen:

- **New → Web Service**, connect this repo
- **Root Directory** `backend`
- **Runtime** Go
- **Build Command** `go build -o server .`
- **Start Command** `./server`
- **Health check path** `/healthz`
- **Instances** 1
- **Environment variable** `JAM_TRUST_PROXY=true` (Render's Cloudflare edge supplies the trusted `CF-Connecting-IP` header).

The rate limiters need the real visitor IP, not Render's shared proxy address.
For Render, enable `JAM_TRUST_PROXY=true`; the server prefers the validated
`CF-Connecting-IP` value. For another reverse proxy, enable this only when
that proxy overwrites or sanitizes `X-Forwarded-For` so its first address is
the actual client IP. Do not blindly trust an incoming client-supplied header.

Then point the app at `https://<service>.onrender.com`, by adding this to
`local.properties` at the repository root:

```properties
LISTEN_TOGETHER_SERVER=https://<service>.onrender.com
```

That becomes `BuildConfig.LISTEN_TOGETHER_SERVER` and seeds the address box on
the Listen Together screen. It is only a default — anything typed into that box
wins and persists, so running your own copy of this server never means editing
the build. `local.properties` is gitignored, so a fresh checkout builds with an
empty default and simply asks for an address the first time the screen is
opened.

Two things about Render specifically:

- **Keep it to one instance.** A party lives in the memory of the instance
  holding its WebSockets, so a second instance is a second, disjoint set of
  parties, and a join lands in whichever one the load balancer picked. Outgrowing
  that is a Redis pub/sub swap behind `PartyStore` — nothing above it moves.
- **The free plan spins down after ~15 minutes idle**, which closes every
  WebSocket and drops every party, and the next request then waits ~30 s for a
  cold start. Fine for development; for real use this wants the paid instance
  type, where the process stays up (or a free uptime monitor pinging `/healthz`
  every 12 minutes).

### Environment

Every one of these is optional — `config/config.go` carries the same defaults.

| Variable | Default | |
|---|---|---|
| `JAM_MAX_MEMBERS` | `5` | Devices per party. |
| `JAM_STATE_HEARTBEAT_MS` | `5000` | How often the truth is re-stated. |
| `JAM_PLAY_LEAD_MS` | `350` | How far ahead a resume is scheduled. |
| `JAM_MAX_UPCOMING_QUEUE` | `25` | Maximum upcoming tracks in shared queue. |
| `JAM_MAX_QUEUE_LENGTH` | `26` | Hard limit on total queue length (`1 + MaxUpcomingQueue`). |
| `JAM_DISCONNECT_GRACE_MS` | `45000` | How long a lost socket keeps its slot. |
| `JAM_EMPTY_PARTY_TTL_MS` | `120000` | How long an empty party survives. |
| `JAM_PARTY_MAX_AGE_MS` | `43200000` | Hard ceiling on a party's life. |
| `JAM_CONTROL_RATE_PER_SECOND` | `25` | Per-member control ceiling. |
| `JAM_FRAME_RATE_PER_SECOND` | `30` | Per-member WebSocket frame ceiling, including ping and sync frames. |
| `JAM_MAX_PARTIES` | `50` | Maximum concurrent parties. Conservative default for Render Free (250 sockets at five devices each). |
| `JAM_CREATE_RATE_PER_MINUTE` | `2` | Maximum new parties per client IP per minute. |
| `JAM_JOIN_RATE_PER_MINUTE` | `20` | Maximum join attempts per client IP per minute. |
| `JAM_RATE_LIMIT_MAX_ENTRIES` | `10000` | Maximum tracked client IPs before new creations are rejected, preventing the limiter itself from growing without bound. |
| `JAM_REQUEST_MAX_BYTES` | `16384` | Maximum REST request size. |
| `JAM_WEBSOCKET_MAX_BYTES` | `16384` | Maximum incoming WebSocket message size. |
| `JAM_CONNECTION_IDLE_MS` | `900000` | Close a WebSocket that sends no message for 15 minutes. |
| `JAM_ALLOWED_ORIGINS` | *(none)* | Comma-separated browser Origin allowlist. Native clients send no Origin and remain supported. |
| `JAM_TRUST_PROXY` | `false` | Trust `CF-Connecting-IP` first; otherwise use the first `X-Forwarded-For` value only when the reverse proxy overwrites/sanitizes that header. |
| `JAM_PUBLIC_ORIGIN` | *(none)* | Public origin emitted verbatim in invite deep links, e.g. `https://party.example.com`. Set it when TLS terminates upstream and `X-Forwarded-Proto` may be rewritten or dropped along the way. |
| `PORT` | `8000` | Port the server listens on. |

## Layout

```
clock/clock.go        The one clock, monotonic so anchors never jump
codes/codes.go        Six-character codes, and reading a mistyped one charitably
config/config.go      Environment knobs
hub/hub.go            Who holds a socket, and how a frame reaches everyone
party/party.go        Party, Member, PlaybackState — the sync rule, in-memory state
protocol/protocol.go  Action and frame-type names
main.go               REST routes, the socket loop, the heartbeat ticker
main_test.go          REST endpoints and WebSocket integration tests
party/party_test.go   Capacity limits, queue limits, delta moves, step
```
