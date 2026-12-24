# OpenDashCam

An open source dash cam and travel vlog app for Android 12 and newer. No ads, no account, no tracking, no locked features.

- Speed, map, route, date and time inside the video
- 1x to 10x recording, 100 to 600 MB per hour of driving
- Pause and resume from the app, floating window, notification, headset or voice
- Offline search and routing for Bangladesh, with English and Bangla directions
- Google Maps mode: records your screen with Maps and the camera together
- Loop recording, clip lock, impact detection, recaps, and export in 16:9, 9:16 or WhatsApp size

> **Test version.** See the [test checklist and known gaps](docs/TESTING.md). Do not rely on it as your only camera.

## Install

Open [the latest release](https://github.com/Shekh-Muhsen/OpenDashCam/releases/latest) and download the APK.
Test builds: **Actions > Build APK > newest green run > OpenDashCam-APK**.

## Updates

From version 0.1.2, the release app can update itself: **Settings > App updates > Allow updates**. It checks GitHub once a
day, and the file must match GitHub's checksum and the app's own signing key. Test builds do not update themselves.

## Make a release

Push a tag such as `v0.1.0`. GitHub builds, signs and publishes the APK, AAB and SHA-256 checksums.

## Documents

[Architecture and Android limits](docs/ARCHITECTURE.md) · [Signing keys](docs/SIGNING.md) · [Privacy](PRIVACY.md) ·
[Contributing](CONTRIBUTING.md) · [Changelog](CHANGELOG.md)

## Routing data

Run **Actions > Copy routing data** to keep your own copy of the Bangladesh data, then enter its address in Settings.

## Safety

Set up the app while parked. A passenger should use the phone during road tests.

## Credits and license

[GPL-3.0](LICENSE). Map data © OpenStreetMap contributors (ODbL). Tiles by OpenFreeMap. Routing by BRouter (MIT).
Place names by GeoNames (CC BY 4.0). Voice commands by Vosk (Apache-2.0).
Google Maps and YouTube are trademarks of Google LLC. This project is not affiliated with Google.
