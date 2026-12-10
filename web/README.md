# NasTV web

Phone as remote, TV browser as the screen. One zero-dependency Node server (Node 18 or newer) on any computer that stays on: a Raspberry Pi, the spare laptop, a mini PC.

Why a server is needed: a web page cannot send the UDP discovery packets, and cannot talk to a DLNA server directly because those servers send no CORS headers. The server does discovery, folder browsing and subtitle conversion, and relays remote-control commands to the TV page.

## Run
```
cd web
node server.js
```
It prints two addresses.
- **Phone:** open the first one. Tap Servers, then Scan network (or enter the NAS IP). Browse and tap a file. Or tap Files and choose a video from the share.
- **TV:** open the second one (`/tv`) in the Samsung TV's web browser once. Leave it open. The phone page shows "TV connected".

DLNA "Play on TV" sends the file's NAS address to the TV page, which plays it directly from the NAS. "Play here" plays a DLNA item in the phone's own browser.

Files "Play on TV" is different. The phone sends an opaque id. The TV browser requests `/api/media/<id>` from this server and plays that. The phone does not download or play the file, including when the TV page is closed. Details, format limits, and the manual TV checklist are in [docs/PLAYBACK.md](../docs/PLAYBACK.md).

## Notes
- Subtitles: `.srt` only, converted to WebVTT by the server.
- Resume positions are kept in the phone browser, per file.
- Test: `node test/test.js` (mock NAS and a temporary folder, no real NAS needed).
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
