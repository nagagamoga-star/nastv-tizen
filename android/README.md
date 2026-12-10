# NasTV for Android

Native app for phone, tablet, Android TV and Google TV. It finds the NAS's DLNA server (SSDP), lists folders, and plays video and audio with Media3 ExoPlayer, straight from the NAS. `.srt` subtitles listed by the server are loaded automatically. Resume position is kept per file.

It plays on the device it runs on. On a Google TV Streamer it plays on the TV with the TV remote. On a phone it plays on the phone: this app does not cast to another screen. For phone-as-remote on a TV, use `web/`.

## Install
Download `NasTV-android-debug.apk` from the android-latest pre-release on the Releases page (or the `NasTV-android-debug` artifact of a Build run). Copy it to the device and open it, allowing installs from that source. On Android TV, use a file manager app or `adb install NasTV-android-debug.apk`.

The APK is debug-signed with a key generated on the build machine. Each build has a different signature, so install a newer build by uninstalling the old one first (resume positions are lost).

## Build yourself
Android Studio: open the `android/` folder. Command line: `gradle assembleDebug` with Gradle 8.7+, JDK 17 and the Android SDK (platform 34). Output: `app/build/outputs/apk/debug/`.

## Use
Open the app. It scans the network. If the NAS is not found, choose "Enter IP address..." and type the NAS IP, with or without `:port` (without a port it tries 9000, 50001 and 8200).

## Limits
- Same as the other versions: you only see what the NAS's DLNA server lists.
- Android will play whatever its codecs allow. ExoPlayer handles MKV and most common formats, but some audio (DTS) depends on the device.
- Not verified on a device yet.
