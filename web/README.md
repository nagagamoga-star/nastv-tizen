# NasTV web

Phone as remote, TV browser as the screen. One zero-dependency Node server (Node 18 or newer) on any computer that stays on: a Raspberry Pi, the spare laptop, a mini PC.

Why a server is needed: a web page cannot send the UDP discovery packets, and cannot talk to a DLNA server directly because those servers send no CORS headers. The server does discovery, folder browsing and subtitle conversion, and relays remote-control commands to the TV page.

## Run
```
cd web
node server.js
```
It prints two addresses.
- **Phone:** open the first one. Tap Servers, then Scan network (or enter the NAS IP). Browse and tap a file.
- **TV:** open the second one (`/tv`) in the Samsung TV's web browser once. Leave it open. The phone page shows "TV connected".

"Play on TV" sends the file's NAS address to the TV page, which plays it directly from the NAS. The phone is only the controller (play/pause, +/-seek, volume, stop). "Play here" plays in the phone's own browser.

## Notes
- Subtitles: `.srt` only, converted to WebVTT by the server.
- Resume positions are kept in the phone browser, per file.
- Test: `node test/test.js` (mock NAS on loopback, no network needed).
- Binds to all interfaces on port 8080. Change with `PORT=9090 node server.js`.
- LAN only. There is no login. The server refuses to fetch anything outside private IPv4 ranges.

## Known weak points
- [Guessing] The Samsung TV browser may refuse some codecs or containers (MKV, HEVC, DTS audio). The TV page shows the error on screen and on the phone. If it happens, the file is not playable in that browser and the Tizen app (AVPlay) or Android app is the alternative.
- [Guessing] The TV browser may block autoplay with sound the first time. The TV page then shows "Press OK to start playback".
- Discovery needs UDP multicast to work between the server and the NAS. On a wired Pi next to the NAS this is normally fine. If Scan finds nothing, enter the NAS IP.
