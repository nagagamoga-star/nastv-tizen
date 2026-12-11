# NasTV web

Phone as remote. The screen is the TV browser or a DLNA MediaRenderer. One zero-dependency Node server (Node 18 or newer) on any computer that stays on: a Raspberry Pi, the spare laptop, a mini PC.

The server also answers an SSDP search for `urn:nastv:service:web:1` (UDP 1900) and `GET /api/hello`, so the Android app can find it without typing its address. If another program already uses UDP 1900 exclusively, this is skipped and typing the address still works.

Why a server is needed: a web page cannot send the UDP discovery packets, and cannot talk to a DLNA device directly because those devices send no CORS headers. The server does discovery, folder browsing, subtitle conversion, renderer SOAP, and relays remote-control commands to the TV page.

## Run
```
cd web
node server.js
```
It prints two addresses.
- **Phone:** open the first one. Tap Servers, then Scan network (or enter the NAS IP). Browse and tap a file. Or tap Files and choose a video from the share.
- **TV browser:** open the second one (`/tv`) in the Samsung TV's web browser once, if you want that page to be the screen. Leave it open.

The bottom bar is the remote. **Play on** lists three kinds of output:

- **TV browser** — the `/tv` page, with a live online or offline line.
- **A DLNA MediaRenderer** — any television the server found with SSDP. Refresh keeps the rows that are already listed until the new scan finishes. The active output stays at the top. The last 32 outputs you actually pick are remembered in the browser and sorted by how often and how recently you used them.
- **This phone** — plays a DLNA item in this browser. It is not available for Files. The phone does not download or play a Files video, including when no screen is connected.

**Movies** and **Shows** sit beside **Files**. They are the same share, grouped from the filename (`S01E02`, `1x02`, `Season 1` / `Episode 2`, `Specials`). A `.nfo` or `.json` sidecar wins when it is present. `GET /api/library` scans once and again when `?refresh=1`. Sample clips and system folders are skipped. Nothing is looked up online.

**Continue watching** is kept in this browser. An item past 30 seconds and under about 90% shows "Stopped at mm:ss". Resume sends `startAt` with the load command. Play from start sends `0`. Crossing about 90% marks it watched. The phone still does not play a Files video.

Files playback sends `{ cmd: "load", source: "files", id, target, startAt }` and nothing else. `startAt` is optional. The older `start` field is still accepted. The server builds `http://<lan-host>:<port>/api/media/<id>` for a renderer, or tells the `/tv` page to request that same path. A sibling `.srt` is WebVTT for the browser and `sec:CaptionInfoEx` for a renderer. Details, format limits, and both manual checklists are in [docs/PLAYBACK.md](../docs/PLAYBACK.md).

On a keyboard, the controller page uses Space for play/pause, Left for −10s, Right for +30s, Up and Down for volume, Esc to stop, and `?` for the shortcut card. Keys are ignored while typing in a field. The page follows the system light or dark setting.

## CLI

With the server already running on this computer:

```
node nastv.js devices
node nastv.js now-playing
node nastv.js play-pause
node nastv.js pause
node nastv.js stop
node nastv.js seek 90
node nastv.js seek +10
node nastv.js seek -10
node nastv.js volume 30
```

`NASTV_URL` overrides the server address. When it is unset, the CLI uses `http://127.0.0.1:8080` (or `PORT` if you set that). That is the machine the server is on, not another phone.

## Notes
- Subtitles: `.srt` only, converted to WebVTT by the server.
- Resume positions are kept in the phone browser, per file.
- Test: `node test/test.js` (mock NAS, a mock DLNA renderer, and a temporary folder, no real NAS or TV needed). `node --test test/cast.test.js` runs the casting cases on their own.
- Binds to all interfaces on port 8080. Change with `PORT=9090 node server.js`.
- LAN only. There is no login. The server refuses to fetch anything outside private IPv4 ranges.

## File share

The phone page has a **Files** button. It lists the NAS file share itself, including files a DLNA server hides (`.mkv`, subtitles, artwork). It is read-only: nothing is deleted, moved, renamed, or uploaded. DLNA browsing is unchanged.

The share is not configured in the page. On the computer that runs the server, either mount the share and set a folder, or point at a WebDAV collection. Copy `share.settings.example.json` to `share.settings.json` (that file is gitignored) or use environment variables. Environment variables override the file.

- `path` or `NASTV_SHARE_PATH`: a mounted folder. This is used when it is set.
- `url` or `NASTV_SHARE_URL`: WebDAV collection, for example `http://192.168.1.10/share`. Used only when `path` is empty. It has to be plain `http` on a private LAN address, the same rule as DLNA.
- `user` / `NASTV_SHARE_USER` and `password` / `NASTV_SHARE_PASSWORD`: optional WebDAV login.
- `NASTV_SHARE_SETTINGS`: another path for the JSON file, if you keep it outside this folder.

The address and the login are never printed in the page or the server log. WebDAV is plain HTTP PROPFIND and GET, so no extra package is required. In-process SMB is not built in, because that would need a library; mount the share and set `path` instead.

Each folder sorts by name (episode 2 before episode 10), date, or size. An `.srt` beside a video is matched by filename and, for Files playback, converted to WebVTT for the TV. A `.nfo` or `.json` sidecar, and image files such as `poster.jpg` or `Episode 2.jpg`, supply the title, poster, and episode details. Nothing is downloaded from the internet.

The media address the TV requests is `/api/media/<id>`. The id is not a filesystem path or a WebDAV URL. Range requests are answered with `206`, and an unsatisfiable range with `416`. The file is streamed, not loaded into one buffer.

## Known weak points
- MP4 with H.264 and AAC is the baseline. MKV, HEVC, DTS, and external subtitles showing on the TV are unverified. Samsung's 2025 and 2026 specifications say DTS is not supported. The TV page shows a format or decode error, and the phone does not play the file instead. Sources and the manual checklist are in [docs/PLAYBACK.md](../docs/PLAYBACK.md).
- The TV browser may block autoplay with sound the first time. Samsung documents the `autoplay` attribute as supported, and the TV page still shows "Press OK to start playback" if `play()` is rejected. That prompt is on the TV.
- Discovery needs UDP multicast to work between the server and the NAS. On a wired computer next to the NAS this is normally fine. If Scan finds nothing, enter the NAS IP, for example `192.168.1.10`.

## Android
The Android app can use this server as a remote. It stores the server address on the phone. Files playback from the app is the same `/api/cmd` load, with `target` of `tv` or `dlna`, and the phone does not play the file. `GET /api/renderers` fills the Play on list beside the renderers the phone found itself. Without this server, the app can still hand a DLNA item to a renderer on the LAN.
