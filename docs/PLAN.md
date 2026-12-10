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

Files playback streams the chosen video from the share to the Samsung TV browser. The phone only sends the command. The design, the format limits, and the manual TV checklist are in [PLAYBACK.md](PLAYBACK.md). There is no transcoder. Handing a file to a TV that is itself a DLNA renderer is still not built, and it still would not need a casting library.
