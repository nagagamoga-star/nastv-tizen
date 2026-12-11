# Troubleshooting

None of this has been checked on a real Samsung TV or a real NAS yet. Items marked "likely" are reasoned, not confirmed.

## How a NAS file reaches the TV

1. The phone finds the NAS media server (SSDP) and lists folders (DLNA ContentDirectory).
2. Each file in the list has its own address, such as `http://192.168.1.10:9000/path/movie.mp4`.
3. The phone tells the screen to play that address: Google Cast, a DLNA renderer command, or a command to the NasTV server that the `/tv` page picks up.
4. The TV opens its own connection to the NAS and streams the file. The phone does not relay the video.

The TV and NAS must be on the same network, with no guest Wi-Fi, client isolation or VLAN between them. No pairing is needed between the TV and the NAS.

## Messages in the Android app

| Message | What it means | What to try |
|---|---|---|
| No media server found automatically | The scan got no answer | Retry, or Enter IP address. Check the NAS is on and its DLNA server is enabled. |
| The NAS took too long to answer | The NAS did not reply in time | Retry. Check the NAS is awake and its DLNA service is running. |
| Could not reach the NAS | The address is not reachable from the phone | Check the phone is on the same Wi-Fi as the NAS. |
| Couldn't open that folder | Any other browse failure | Retry. |
| Couldn't reach the file | The player could not fetch the file | Check the NAS and Wi-Fi. |
| The file isn't there any more | The server answered "not found" | Refresh the folder. |
| This phone can't play that file's format | No decoder for the video or audio codec | Try another file, or play it on a screen that supports the format. DTS audio is a common cause. |
| Couldn't play that file | Anything else | Try another file to see whether it is this file or the setup. |

Retry appears for scan and browse failures. Playback failures show the message only, because retrying rarely changes a format problem.

## The Cast icon

- The icon stays visible even with no device found. The chooser then says it is searching.
- If the Samsung never appears, it probably does not support Google Cast. Most Samsung TVs use Smart View or AirPlay instead (likely). Use the `/tv` page, a Tizen app, or a Cast device such as a Chromecast.
- Discovery needs the phone and TV on the same network. Guest Wi-Fi and client isolation block it.
- Without Google Play services on the phone, the Cast button cannot work.
- A quick check: open VLC on the same phone and Wi-Fi. If its cast icon lists the TV, the problem is in NasTV. If it does not, it is the TV or the network.

## The Android app will not install

- Download it again and check it is about 8 to 9 MB.
- "Package conflicts with an existing package" means the installed copy was signed with a different key. Uninstall it once, then install. Builds from the fixed key onward update over each other.
- Allow installs from the browser or file manager you used. Choose "Install anyway" if Play Protect warns.

## Nothing plays on the TV

- MP4 with H.264 and AAC is the format to try first. MKV, HEVC and DTS audio are the usual failures.
- Open the file address in the TV's own browser. If it loads, the network is fine and the problem is the format.
- See [PLAYBACK.md](PLAYBACK.md) for format notes and the manual TV checklist.
