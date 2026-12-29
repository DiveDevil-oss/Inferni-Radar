# Inferni Radar

Version: 0.5.0

**A free, open-source speed camera warning app for Android. No account, no adverts, no tracking.**

[![Discord](https://img.shields.io/badge/Discord-Join%20Inferni-5865F2?logo=discord&logoColor=white)](https://discord.gg/WW8snzSW68)
[![Website](https://img.shields.io/badge/website-infernicantavit.com-ff6a00)](https://infernicantavit.com)
![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84)
![Licence: MIT](https://img.shields.io/badge/licence-MIT-green)

It speaks up when a speed camera is close or on your route, and works out your average in average speed zones.

| On your route | Camera ahead | Average speed zone | Abroad, in km/h |
|---|---|---|---|
| ![Radar with the route and the next camera](docs/route.png) | ![Orange warning, 250 yards to a camera, limit 30](docs/camera.png) | ![Average of 34 in a 30 zone, stay under 29](docs/zone.png) | ![Warning in Poland in metres and km/h](docs/poland.png) |

## What it does

- Warns by voice and on screen, with the limit and "slow down" when you are over it.
- UK only: shows the limit of the road you are on, where the map has one, and "slow down" on screen when you are over it.
- Average speed zones: your average so far, and the speed to stay under to bring it down.
- Follows the bends of the road. Set a destination and it warns only for cameras on that route.
- Small floating radar on top of your sat nav.
- Changes by itself between miles and kilometres at a border.
- Camera lists are inside the app, so warnings work without internet. They refresh weekly on Wi-Fi.
- Tells you when there is a new version, and installs it after your yes.
- Add your own cameras, and mark mobile van spots.
- Can start by itself when the phone connects to your car's Bluetooth. That needs location set to "Allow all the time".
- Security screen: warns if a Bluetooth tracker seems to be following you, or if you join Wi-Fi with no password. It can miss trackers, and can't detect GPS trackers that use the mobile network.
- Also there: free Wi-Fi near you, shops near you with a search for discount codes, and Find my car. "Shops near me" sends your position, to about 100 metres, to overpass-api.de; a shop you tap is searched on duckduckgo.com.

## Install

1. On your phone, open [the newest release](https://github.com/DiveDevil-oss/Inferni-Radar/releases/latest) and download the `.apk` file.
2. Open it. Android asks you to allow installs from your browser. Allow it, then install.
3. Open the app and allow location ("While using the app") and notifications.

Later versions: **Menu > App update**. The app also looks once a day when you open it. Your saved cameras stay.

Try **Menu > Demo drive** first to see and hear it.

## Please read before you drive

- **It only knows cameras that are on the map.** It can't sense radar or lasers, and it doesn't know about police vans. No warning does not mean no camera.
- Limits come from the map: the camera's, the average zone's, or else the road's (UK). Many roads have none, some may be wrong or old, and temporary or variable limits are not known. The signs on the road are what counts.
- Your average is worked out from GPS. It is not the police figure.
- Set it up before you drive and keep the phone in a holder.
- It has been tested with simulated drives on real roads, and only lightly on a real phone.

### Countries

Some countries ban camera warnings. The app has these defaults:

| | Countries |
|---|---|
| On | UK, Austria, Belgium, Czechia, Denmark, Hungary, Ireland, Netherlands, Poland, Portugal, Romania, Spain, Sweden |
| Off until you turn them on (law unclear) | Bulgaria, Croatia, Cyprus, Estonia, Finland, Greece, Italy, Latvia, Lithuania, Luxembourg, Malta, Slovakia, Slovenia |
| Always off | France, Germany, Switzerland |

**This is not legal advice.** It comes from websites and motoring clubs (December 2026), and they disagree about several countries, including some that are on here. Check the law before you drive abroad.

## Privacy

Your position is worked out and used on the phone. There are no accounts, adverts or statistics. The app talks to these servers, and each of them sees your internet address, like any website does:

| When | Who | What is sent |
|---|---|---|
| You search for a place | Your phone's place search (usually Google) | What you type |
| You set a route, or leave it | [OSRM](https://project-osrm.org) public route server | Start and end of the journey |
| Weekly, or when you tap Update cameras | [Overpass](https://overpass-api.de) (OpenStreetMap) | Which countries' lists you need |
| Once a day, or when you tap App update | GitHub | Nothing about you |
| On Wi-Fi: the first time, then about monthly | GitHub | Nothing about you. It downloads the speed limits for the whole UK (about 15 MB) |
| When you tap Shops near me | overpass-api.de | Your position, to about 100 metres |
| When you tap a shop | duckduckgo.com, in your browser | The shop's name |

## Build it yourself

You need JDK 21 and the Android SDK (platform 36).

```
./gradlew testDebugUnitTest assembleRelease
```

Without a `keystore.properties` the release is unsigned; use `assembleDebug` to try it on your phone. Your own build has a different signature, so it can't update over the official one.

`tools/build_cameras.py` makes new camera lists, `tools/build_limits.py` the UK speed limit file (needs `pip install osmium`), `tools/simulate.py` drives a road on the emulator.

## Credits

- Camera and road data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), under the [ODbL](https://opendatacommons.org/licenses/odbl/). The files `app/src/main/assets/cameras_*.tsv` are made from it and are under the ODbL too, as is the speed limit file (from [Geofabrik](https://download.geofabrik.de)'s UK extract). A camera missing or wrong? Fix it on OpenStreetMap and everyone gets it.
- Borders: [Natural Earth](https://www.naturalearthdata.com), public domain.
- Routes: [OSRM](https://project-osrm.org).
- Font licence: `app/src/main/assets/font-licence.txt`.
- The code is under the [MIT licence](LICENSE). The Inferni name and logo are not part of it.
