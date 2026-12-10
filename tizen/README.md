# NasTV for Samsung Tizen

Browse the Buffalo NAS DLNA media server from the TV remote and play files on the TV itself.
The TV's own player (AVPlay) pulls the video straight from the NAS. No phone, no PC, no transcoding.

## Status
- Tested: the browse/navigation/play logic against a mock UPnP server (folders, back, file list, video filter, subtitle link pick-up).
- NOT tested: on a real Samsung TV, on the Buffalo LS210D, AVPlay codec support, subtitles, install.
- Not signed. A Tizen TV needs a Samsung certificate tied to the TV before it will install.

## Install (try in this order)
1. On the TV: Apps panel, type 12345, switch Developer mode ON, enter the IP of the PC you install from, then restart the TV.
2. On the PC: use Apps2Samsung (github.com/Apps2Samsung/Apps2Samsung) to install NasTV.wgt over the network.
   Alternative: Tizen Studio with a Samsung certificate that includes the TV's DUID, then right click the project and Run As Tizen Web Application.
3. USB install: I could not confirm that current Tizen TVs install .wgt files from a USB stick. Developer Mode over the network is the route that is documented. If a USB option exists on your TV model, copy NasTV.wgt to the stick and look for it under Apps or Source.
4. Smart Monitors: sideloading is unverified. Check that Developer Mode opens on your unit first.

## Use
- Enter the NAS IP. DLNA port defaults to 9000 (a guess for Buffalo's server; change it if connecting fails).
- Leave "Description path" blank to auto-detect. If auto-detect fails, open http://NAS-IP:PORT/ in a PC browser and note the XML description path.
- Remote: Up/Down move, OK opens or plays, Back goes up. While playing: OK = pause/play, Left = back 10 s, Right = forward 30 s, Back/Stop = stop. Playback position is remembered per file.

## Limits
- Browsing uses the NAS's DLNA server, which may hide .mkv or subtitle files (Buffalo's list omits them). If MKVs are missing, the NAS DLNA server is the cause.
- Discovery is manual (IP entry). JavaScript on a TV cannot send the UDP discovery packets.
- Formats are whatever the TV's player supports. Recent Samsung models dropped DTS audio.

## Building the package
This app lives in the `tizen/` folder of the repository. Import or package that folder, not the repository root:
`tizen package -t wgt -s <your-cert-profile> -- tizen`
