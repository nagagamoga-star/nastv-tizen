# NasTV

Browse a home NAS and play its video and audio, with one small app per platform. All three are LAN only. Read [NOTES.md](NOTES.md) before adding features. The plan is in [docs/PLAN.md](docs/PLAN.md), playback and format notes are in [docs/PLAYBACK.md](docs/PLAYBACK.md), and fixes for common problems are in [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md).

| Folder | What it is | Plays on | Status |
|---|---|---|---|
| [`web/`](web) | Node server, phone page, TV page, a read-only file explorer, Files playback, and DLNA renderer casting | The TV browser or a DLNA MediaRenderer plays. The phone is the remote. DLNA can still play on the phone. | Server, relay, file explorer, Files streaming, and a mock renderer tested without a real NAS or TV. Not tried on a real TV or a home NAS. |
| [`android/`](android) | Native Android app (phone, tablet, Android TV, Google TV). DLNA browse, Play on, phone media, a Google Cast button, and a remote for the NasTV server | This phone plays DLNA and its own files. A DLNA renderer or the TV browser plays when chosen. Files stay on the server. | Unit tests and a debug APK from GitHub Actions. Not run on a device yet. |
| [`tizen/`](tizen) | Samsung Tizen TV app (sideload) | The Samsung TV, with the TV remote | Logic tested against a mock NAS. Not run on a TV yet. |

## What it does

- **Finds your media.** DLNA servers and renderers are found by SSDP on the web server and the Android app. The Samsung app needs the NAS address typed in, because a TV app cannot send discovery packets.
- **Browses two ways.** DLNA lists what the NAS media server shows. **Files** (web server, shown in the Android app too) reads the share itself, read-only, so `.mkv`, subtitles and artwork that DLNA hides still appear. Folders sort by name (episode 2 before 10), date or size.
- **Movies and Shows.** The same share, grouped from filenames, with titles, posters and episode details taken from `.nfo` or `.json` files and images already in the folder. Nothing is looked up online.
- **Plays on the screen you pick.** **Play on** offers the TV browser (`/tv`), a DLNA renderer, or this phone. The Android app also has a Google Cast button. For NAS files the TV fetches the video straight from the NAS and the phone only sends commands. The Samsung app plays on the TV itself.
- **Phone media.** The Android app lists videos and music stored on the phone (recent, folders, or all), can search them with the NAS library and DLNA rows, and can send them to a renderer or the TV page. NAS files still never play on the phone.
- **Resume.** Position is kept per file, with **Continue watching**. In the Android app only a part-watched video asks Resume or Start over.
- **Subtitles.** An `.srt` beside a video is matched by filename and loaded on the phone, converted for the TV page, or passed to a renderer.
- **Remote controls.** Play, pause, seek, volume and stop from the phone, a notification on Android while casting, keyboard shortcuts and a small CLI on the web server.
- **Plain error messages.** The Android app says what failed ("Could not reach the NAS") and offers Retry for scan and browse failures. See [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md).
- **Private by design.** LAN only, no accounts, no login, nothing sent off the network.

Nothing here has been run on a real Samsung TV or a real NAS yet. Each folder's README says what was tested.

## Install

**Android (phone, tablet, Android TV)**
1. On the Releases page, open the **android-latest** pre-release and download `NasTV-android-debug.apk`.
2. Open it on the device and allow installs from that source.
3. Every build uses the same signing key and a rising version code, so a new APK installs over the old one. An app installed from a build made before the fixed key was added has to be uninstalled once first.

**Web server (phone page and TV page)**
1. Install Node 18 or newer on a computer that stays on.
2. `cd web && node server.js`
3. Open the first printed address on the phone, and the `/tv` address in the TV's browser.

**Samsung TV app (Tizen)**
1. On the TV, open the Apps panel, press 1 2 3 4 5, switch Developer mode on, enter the IP of the computer you install from, and restart the TV.
2. On the computer, install the app with Apps2Samsung, or package the `tizen/` folder in Tizen Studio with a Samsung certificate that includes the TV's DUID.
3. `tizen/config.xml` declares Tizen 5.0 as the minimum. No TV model has been tested yet, and Smart Monitors are unverified. More steps are in [tizen/README.md](tizen/README.md).

## Which one to use

- **Phone as remote, playing on the Samsung TV:** `web/`. Run the server on any always-on computer on the LAN. **Play on** chooses the screen: the TV browser at `/tv`, a DLNA MediaRenderer the TV already is, or (DLNA only) this phone. **Files** is the folder list. **Movies** and **Shows** group the same share from filenames, unless a `.nfo` or `.json` sidecar already says otherwise. A video from Files is streamed by this server. The phone sends an id and, to resume, `startAt`. It does not play that file. **Continue watching** stays in the browser. DLNA can still play on the phone. MP4 with H.264 and AAC is the baseline to try. MKV, HEVC, DTS, and external subtitles are unverified. Keyboard shortcuts and a small CLI are documented in [`web/README.md`](web/README.md). See [docs/PLAYBACK.md](docs/PLAYBACK.md).
- **Phone as remote, with or without the extra computer:** `android/`. It finds DLNA servers and renderers itself, so a DLNA item can play on the phone or on a renderer with no NasTV server running. Point it at the NasTV server (`http://192.168.1.10:8080` is the shape of the address) and Files, Movies, and Shows appear. A Files video is still only a command, including when Resume sends `startAt`. The phone does not play it. While a cast or a TV session is running, a notification keeps play, pause, and stop available. On a Google TV Streamer, install the APK and use the remote.
- **No extra computer, Samsung TV with Developer Mode:** `tizen/`.

## Builds

GitHub Actions builds the Android APK and runs the web tests on every push. Every push to `main` refreshes the **android-latest** pre-release on the Releases page with a debug-signed APK.

## Limits shared by all three

- DLNA browsing only sees what the NAS DLNA server lists. Some NAS DLNA servers omit some file types, notably `.mkv`, and may hide subtitles. The web file explorer reads the file share instead, so those files can still be listed there. The Android app can list that share when it is connected to the NasTV server. The Samsung app still uses DLNA only.
- No login. Anyone on your network can use them. Do not forward any port to the internet.

MIT licensed, see [LICENSE](LICENSE).
