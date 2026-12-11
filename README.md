# NasTV

Browse a home NAS and play its video and audio, with one small app per platform. All three are LAN only. Read [NOTES.md](NOTES.md) before adding features. The plan for the file explorer, subtitles, media info, and later streaming is in [docs/PLAN.md](docs/PLAN.md).

| Folder | What it is | Plays on | Status |
|---|---|---|---|
| [`web/`](web) | Node server, phone page, TV page, a read-only file explorer, Files playback, and DLNA renderer casting | The TV browser or a DLNA MediaRenderer plays. The phone is the remote. DLNA can still play on the phone. | Server, relay, file explorer, Files streaming, and a mock renderer tested without a real NAS or TV. Not tried on a real TV or a home NAS. |
| [`android/`](android) | Native Android app (phone, tablet, Android TV, Google TV). DLNA browse, Play on, and a remote for the NasTV server | This phone plays DLNA. A DLNA renderer or the TV browser plays when chosen. Files stay on the server. | Unit tests and a debug APK from GitHub Actions. Not run on a device yet. |
| [`tizen/`](tizen) | Samsung Tizen TV app (sideload) | The Samsung TV, with the TV remote | Logic tested against a mock NAS. Not run on a TV yet. |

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
