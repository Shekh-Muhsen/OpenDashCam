# Architecture

## Layers

```
ui/ (Compose)  ->  MainViewModel  ->  RecordingService (foreground, owns the trip)
floating/, notification, voice --+      |- GlEngine      camera and/or screen -> overlay -> encoder and preview
                                        |- FrameGate     drops frames before the encoder (1x-10x)
                                        |- ClipEncoder   crash-safe fragmented MP4, one file per part of a trip
data/  Room, settings, clip files       |- Overlay, MapImage   text and map
nav/   RouteEngine, PlaceSearch: replaceable interfaces      vlog/  export, recap, upload      core/  tested rules
```

Closing the app's screens cannot stop a recording: they only show state and send commands. A pause, speed change or
loop limit starts a new clip between two frames. Clips are joined on export, without re-encoding when possible.

## Android limitations

| Limitation | Versions | What the app does |
|---|---|---|
| Camera and microphone cannot normally start from the background | 11+ | Start while visible; otherwise show a one-tap Start or Resume notification |
| A camera or screen-capture service cannot start from the boot broadcast | 15+ | One-tap Start notification |
| Every screen capture needs a new consent, and it cannot be saved | 14+ enforced | Ask once per trip; pausing keeps the same session |
| Locking the phone can end screen capture | 15+ on many phones | Save the clip, notify, and continue with the camera only |
| The user can end capture from the status bar chip | 15+ | Same as above |
| Another app can take the camera at any time | all | Save the clip, notify, then resume |
| Only one app can normally use PiP | all | Never use our PiP in Google Maps mode |
| Another app's PiP cannot be forced, detected or positioned | all | Guide the user, then offer Layout B |
| DRM-protected windows are black in screen capture | all | Cannot be changed; explained to the user |
| Background sounds need a suitable foreground service | 17+ | Play sounds from the recording service |
| Force stop, and some makers' battery savers, kill any app | all | Short clips and a battery settings guide |
| Dual camera, HEVC, AV1 and slow motion depend on hardware | all | Check at run time; hide or fall back |

Minimum version is Android 12 (API 31) for the first releases. Newer features are checked at run time.
Android 8 to 11 may be added later; on an Android 8 emulator the floating camera picture was black.

## Offline routing comparison

| | BRouter | GraphHopper | Valhalla |
|---|---|---|---|
| License | MIT | Apache-2.0 | MIT |
| Runs on Android | Yes, pure Java, ships its own Android app | Offline Android use was dropped, per the Kurviger project | Yes, native library through valhalla-mobile (MIT) |
| Turn hints | Yes (`VoiceHint`); we write the English and Bangla text | Yes | Yes, with its own text |
| Car / motorcycle | Car and moped profiles included; motorcycle needs a custom profile | Yes | Yes |
| Bangladesh data | 4 ready-made tiles, about 136 MB | Must be built by us | Must be built by us |

**Used: BRouter.** It is pure Java, so it suits every processor type, and data exists for
Bangladesh today. Bangla phrases are ours to write in either case.

The `brouter` folder holds the BRouter source. Tiles come from brouter.de by default; the address is a setting.
Data licence: OpenStreetMap, ODbL, shown as "© OpenStreetMap contributors".
