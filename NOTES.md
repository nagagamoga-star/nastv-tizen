# NOTES

Read this before changing NasTV.

## Goal

NasTV is a lean alternative to BubbleUPnP: a simple file explorer that can show media info and subtitles, sort media, and later stream and cast. It should stay small.

## Constraints

- The file share and the TV-browser player stay in `web/`. The Android app is a remote for that server, and it can also hand a DLNA item to a DLNA renderer when the server is not running. Do not copy the file explorer into the Samsung app.
- No unnecessary dependencies. The web server stays plain Node.
- LAN only. Do not add accounts, and do not expose the server to the internet.
- Do not put the owner's hardware, share names, serials, device ids, or real LAN addresses in the repo. Say "a home NAS", and use a placeholder such as `192.168.1.10`. Leave the copyright name in `LICENSE` as it is. Do not rewrite git history to scrub old commits.
- The share address and any login live in `web/share.settings.json` (gitignored) or in `NASTV_SHARE_PATH`, `NASTV_SHARE_URL`, `NASTV_SHARE_USER`, and `NASTV_SHARE_PASSWORD`. Never print them in the page or the logs.
- The file explorer is read-only. No delete, move, rename, or upload.
- Online subtitle download and online metadata scraping stay off unless they are explicitly chosen later. Both would send filenames off the network.
- Casting means handing a file to a TV that is already a DLNA player. The one exception is the Android Google Cast button. Do not add other casting libraries.

## Current state

- `web/`, `android/`, and `tizen/` browse through DLNA. Some NAS DLNA servers hide `.mkv` and subtitle files. Ports worth trying are 9000, 50001, and 8200.
- `web/` also has a read-only file explorer. It reads a folder the computer has mounted, or a WebDAV collection if `url` is set and `path` is empty. See `web/README.md` and `docs/PLAN.md`.
- Each folder can be sorted by name (natural episode order), date, or size. An `.srt` beside a video is matched by filename. Titles, posters, and episode details come from `.nfo` or `.json` sidecars and image files already in the folder.
- Files playback streams that video from the NasTV server to the `/tv` page, or to a DLNA MediaRenderer picked in **Play on**. The phone, in the browser or the Android app, sends an opaque id. The server builds the media address. The phone does not play the file. See `docs/PLAYBACK.md`. DLNA browsing can still play on the phone. With no NasTV server running, the Android app can still hand a DLNA item to a renderer it found on the LAN. Online subtitles and online metadata scraping are not built. The Android app also has a Google Cast button (Media3 CastPlayer), added at the owner's request so playback can move to a TV the way VLC does. It is the only casting library in the repo and it is phone-side only. DLNA SOAP remains the route that needs no library. Cast is untested against a Samsung TV.
- MP4 with H.264 and AAC is the baseline to try on the TV. MKV, HEVC, DTS, and whether external subtitles appear are unverified. DTS is unsupported on 2025 and 2026 Samsung TVs according to Samsung's own specification pages. Not tried on a real TV.
