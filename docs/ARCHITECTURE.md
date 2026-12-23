# Architecture

## Layers

```
Compose UI (MVVM)  ->  ViewModels  ->  TripController  ->  RecordingService (foreground)
                                            |                 |- CameraEngine   CameraX -> GL overlay -> encoder
Floating window / notification / voice -----+                 |- ScreenEngine   MediaProjection -> encoder
                                                              |- FrameSkipper   drops frames before the encoder (1x-10x)
                                                              |- ClipWriter     short clips, joined on export
Room (trips, clips, events)  DataStore (settings)             |- OverlayRenderer  speed, time, map
MapSource / SearchSource / RouteEngine: replaceable interfaces
```

The service owns the camera, encoder and trip state. Screens and the floating window only show state and send commands,
so closing them cannot stop a recording.

## File tree

Packages marked with a phase number do not exist yet.

```
.github/workflows/    build.yml, release.yml
scripts/              create-keys.ps1
docs/                 ARCHITECTURE.md, SIGNING.md, TESTING.md   (9: landing page)
app/src/main/java/io/github/shekhmuhsen/opendashcam/
  MainActivity, LabService, ScreenRecorder, FloatingWindow, CameraHub, ...   Phase 0 test app
  recording/ trip/ data/ ui/        1-2
  overlay/ location/ map/           3
  floating/ mapsmode/               4
  search/ routing/ voice/           5
  autostart/ impact/ photo/         6
  vlog/ export/ youtube/            7
  sport/                            8
```

## Android limitations

| Limitation | Versions | What the app does |
|---|---|---|
| Camera and microphone cannot normally start from the background | 11+ | Start while visible; otherwise show a one-tap Start or Resume notification |
| A camera or screen-capture service cannot start from the boot broadcast | 15+ | One-tap Start notification |
| Every screen capture needs a new consent, and it cannot be saved | 14+ enforced | Ask once per trip; pausing keeps the same session |
| Locking the phone can end screen capture | 15+ on many phones | Save the clip and notify. The final app continues camera-only |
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

**Recommendation: BRouter.** It is pure Java, so it suits every processor type, and data exists for
Bangladesh today. Bangla phrases are ours to write in either case.

Still to check before Phase 5: how BRouter resolves as a Gradle dependency, route speed on a phone, and Bangla support in
Valhalla. Released builds will use our own copy of the tiles, not brouter.de.
Data licence: OpenStreetMap, ODbL, shown as "© OpenStreetMap contributors".
