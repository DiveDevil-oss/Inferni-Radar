# Inferni Radar

Android app (Kotlin, no libraries) that warns about speed cameras in the UK and Europe. Not on any app store. For users, see README.md.

- `Engine.kt`: all warning logic, no Android in it. `RadarService.kt`: GPS, voice, route. `HudView.kt`: the screen. `MainActivity.kt`: buttons, menu, small floating radar.
- `Countries.kt`: the 27 EU countries, UK and Switzerland: law, units, borders (`tools/build_borders.py`, Natural Earth). Germany, France and Switzerland are always off and must never have a camera list. "Unclear" countries start off, the driver can turn them on. The law table comes from websites and motoring clubs, 28 Dec 2026, not from the laws themselves.
- `Builder.kt`: makes the camera list from OpenStreetMap, on the phone (weekly on Wi-Fi, `Updater.kt`) and on the PC (`python tools/build_cameras.py`, then rebuild the app). One code, one query: `res/raw/cameras_query.txt`. One list per country: `assets/cameras_XX.tsv`; the phone updates the UK and countries visited in 60 days. ODbL: keep the credit in About.
- Camera column 8 is the watched traffic direction, only where OpenStreetMap relations have a "from" point. Unknown means warn both ways.
- `SecurityActivity.kt`: the Security screen. `WatchService.kt`: tracker and open Wi-Fi watch. `Tracker.kt`: its rules, no Android in it. `Nearby.kt`: Bluetooth and Wi-Fi dots on the front screen, only while it shows; the dot angle is made up, never claim direction. A real tracker has not been tried yet.
- `CarStart.kt`: start with the car's Bluetooth. Needs background location, or Android gives no GPS.
- `Limits.kt`: UK road speed limits. `tools/build_limits.py` makes `limits-gb.bin` on the PC (not in the APK or git); `tools/publish_limits.py` puts it on the pre-release `speed-limits`, never "latest". Run both about monthly. Phones fetch it on Wi-Fi (`LimitsData` in `Updater.kt`). Only `mph` values count. Roads with no limit are kept where they run beside a known one, so its limit isn't borrowed. A format change needs a new file name, old apps keep reading theirs. To try a download: debug build with `-PlimitsUrl=http://10.0.2.2:PORT/limits-gb.bin`.
- `Zones.kt`: average speed zones. Zones with holes in the map data are left out on purpose, a wrong length gives a wrong average.
- Requests to outside servers say `InferniRadar/<version>` (`AGENT`), because the route server requires a real app name. Never anything about the driver or phone.
- Build and test: `./gradlew testDebugUnitTest assembleRelease` with JDK 21.
- On an emulator: `tools/simulate.py 38 60 8450` (mph, seconds, start metres).
- Trying app updates: build debug with `-PreleasesUrl=http://10.0.2.2:PORT/latest.json` and an older version number, and serve a pretend release from the PC.
- `keystore.properties` (file, alias, password) and the key it names sign the app. Never in git.
- Changing the warning angles in `Engine.ahead`: check the "roads:" line of RoadsTest. Loose = more warnings for other roads, tight = late on bends.

## Releases
`tools/check_release.py` tests, builds and checks the signature. `tools/release.py` puts it on GitHub, where the app finds it (`AppUpdate.kt`). A release needs one `.apk`, a tag higher than the version in the app, and a higher `versionCode`. Never change the signing key: phones would refuse every later version.

## Limits
- A phone can't sense radar or lasers. It only knows cameras on the list; no live police vans.
- Bends are followed, but without a route the app can't know which way the driver will turn at a junction. With a route it does.
- The average is worked out from GPS, not the police figure.
- Route search uses Android's own place search; routes come from the public OSRM server (start and end are sent to it).
