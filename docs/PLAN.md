# Plan

NasTV is a small LAN browser for a home NAS. It should list every file, sort it, and show subtitles and media info that already sit beside the videos. Streaming and casting come later. It is not a full media centre, and it should not grow features it does not need.

New work goes into `web/` only. The Android app and the Samsung app stay thin clients of what is already there, so the same feature is not built three times. Do not add a dependency unless the job cannot be done with Node itself.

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
