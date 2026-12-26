# Remote control and Play on (self-hosted)

A phone running the ARVIO Android app can control the web player in a browser
tab that has this server open, and send a film or episode to that tab to play
("Play on"). The server relays the messages; the phone and the browser never
talk to each other directly. Both must reach the server, for example over a
Tailnet.

It needs the shared household account: `NEXT_PUBLIC_SELF_HOSTED=true` and
`ARVIO_TRUSTED_NETWORK_SYNC=true`. With either off, every `/api/remote/*` route
answers `404 {"error":"not_found"}`. The network is the access control, as for
account sync. It does not exist on the hosted site.

## Roles

- **Receiver**: a browser tab running the web app. It keeps one server-sent
  events (SSE) connection open, receives commands, acknowledges each, and posts
  its player status.
- **Controller**: the Android app. It lists receivers, sends commands, and
  watches status.

Both authenticate with a household **access token** from
`POST /api/account/auth-login` (see the account sync docs), sent as
`Authorization: Bearer <token>`. Routes a browser opens with `EventSource`
also accept it as the `access_token` query parameter. A missing or invalid
token gets `401 {"error":"unauthorized"}`; the client refreshes with
`/api/account/auth-refresh` and retries once.

The ARVIO Android app on a **TV** that is signed in to this server is a receiver
too, listed with `kind: "tv"` (it reports `platform: "android-tv"`). The GitHub
APK keeps a small background service connected, also after a restart, so a
phone can open ARVIO on the TV when it is closed. Since Android 10 the TV must
allow this once ("Display over other apps"; the app asks). Without it a closed
app answers `{ok:false, error:"cannot_open"}`. The TV reports a profile only
while the app is on screen (or playing) with that profile open. When nobody is
using it (`profileId: null`: the app is closed or on the profile picker), a
`playMedia` opens the phone's profile first and then the title. It does not ask
for that profile's PIN: the phone only sends the profile open on it, which took
the PIN there. A TV where another profile is open answers `different_profile`.

## Identity

- `deviceId`: per browser (web: `localStorage["arvio.web.remote.deviceId"]`) or
  per phone install. `[A-Za-z0-9_-]{8,64}`.
- `tabId`: per browser tab (web: `sessionStorage`), same pattern. A browser with
  several ARVIO tabs is one device; the server delivers each command to the
  connection of that device that was **active most recently** (connected, or
  posted a status with `active: true`: visible, focused or playing).
- `name`: shown on the phone, at most 60 characters, trimmed; control characters
  removed. Web default: "<Browser> on <OS>", editable in Settings.

## Routes

All bodies are JSON, at most 64 KiB (`413 {"error":"payload_too_large"}`).
Responses carry `cache-control: no-store`. Types are in
`web/lib/remote/protocol.ts`.

### `GET /api/remote/events?deviceId&tabId&name&platform&access_token` (receiver, SSE)

Registers the tab and holds the connection open. `content-type:
text/event-stream`, `cache-control: no-store, no-transform`,
`x-accel-buffering: no`.

- First: `event: hello` with `data: {"protocol":1,"deviceId":"…","tabId":"…"}`.
- Every 15 s: a comment line `: ping`.
- Each command: `event: command` with `data:` a `RemoteCommandEnvelope`
  (`{commandId, command, from?, sentAt}`).
- A newer connection with the same `deviceId` + `tabId` replaces the older one
  (the older stream is closed).
- Invalid `deviceId`/`tabId`: `400 {"error":"invalid_device"}`.

### `POST /api/remote/status` (receiver)

`{deviceId, tabId, name?, platform?, active?: boolean, profileId?: string | null, status: RemotePlayerStatus | null}`
→ `200 {"ok":true}`. Sent on every meaningful change (state, track, media)
and every 5 s while playing; `null` when the player is closed. The server
keeps the newest status per device and tells watching controllers.
`profileId` is the profile in use in the tab, `null` (or left out) when none is
open; a change of profile is posted at once.

### `POST /api/remote/ack` (receiver)

`{commandId, ack: RemoteCommandAck}` → `200 {"ok":true}`. The receiver
acknowledges each command as soon as it has accepted or refused it (for
`playMedia`: once it has started opening the title, not when video starts).
Unknown or expired `commandId`: `200 {"ok":false}`.

### `GET /api/remote/devices` (controller)

