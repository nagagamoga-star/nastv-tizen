# NasTV

Browse a home NAS and play its video and audio, with one small app per platform. All three are LAN only. Read [NOTES.md](NOTES.md) before adding features. The plan for the file explorer, subtitles, media info, and later streaming is in [docs/PLAN.md](docs/PLAN.md).

| Folder | What it is | Plays on | Status |
|---|---|---|---|
| [`web/`](web) | Node server, phone page, TV page, a read-only file explorer, Files playback, and DLNA renderer casting | The TV browser or a DLNA MediaRenderer plays. The phone is the remote. DLNA can still play on the phone. | Server, relay, file explorer, Files streaming, and a mock renderer tested without a real NAS or TV. Not tried on a real TV or a home NAS. |
| [`android/`](android) | Native Android app (phone, tablet, Android TV, Google TV) | The device it runs on | Built by GitHub Actions. Not run on a device yet. |
| [`tizen/`](tizen) | Samsung Tizen TV app (sideload) | The Samsung TV, with the TV remote | Logic tested against a mock NAS. Not run on a TV yet. |

## Which one to use

- **Phone as remote, playing on the Samsung TV:** `web/`. Run the server on any always-on computer on the LAN. **Play on** chooses the screen: the TV browser at `/tv`, a DLNA MediaRenderer the TV already is, or (DLNA only) this phone. A video from Files is streamed by this server. The phone sends an id, not a URL, and it does not play that file. DLNA can still play on the phone. MP4 with H.264 and AAC is the baseline to try. MKV, HEVC, DTS, and external subtitles are unverified. Keyboard shortcuts and a small CLI are documented in [`web/README.md`](web/README.md). See [docs/PLAYBACK.md](docs/PLAYBACK.md).
- **Google TV Streamer or other Android TV:** `android/`. Install the APK on the TV and use the remote.
- **No extra computer, Samsung TV with Developer Mode:** `tizen/`.

## Builds

GitHub Actions builds the Android APK and runs the web tests on every push. Every push to `main` refreshes the **android-latest** pre-release on the Releases page with a debug-signed APK.

## Limits shared by all three

- DLNA browsing only sees what the NAS DLNA server lists. Some NAS DLNA servers omit some file types, notably `.mkv`, and may hide subtitles. The web file explorer reads the file share instead, so those files can still be listed there. The Android and Samsung apps still use DLNA only.
- No login. Anyone on your network can use them. Do not forward any port to the internet.

MIT licensed, see [LICENSE](LICENSE).
