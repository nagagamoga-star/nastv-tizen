# NasTV for Android

Native app for a phone, a tablet, Android TV, and Google TV. It finds DLNA media servers and DLNA renderers on the LAN (SSDP), lists folders, and plays video and audio with Media3 ExoPlayer when **Play on** is **This phone**. `.srt` subtitles listed by the server are loaded with that item. Resume position is kept per file.

**Play on** is the bottom bar. It lists:

- **TV browser** (`/tv`), online or offline once the app is connected to a NasTV server
- each DLNA MediaRenderer found by the phone, and any the NasTV server reports, without duplicate rows
- **This phone**, for a DLNA item only

The active output stays first. The last 32 outputs you actually pick then order the rest by how often and how recently you chose them. The list follows the system light or dark theme. There is no theme switch.

A DLNA item can be handed to a renderer with no NasTV server running. The app sends `SetAVTransportURI`, `Play`, `Pause`, `Stop`, and `Seek`, and reads position and volume back. That path does not use a casting SDK.

Connect the app to a computer running `web/` with an address like `http://192.168.1.10:8080` (that placeholder is not a real server; the address you type stays on the phone). **Files** then lists the share, with name, date, or size order, and the title, episode, and subtitle names already next to the videos. Choosing a Files video posts `{ cmd: "load", source: "files", id, target, startAt }` to `/api/cmd`. The phone does not download, decode, or play that file, including when the TV page is closed. **This phone** is not a choice for Files.

**Movies** and **Shows** use the same server listing, grouped by filename unless a sidecar already names the episode. **Continue watching** is stored on the phone. Resume asks the TV or the renderer to seek. While a renderer or the TV browser is the screen, a foreground notification shows the title, the target, and Play/Pause and Stop, so those controls survive locking the phone. Notifications are requested on Android 13 and newer. Casting still starts if that request is denied.

## Install
Download `NasTV-android-debug.apk` from the android-latest pre-release on the Releases page (or the `NasTV-android-debug` artifact of a Build run). Copy it to the device and open it, allowing installs from that source. On Android TV, use a file manager app or `adb install NasTV-android-debug.apk`.

Every build is signed with the fixed key `nastv-sideload.keystore` in this folder, and its version code rises with each build, so a new APK installs over an older one and keeps your settings. The key is public on purpose (anyone could build an APK that updates yours), which is acceptable for sideloading and not for a store. Builds made before this change used a different key: uninstall that one once, then updates work.

## Build yourself
Android Studio: open the `android/` folder. Command line: `./gradlew testDebugUnitTest assembleDebug` with JDK 17 and the Android SDK (platform 34). Output: `app/build/outputs/apk/debug/`. Release builds are shrunk with R8 (`isMinifyEnabled` and `isShrinkResources`). Debug builds stay unminified so the tests stay fast.

## Use
Open the app. The last NasTV server and the last DLNA renderers appear at once, dimmed as "last seen", and a scan in the background confirms the ones that are still there. A Wi-Fi change starts that scan again. Discovery stays on the Wi-Fi network, and the multicast lock is held only while the phone is on Wi-Fi.

If the NAS is not found, choose "Enter IP address..." and type the NAS IP, with or without `:port` (without a port it tries 9000, 50001 and 8200). **NasTV** connects to the NasTV server for Files and the TV browser. The app checks a remembered address with `/api/hello` (about 350 ms) at the same time as an SSDP search, and it uses whichever answers first. It asks the rest of the phone's /24 on port 8080 only when that search finds nothing, and it stops at the first host that answers. **NasTV**, then **Find automatically**, repeats the search. **Forget** stops the automatic search until you connect again.

The search box matches phone files, the cached NAS library and folders, and DLNA rows already loaded. Results fill in as each of those is ready.

**Phone** lists the videos and music stored on the phone (Android asks for media access the first time). **Recent** is the 50 newest files, **Folders** groups them, and **All** is the flat list. Sort by name, date, size, or duration, and show video, audio, or both. The list is kept in memory and re-read only after MediaStore actually changes. Video rows load a thumbnail. Long-press to select, then Share, Cast to the DLNA renderer chosen in **Play on**, or Delete. Delete uses Android's own confirm dialog (Android 11 or newer) and never applies to NAS files.
- *This phone* plays them with ExoPlayer, offline.
- *A DLNA renderer* or *TV browser (`/tv`)*: the app serves the file from the phone over a small local HTTP server (address `http://<phone IP>:<port>/m/<token>`, tokens are unguessable, private networks only) and the TV pulls it from there. Keep the app open while casting: Android may stop the server if the app is closed or the phone sleeps. Casting needs the phone on the same Wi-Fi as the TV.

## Cast button
The cast icon beside the title uses Google Cast, the protocol VLC uses. Start something on *This phone*, tap the icon, pick the TV: playback moves to the TV at the same position, and the phone becomes the remote (pause, seek, volume, stop). Phone files and NAS files are both fetched by the TV from their own address, so the phone does not relay NAS video. Disconnecting carries on from the same spot on the phone.
- The TV must support Google Cast. A Samsung that VLC can cast to almost certainly does, but this app has not been run against it.
- The Cast default receiver plays MP4 and common formats. [Guessing] MKV, HEVC and DTS audio may fail on it; the app shows the error.
- Needs Google Play services on the phone. Without them the icon is hidden.

## Limits
- DLNA browsing only sees what the NAS DLNA server lists. Files, when the NasTV server is configured, sees the share.
- Android will play a DLNA item with whatever codecs the device has. ExoPlayer handles MKV and most common formats, but some audio (DTS) depends on the device. A Files item is not played here.
- Phone media: no subtitles (only `.srt` files that MediaStore does not list), and no casting over mobile data.
- Not verified on a device yet.
