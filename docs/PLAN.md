# Plan

NasTV is a small LAN browser for a home NAS. It should list every file, sort it, and show subtitles and media info that already sit beside the videos. Streaming and casting come later. It is not a full media centre, and it should not grow features it does not need.

The file share and the TV-browser player live in `web/`. The Android app is a remote for that server, and it can hand a DLNA item to a renderer without the server. The Samsung app stays a DLNA browser. Do not add a dependency unless the job cannot be done with Node itself, and do not add a casting library.

## 1. Privacy tidy-up

The public repo should not name a NAS brand or model, a real LAN address, a share name, a device id, or a serial. Docs, pages, and examples say "a home NAS" and use a placeholder address such as `192.168.1.10`. Useful facts stay, including which DLNA ports to try and that some NAS DLNA servers hide `.mkv` and subtitle files. The copyright line in `LICENSE` stays as it is. Git history is left as it is.

## 2. Read-only file explorer

`web/` reads the NAS file share directly, so the listing includes files the DLNA server hides, including `.mkv` and subtitle files. Browsing is read-only: no delete, move, rename, or upload. DLNA browsing stays as it is. The share address and any login come from a gitignored settings file or from environment variables, and they are never written into the page or the logs. The server still refuses to fetch an address that is not on the private LAN.

## 3. Sorting

Each folder can be sorted by name, date, or size. Name order is natural, so episode 2 comes before episode 10.

## 4. Subtitles

An `.srt` file beside a video is matched by filename. Downloading subtitles from the internet is a later option, off by default, because it would send filenames outside the network.

## 5. Media info

Titles, posters, and episode details are read from metadata files and artwork already stored beside the videos. There is no online scraping service unless one is chosen later.

## 6. Streaming to the TV browser

Files playback streams the chosen video from the share to the Samsung TV browser. The phone only sends the command. The design, the format limits, and the manual TV checklist are in [PLAYBACK.md](PLAYBACK.md). There is no transcoder.

## 7. Casting to a DLNA renderer

The same Files rule now reaches a television that is already a DLNA MediaRenderer. The phone sends `{ cmd: "load", source: "files", id, target }`. It does not send a URL or a path. The server builds `http://<lan-host>:<port>/api/media/<id>` from a private interface address the set can open, then calls `SetAVTransportURI` and `Play` itself. Pause, seek (`REL_TIME`), and volume are the same SOAP service. A sibling `.srt` is offered as `sec:CaptionInfoEx`. The phone still does not download or play the file.

Discovery is the SSDP search the server already did for a MediaServer, repeated for `urn:schemas-upnp-org:device:MediaRenderer:1`. The description XML yields `AVTransport` and `RenderingControl` control URLs. Every one of those URLs is checked with `assertLan` before use. There is still no casting library and no new package. Node's UDP socket and `fetch` are enough, because DLNA control is SOAP over HTTP.

Google Cast is deferred on purpose. Cast discovery is mDNS, and Cast playback is the Cast v2 channel: TLS plus a private message protocol. That is a library, or a large protocol stack, for a job DLNA already does on the sets this project cares about. It can be a later choice. It is not required to hand a file to a TV.

## 8. The phone page and the CLI

The phone page keeps one slim bar: what is playing, the transport controls, and **Play on**. That menu lists the TV browser (`/tv`) with its live online or offline state, each discovered MediaRenderer, and **This phone**. This phone is only for a DLNA item. Files stays disabled there, and the page still will not play a Files video. The active output stays first. The last 32 explicit choices in `localStorage` then order the rest by how often and how recently they were picked. The bar follows the system light or dark setting. There is no theme switch.

`web/nastv.js` is a small CLI against a server that is already running. `NASTV_URL` defaults to `http://127.0.0.1:8080` on that machine. It can list devices, show what is playing, and send pause, stop, seek, and volume.

## 9. Android

The Android app uses the same Play on bar. **TV browser** (`/tv`) shows online or offline from `/api/events` once the phone has been pointed at the server (`http://192.168.1.10:8080` is the shape of that address, stored only on the phone). On launch the last server and the last DLNA renderers are shown immediately, dimmed until a scan confirms them. A remembered server is checked with `/api/hello` (about 350 ms) at the same time as SSDP, and the first valid answer wins. The /24 walk runs only when SSDP finds nothing, and it stops at the first hit. Sockets bind to the active Wi-Fi network, the multicast lock is held only on Wi-Fi, and a Wi-Fi change starts a short rescan. Renderers found by the phone are listed with the ones from `/api/renderers`, one row per control URL. **This phone** plays a DLNA item, or a file stored on the phone, in ExoPlayer. It stays disabled for Files, Movies, and Shows.

A Files video posts `{ cmd: "load", source: "files", id, target }` to the server, plus optional `startAt` when resuming. `target` is `tv` or `dlna`. The phone does not download or play that file. The local HTTP server that hands a phone file to a renderer only accepts an `Origin.Phone` id, so a NAS Files id cannot be streamed from the phone. With no NasTV server, the same app still browses DLNA and sends `SetAVTransportURI` itself, then polls the renderer about once a second. The last 32 explicit Play on choices are kept in `SharedPreferences` and order the list the same way as the phone page. One search box matches phone files, the cached library and folder listing, and DLNA rows already loaded. Phone media is cached and re-read when MediaStore changes, with Recent, Folders, and All. The screen follows the system light or dark theme, edge to edge. There is no theme switch. Google Cast remains the one phone-side library. DLNA SOAP needs none. Release builds are shrunk with R8. Debug builds are not.

## 10. Movies and Shows

Filenames are parsed on the computer, with no network lookup. A title, a year, and a season and episode (`S01E02`, `1x02`, `Season 1` / `Episode 2`, or `Specials` / `S00`) come out of the name. Sample clips and system folders (`$RECYCLE.BIN`, `@eaDir`, `.Trash`) are left out. A `.nfo` or `.json` sidecar already in the folder still wins when it names the same thing.

`GET /api/library` walks the configured share when asked and caches that walk until `?refresh=1`. The phone page and the Android app, once pointed at the server, show **Movies** and **Shows** (show, then season, then episode) next to the **Files** folder list. The phone still does not download the video.

## 11. Continue watching

The phone remembers `positionSec`, `durationSec`, `updatedAt`, and `watched` for each item. The web page uses `localStorage`. The Android app uses `SharedPreferences`. A Files item is keyed by a hash of its share-relative path. A DLNA item is keyed by its id. Crossing about 90% marks it watched. **Mark watched** and **Mark unwatched** do the same by hand.

**Continue watching** lists what is past 30 seconds and under 90%, newest first, with "Stopped at mm:ss". Choosing one of those offers **Resume** and **Play from start**. Resume sends `startAt` on `{ cmd: "load", source: "files", id, target, startAt }`. The TV browser or the DLNA renderer seeks there. The phone still does not receive a Files URL and still does not play the file.

## 12. Casting notification

While the Android app is casting to a DLNA renderer or controlling a NasTV TV session, a foreground service (`mediaPlayback`) keeps a compact ongoing notification: the title, the target (for example Living Room TV), and Play/Pause and Stop. On Android 13 and newer the app asks for notifications and keeps casting if the answer is no. The service stops when playback stops. There is no SMB client and no extra wake lock. Google Cast remains the one phone-side library. Deleting a phone file, on Android 11 and newer, goes through Android's own confirm dialog and is never offered for a NAS file.
