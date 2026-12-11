# Files playback on the Samsung TV

This is the assessment of `main` after the read-only file explorer (PR #1), and the playback design that landed on top of it. The phone page now uses the **Play on** bar instead of the old "TV connected" chip. The Files command is still an id, not a URL. Automated tests do not prove that a Samsung TV can decode a file. The manual checklists at the bottom are the only TV checks, and they have not been run here.

## What main already did

NasTV is three LAN-only clients. The file share and the TV-browser player stay in `web/`. The Android app can connect to this server as a remote and follows the same Files rule: it sends `{ cmd: "load", source: "files", id, target }` and does not play the file. It can also hand a DLNA item to a renderer without this server. The Tizen app still browses DLNA only.

The Node server (`web/server.js`, no packages) does four jobs:

- DLNA discovery and folder browsing, because a browser cannot send SSDP and a DLNA server does not send CORS headers.
- Subtitle conversion. `/api/sub?u=` fetches an `.srt` from a LAN address and turns it into WebVTT (`srtToVtt`).
- A remote-control relay. The phone page and the TV page (`/tv`, `player.html`) each hold a Server-Sent Events connection to `/api/events`. The phone POSTs `/api/cmd`. The server checks a DLNA media address with `assertLan` and forwards the command to the TV page. The TV page reports position, pause, and errors to `/api/status`, and the server forwards that to the phone.
- A read-only Files browser (`web/share.js`). A mounted folder is used when `path` is set. Otherwise a WebDAV collection is read with HTTP PROPFIND and GET. Credentials stay in `web/share.settings.json` or in `NASTV_SHARE_*` and are not written into the page or the log. Listing rejects `..`, skips symlinks, and checks that a resolved path stays inside the share. WebDAV addresses must be plain `http` on a private IPv4 LAN (`web/lan.js`). Loopback is allowed only when `NASTV_ALLOW_LOOPBACK=1`, which the tests set.

On the phone, DLNA has "Play on TV" and "Play here". Play on TV tells the TV page to set `<video src>` to the NAS URL, so the TV fetches that file from the NAS. Play here plays that same NAS URL in the phone browser. Files, before this change, only listed folders. Tapping a file showed its name. Nothing was streamed.

The TV page already implements play, pause, seek, stop, a tap-to-start fallback when `play()` is rejected, and an on-screen error for the media element's error code. Those commands travel over the existing SSE relay.

## Playback flow

The phone is the remote. The NasTV server is the only place that can read the share. The Samsung TV browser is the player. The phone does not download, decode, relay, or play the file, and it does not switch to phone playback when the TV is missing or the format fails.

1. Start `node server.js` on a computer that is on the home LAN and can already see the share (a mounted folder, or a WebDAV collection). Do not forward the port.
2. Open the phone page. Tap Files. The listing is the existing `/api/files` response.
3. Tap a video. The row is selected. Tap Play on TV.
4. The TV browser must already be on `/tv`. The phone sends `{ cmd: "load", source: "files", id, start }` to `/api/cmd`. `id` is the opaque token from the listing. The request has no URL and no path.
5. The server checks the token, checks that the file is a video inside the configured share, and finds a sibling `.srt` by filename. It then sends the TV page `{ cmd: "load", url: "/api/media/<id>", subMode: "direct", sub, title, start }` over the existing SSE channel.
6. The TV page sets the HTML5 video source to that same-origin address. The TV browser requests it from the NasTV server, including Range requests when it seeks. The server streams the bytes. The phone is not on that path.
7. Pause, resume, seek, and stop are the same `/api/cmd` messages the DLNA remote already used (`pause`, `resume`, `toggle`, `seek`, `seekto`, `stop`). The TV page applies them to the video element and reports status back.
8. If `/tv` is not open, the command response says `playerOnline: false`. The phone shows that, and it does not play the file. If the TV later disconnects, the phone says so and still does not play the file. A decode error is shown on the TV and on the phone. There is no second player.

DLNA is unchanged. Play on TV still hands the NAS URL to the TV page after `assertLan`. Play here still plays a DLNA item in the phone browser. Files has no Play here control. A Files item has no media URL the phone could assign to a video element, and `play()` returns immediately when the page is in Files mode.

## File identifiers

Browsing still uses share-relative names (`Season 2`, `clip.mp4`). The phone needs those to draw the folders. They are not a filesystem path on the server, not a WebDAV URL, and not a password.

Playback uses a different identifier. Each video in a listing gets an `id`. The id is AES-256-GCM of the share-relative name, with a random IV and a key that exists only in that server process (`web/mediaid.js`). The phone and the TV see the token. They cannot turn it back into a name, and a restarted server rejects tokens from the previous process. Two listings of the same file produce different tokens. Both work until the process exits.

The TV requests `/api/media/<id>` and, if there is a matching subtitle, `/api/media/<id>/sub`. A name, a `..` segment, or an absolute path in that URL is not a token and is rejected. A token that decrypts to a path with `..` is rejected before any file is opened. A symlink is not opened. A file that is not a video extension is rejected with 415, including when the token was made for `notes.txt`.

Resume positions stay in the phone's `localStorage`, keyed by the share-relative name the phone already has. That key is not sent to the TV. The TV receives only the token, a display title, and a start offset in seconds.

## HTTP delivery

`GET` and `HEAD /api/media/<id>` stream the file.

- No `Range` header: `200` with `Content-Length` and `Accept-Ranges: bytes`.
- A satisfiable single range, including `bytes=start-`, `bytes=start-end`, and a suffix `bytes=-n`: `206` with `Content-Length` and `Content-Range: bytes start-end/size`.
- An unsatisfiable range: `416` with `Content-Range: bytes */size` and an empty body.
- A header with several ranges is answered with the first range only. The response is not `multipart/byteranges`.
- `Content-Type` comes from the extension (`video/mp4`, `video/x-matroska`, and the other video extensions the Files browser already lists). `X-Content-Type-Options: nosniff` is set. The `Content-Disposition` filename is the basename only.

A mounted file is read with `fs.createReadStream` over the requested byte span, after `realpath` has been checked against the share root. A WebDAV file is fetched with the same `Range` header. Upstream response headers are not copied, so a WebDAV address or credential on those headers does not reach the TV. If the WebDAV server answers `206`, the body is piped through. If it ignores `Range` and answers `200`, the server skips and forwards only the requested span and then stops reading. That still does not load the file into one buffer. A seek near the end of a large file on a WebDAV server that ignores `Range` does pull the preceding bytes from the NAS and discard them. A server that honors `Range` does not.

The TV page refuses a direct-mode command whose URL is not `/api/media/<token>`. A query string such as `?url=http://...` is ignored. `POST /api/cmd` with `source: "files"` is rejected when it also carries a `url`. Any other `source` is rejected, so it cannot fall through to the DLNA URL check. The DLNA check still refuses a public address.

## Subtitles

The match is the one the Files browser already uses: an `.srt` whose name is the video's basename plus `.srt`, or the basename plus a dot, more text, and `.srt`. `other.srt` beside `clip.mp4` does not match. The first matches are served as `/api/media/<id>/sub` and `/api/media/<id>/sub/1`, converted with the existing `srtToVtt` function. The TV page attaches them with a `<track>` element. Text larger than the existing 256KB cap is not returned.

## Risks

- The TV browser may reject the container or the codecs. The file then does not play. Nothing transcodes it, and the phone does not play it instead.
- WebDAV without Range support makes late seeks expensive, as described above.
- Anyone on the LAN can open the app. There is no login. That is the existing NasTV rule. Do not forward the port.
- Opaque ids die with the process. The phone asks for a fresh listing after a restart, so playback still works. An old bookmarked media URL does not.
- This was not run on a television. Passing the mock tests is not a format claim.

## Files this change touches

- `web/mediaid.js` — opaque tokens.
- `web/media.js` — Range parsing and the media HTTP response.
- `web/share.js` — resolve a token's relative name to a mounted file or a WebDAV GET, and read a sibling `.srt`.
- `web/server.js` — `/api/media/` and the Files branch of `/api/cmd`.
- `web/public/app.js`, `index.html`, `style.css` — select a video, Play on TV, remote, and the offline message.
- `web/public/player.js`, `player.html` — play a same-origin media URL and reject anything else in direct mode.
- `web/test/media.test.js`, `web/test/test.js` — the automated cases below.
- `README.md`, `web/README.md`, `NOTES.md`, `docs/PLAN.md`, this file.

DLNA browsing, the Android app, and the Tizen app are unchanged.

## Compatibility

Sources were read before the streaming code was written. Nothing below was observed on a Samsung TV.

The `/tv` page is a normal browser page. It is not a packaged Tizen application, so the Samsung AVPlay API is not available to it. Samsung's own guide says to use AVPlay for features HTML5 does not provide, including extra subtitle formats and 4K UHD video ([Playback Using AVPlay](https://developer.samsung.com/smarttv/develop/guides/multimedia/media-playback/using-avplay.html)). This change does not add AVPlay, a Tizen package, or a transcoder.

**HTML5 video.** Samsung documents the HTML5 `video` element, `play`, `pause`, and setting `currentTime` to seek, for its TV web engine ([Playback Using Video Elements](https://developer.samsung.com/smarttv/develop/guides/multimedia/media-playback/using-video-elements.html)). The web engine specification marks the HTML5 video element supported from Tizen 2.3 through Tizen 10.0, and the engine is Chromium (Chromium M56 on 2018 models, M130 on 2026 models) ([Web Engine Specifications](https://developer.samsung.com/smarttv/develop/specifications/web-engine-specifications.html)). Error code 4 is defined as the format not being supported. The TV page already shows that text.

**MP4 / H.264 / AAC, the baseline.** Samsung's TV decoder tables list MP4 and AAC, and H.264 at the profiles and levels in those tables ([2026 TV Video Specifications](https://developer.samsung.com/smarttv/develop/specifications/media-specifications/2026-tv-video-specifications.html)). The HTML5 guide points at those tables for "standard video formats". MDN lists MP4 as a container every current browser supports, and H.264 as supported in Chrome, and it recommends MP4 with H.264 and AAC as the widely supported combination ([container formats](https://developer.mozilla.org/en-US/docs/Web/Media/Guides/Formats/Containers), [video codecs](https://developer.mozilla.org/en-US/docs/Web/Media/Guides/Formats/Video_codecs)). That overlap is why MP4/H.264/AAC is the baseline to try. It is still unverified on a real set. Profile, level, resolution, and bitrate limits in the Samsung tables still apply, and they differ by model year and model group.

**MKV.** The same Samsung decoder tables list MKV as a container the TV can decode. MDN does not list Matroska as a browser media container. WebM is the Matroska-based format browsers actually play. Samsung does not publish a separate result for MKV inside the plain TV browser's `video` element, and the AVPlay guide exists specifically because HTML5 does not play everything the decoder tables list. MKV from Files is therefore unverified. The server will stream it as `video/x-matroska` and the TV page will show a decode or format error if the browser refuses it. Do not treat a streamed response as proof that the TV played it.

**HEVC / H.265.** The 2026 decoder notes list HEVC in MKV, MP4, and TS containers, with level limits. The same Samsung FAQ says 4K and 8K UHD are not HTML5 features ([Multimedia Q&A](https://developer.samsung.com/smarttv/develop/faq/multimedia.html), Q3). MDN says Chromium's HEVC support is limited to some operating systems with hardware decoding, not every Chromium build. Samsung does not say the plain browser exposes HEVC. HEVC is unverified here and is a separate manual test.

**DTS and other audio.** The 2026 audio column lists AAC, HE-AAC, AC3, DD+, MP3, and others. It does not list DTS. The page says the DTS codec is not supported on 2026 TVs. The 2025 specification says the same for 2025 TVs ([2025 TV Video Specifications](https://developer.samsung.com/smarttv/develop/specifications/media-specifications/2025-tv-video-specifications.html)). DTS is unsupported on those model years. Older sets are not documented here and are unverified. There is no transcoding step that would swap in AAC.

**External subtitles.** Samsung says the HTML5 `video` element supports external subtitles in WebVTT, and that the track file must be `.vtt` ([Playback Using Video Elements](https://developer.samsung.com/smarttv/develop/guides/multimedia/media-playback/using-video-elements.html), [Multimedia Q&A](https://developer.samsung.com/smarttv/develop/faq/multimedia.html) Q1). SRT is not the format that element accepts. This server converts a sibling `.srt` to WebVTT, which is what the DLNA path already did. WebVTT cue styling is marked supported in the web engine from Tizen 3.0. Whether this TV browser actually shows the track is unverified and is a separate manual test. Internal subtitle tracks inside MKV or MP4 are not extracted.

**Range requests and seeking.** Samsung documents seeking by setting `currentTime`, and the decoder notes say seek does not work when the file's index is corrupt. Samsung does not publish a TV-browser test for HTTP 206. Chromium, which is the TV's web engine, needs a `206 Partial Content` response to seek. Without it, Chrome will not seek reliably, while Firefox may download the whole file instead ([Seeking in HTML5 video with Chrome](https://stackoverflow.com/questions/35751736/seeking-in-html5-video-with-chrome)). This server answers `206` and `416` as defined for range requests ([RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html#name-range-requests)). Seeking a large file on a real Samsung browser is unverified.

**Autoplay.** Samsung says the `autoplay` attribute is supported (Multimedia Q&A, Q13). The TV page still shows "Press OK to start playback" if `play()` is rejected. That prompt is on the TV, not a switch to the phone.

## What the automated tests cover

`node test/test.js` in `web/` uses temporary files and a mock WebDAV server. It does not open a television and it does not decode video. The Files cases check:

- A listing id is opaque, and a second listing of the same file gets a different id that still streams the same bytes.
- A mounted file: full `200`, `HEAD`, `206` for a prefix, a middle range, a suffix, and an open-ended range, `416` for a range past the end and a reversed range, and the first range of a multi-range header.
- A nested mounted file, streamed without the folder name or the temp path in the response headers.
- WebDAV: the upstream request carries `Range` and Basic auth, the TV-facing response is `206` with the right bytes, and the password, the WebDAV URL, and upstream headers are not in the response. A WebDAV server that ignores `Range` still results in a `206` of only the requested bytes.
- Invalid tokens, a filename used as an id, a tampered token, `..`, a dotted `..` walk, an absolute path, a symlink to a file outside the share, a missing file, and a non-video file.
- A sibling `.srt` is converted to WebVTT. A differently named `.srt` is not. A video with no subtitle returns 404 on the subtitle URL.
- A public WebDAV address is refused, and the error text does not contain the address or the password.
- A Files command that also contains a URL is refused. A valid Files command arrives on the TV event stream as `/api/media/<id>` with `subMode: "direct"`, with no filesystem path, WebDAV URL, or credential. A DLNA load still relays the LAN URL. A load with some other `source` is refused.
- The phone page still has the DLNA "Play here" control, and the Files path in `app.js` does not call it.

The older DLNA browse, subtitle, SSRF, and relay tests still run in the same file.

## Manual Samsung TV checklist

Do this on a real TV, on the home LAN, with the port not forwarded. Write pass or fail next to each line. A pass here is the compatibility result. A pass of `node test/test.js` is not.

1. On a computer on the LAN, mount the share or set the WebDAV settings, then run `node server.js` in `web/`.
2. On the phone, open the printed phone address. The page should show TV offline.
3. In the Samsung TV browser, open the printed `/tv` address and leave it there. The phone should change to TV connected.
4. On the phone, open Files, select an MP4 that is H.264 with AAC audio, and tap Play on TV. The picture should appear on the TV. The phone screen should stay on the remote, not on a video.
5. From the phone: pause, play, seek with the slider, seek −10s and +30s, then stop. Each one should happen on the TV.
6. Seek near the end of a large MP4. Note whether the TV jumps or stalls.
7. Close the TV page. The phone should say the TV player is disconnected. The phone must not start the video.
8. Open `/tv` again. Repeat step 4 with each of these, as its own result, and record the on-screen error if it fails:
   - an MKV file
   - an HEVC / H.265 file
   - a file whose audio is DTS
   - a video that has a same-named `.srt` beside it, and whether the words appear on the TV
9. While a file is playing, confirm the TV page and the phone do not show a filesystem path, a WebDAV address, or a password.
10. If the TV shows "format or codec not supported", leave it. Do not expect the phone to play that file.

## DLNA MediaRenderer

The TV browser is one screen. A television that advertises `urn:schemas-upnp-org:device:MediaRenderer:1` is another. The phone picks it in **Play on**. The server then speaks SOAP to that set. The phone is still only the remote.

For a Files video the command stays `{ cmd: "load", source: "files", id, target: "dlna" }`. A URL or a path in that command is rejected. The server resolves the id, then sends `SetAVTransportURI` with `http://<lan-host>:<port>/api/media/<id>` and DIDL-Lite whose `protocolInfo` says the server can satisfy a byte range (`DLNA.ORG_OP=01`). If a sibling `.srt` matched, the DIDL also carries `sec:CaptionInfoEx` and `sec:CaptionInfo` pointing at `/api/media/<id>/caption.srt`. That response is the original subtitle text, not WebVTT. The TV browser still uses the WebVTT track. Seek is `Seek` with `Unit` `REL_TIME`. Volume is `RenderingControl` `SetVolume` on the Master channel. While that renderer is the active output, the server polls position and transport about once a second and forwards them on the same SSE stream the TV browser already used, so every open controller shows the same place in the file.

A DLNA browse item is different. Its media address is already an HTTP URL on the NAS. The server checks `assertLan` and passes that URL through. It does not copy the file. **This phone** can play that DLNA URL in the phone browser. It cannot play a Files video. Switching Play on moves the current item when the target is allowed to play it: Files can move between the TV browser and a renderer, and it stops rather than fall back to the phone.

Google Cast is not implemented. See [PLAN.md](PLAN.md).

## Manual DLNA renderer checklist (Samsung TV)

Do this on a real set, on the home LAN, with the port not forwarded. Write pass or fail next to each line. Passing `node test/test.js` does not play a file on a television. The mock renderer in the tests checks the SOAP conversation only.

1. On a computer on the LAN, run `node server.js` in `web/`. Note the printed phone address.
2. On the phone, open that address. Open **Play on**. Tap the refresh control. The Samsung TV should appear by the name it advertises (for example a living-room name), not only as "TV browser".
3. Leave the Samsung browser closed for this pass. Select the renderer. In Files, open an MP4 that is H.264 with AAC. The picture should appear on the TV. The phone should stay on the remote. It must not start its own video.
4. On the phone: pause, play, seek with the bar, seek −10s and +30s, then stop. Each one should happen on the TV. This is `Pause`, `Play`, and `Seek` with `REL_TIME` on `AVTransport`.
5. Move the volume control and release it. The TV volume should change (`SetVolume`, Master channel) and should not jump back for a few seconds.
6. Repeat with a video that has a same-named `.srt` beside it. Note whether the words appear. The server sends that file as `sec:CaptionInfoEx` / `sec:CaptionInfo` (`sec:type="srt"`). A fail here is still a useful result.
7. Switch **Play on** to **TV browser** while the file is playing, with `/tv` open in the Samsung browser. Playback should leave the renderer and continue in the browser. Switch back to the renderer and confirm the browser stops.
8. In Files, open **Play on** and try **This phone**. It should be unavailable, and the phone must not play the file.
9. In the DLNA library (not Files), **This phone** should play that item. Confirm a Files video still does not.
10. While the renderer is playing, confirm the phone does not show a filesystem path, a WebDAV address, or a password.

## Known limitations

- No transcoding, no ffmpeg, and no extra packages.
- MKV, HEVC, DTS, and on-screen external subtitles are not claimed as working. DTS is unsupported on 2025 and 2026 Samsung TVs according to Samsung's specification pages.
- Subtitle files inside a video container are not read. Only a sibling `.srt` is, and only after conversion to WebVTT, and only up to 256KB.
- The phone will not play a Files video, including when the TV page is closed or the browser cannot decode the file.
- DLNA "Play here" is unchanged and can still play a DLNA item on the phone.
- WebDAV servers that ignore Range make late seeks read from the start of the file up to the requested offset.
- Multi-range responses are not generated.
- There is no login. The server must stay on the LAN.
