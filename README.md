# NasTV

Browse a NAS DLNA/UPnP media server (written against a Buffalo LinkStation LS210D) and play its video and audio, with one small app per platform. All three are LAN only and read the NAS through its existing DLNA server, so nothing is installed on the NAS.

| Folder | What it is | Plays on | Status |
|---|---|---|---|
| [`web/`](web) | Node server plus a phone controller page and a TV player page | Any browser: the TV's browser (phone as remote) or the phone itself | Server and relay tested against a mock NAS. Not tried on a real TV or the Buffalo. |
| [`android/`](android) | Native Android app (phone, tablet, Android TV, Google TV) | The device it runs on | Built by GitHub Actions. Not run on a device yet. |
| [`tizen/`](tizen) | Samsung Tizen TV app (sideload) | The Samsung TV, with the TV remote | Logic tested against a mock NAS. Not run on a TV yet. |

## Which one to use

- **Phone as remote, playing on the Samsung TV:** `web/`. Run the server on any always-on computer on the LAN, open `/tv` in the Samsung TV browser, and use the phone page to choose files. Whether the TV browser plays your files (MKV, HEVC, subtitles) is the weak point and is unverified.
- **Google TV Streamer or other Android TV:** `android/`. Install the APK on the TV and use the remote.
- **No extra computer, Samsung TV with Developer Mode:** `tizen/`.

## Builds

GitHub Actions builds the Android APK and runs the web tests on every push. Every push to `main` refreshes the **android-latest** pre-release on the Releases page with a debug-signed APK.

## Limits shared by all three

- They only see what the NAS's DLNA server lists. Buffalo's built-in DLNA server is known to omit some file types, notably `.mkv`, and may hide subtitles.
- No login. Anyone on your network can use them. Do not forward any port to the internet.

MIT licensed, see [LICENSE](LICENSE).