→ `200 {"devices": RemoteDeviceSummary[]}`, newest activity first. Online
devices, plus devices that went offline in the last 10 minutes
(`online: false`). Each has the `profileId` of the tab commands go to, `null`
when no profile is open there. The Android app's "Play on" list shows only
devices on the phone's own profile and TVs with `profileId: null`; its remote
control screen lists all. A
server from before this field leaves it out, and the app then lists every device.

### `POST /api/remote/command` (controller)

`{deviceId, command: RemoteCommand, from?: {deviceId?, name?}}`

- Validated against the command shapes below; bad input is
  `400 {"error":"invalid_command"}`.
- Device not connected: `404 {"error":"device_offline"}`.
- Otherwise the server sends it to the device's active tab and waits up to
  5 s for the ack: `200 {"delivered":true,"commandId":"…","ack":RemoteCommandAck|null}`
  (`ack: null` when it timed out; the command was still delivered).

### `GET /api/remote/watch?deviceId?&access_token` (controller, SSE)

Live updates for a controller screen. Without `deviceId`, all devices.

- On connect and whenever the list (or a device's `profileId`) changes: `event: devices`,
  `data: {"devices": RemoteDeviceSummary[]}`.
- On every status post: `event: status`,
  `data: {"deviceId":"…","status": RemotePlayerStatus|null}`.
- `: ping` every 15 s.

Controllers that cannot hold a stream may poll `/api/remote/devices` instead.

## Commands

| `type` | fields | receiver does |
|---|---|---|
| `play` / `pause` / `toggle` | | play, pause, toggle the open player |
| `seek` | `positionSeconds` (≥ 0) | seek to that position |
| `seekBy` | `deltaSeconds` (−3600…3600) | skip forward/back |
| `volume` | `level` (0…1) | set volume (unmutes when > 0) |
| `mute` | `muted` | mute or unmute |
| `subtitle` | `trackId` (string, or `null` for off) | id from `status.subtitleTracks` |
| `audio` | `trackId` | id from `status.audioTracks` |
| `next` | | play the next episode |
| `close` | | close the player |
| `playMedia` | `media`, `stream?`, `startPositionSeconds?`, `profileId?` | open and play a title |

Transport commands with no open player are acknowledged
`{ok:false, error:"not_playing"}`.

### `playMedia`

- `media` (`RemoteMedia`): `tmdbId`, `mediaType` (`movie`/`tv`), and for
  episodes TMDB `season` and `episode`. `imdbId`, titles and artwork are hints.
- `profileId`: the phone's active profile. Profiles are shared through the
  household account, so the id is the same on both. A title only continues on
  a tab that uses the same profile: a tab on another profile (or a command
  without a `profileId`) gets `{ok:false, error:"different_profile"}`, and the
  tab never switches away from the profile in use. A tab with no profile chosen
  yet opens the phone's profile, unless it has a PIN
  (`{ok:false, error:"profile_locked"}`) or does not exist there
  (`{ok:false, error:"no_profile"}`). Kids profiles keep their gate
  (`kids_blocked`).
- `stream` (`RemoteStream`, optional): the exact source picked on the phone.
  The tab plays it only when a browser can: an `http(s)` URL, not a magnet or
  bare info hash, no required request headers
  (`behaviorHints.proxyHeaders.request`), and not a loopback or emulator host
  (`localhost`, `127.*`, `10.0.2.2`, `[::1]`). Then the ack's `mode` is
  `"exact"`. Otherwise, or if that stream fails, the tab finds a source
  itself with its own addons, as its Play button does: `mode: "auto"`. A TV can
  also send request headers, so it plays those sources too, but only when its
  decoders can handle the formats named in `source`, `quality` and `filename`
  (4K, HEVC 10-bit, AV1, Dolby Vision …). Otherwise it answers `mode: "auto"` and
  prefers sources it can decode; if a source fails there, it tries the next one.
- `startPositionSeconds`: resume point. Without it the tab uses its own
  Continue Watching position.
- Playback always uses the browser player, never a configured external player.
- Browsers may refuse to start with sound without a click in that tab; the
  tab then shows its start prompt and reports `status.playBlocked: true`.
  Fullscreen cannot be started remotely.

## Limits

50 devices, 8 connections per device, commands kept for ack 5 s, devices
dropped 10 minutes after their last connection closes. All state is in the
server's memory: a restart forgets devices; tabs reconnect on their own.
