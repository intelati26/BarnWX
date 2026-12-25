# BarnWX

An Android app, with a desktop version, for an Ambient Weather station: stored readings first, never wait on the network. Kotlin, Jetpack Compose, plain SQLite.
It covers the past up to now, not forecasts. Plans are in `IDEAS.md`. Times are shown in the device's time zone.

- **Now**: one screen with the temperature, its 24-hour line and a small graph per sensor; tap one for the full graph.
- **Graphs**: every sensor's 24-hour panel. Tap or drag across any panel to read every panel at that time.
- **Any mix of sensors**: BarnWX stores every reading in [Ambient's device data list](https://github.com/ambient-weather/api-docs/blob/master/docs/device-data.md), 169 in all, and shows the ones your station sends. That includes up to 10 extra thermometers and 10 soil channels, leaf wetness, leak detectors, relays and air quality. Name the numbered ones in Settings. The calendar and records need an outdoor thermometer.
- **Nothing dropped in silence**: readings without a graph are listed under Other readings. A value that cannot be used (unknown, not a number, or a sensor error) is shown as an error on the front screen for a day and listed in Settings.
- **Days**: a month calendar (high and low, temperature line, hourly rain, strikes, month summary), a summary per month, a list of day cards, or **Records**: station records, days past a temperature you choose and the longest runs of them, dry and wet spells, and this date in each year. Tap a day for its panels.
- **Above and below average**: each day against the 1991-2020 average high and low of the nearest U.S. station with a long record, in the calendar, months, day cards and Records. NOAA's averages for 2,272 stations are in the app, so the nearest is found on your device and your location is not sent anywhere. Settings can pick another station.
- **Live readings**: add your two Ambient keys in Settings, on each device. While the app is open it looks for new readings every 5 minutes and first fills in everything since the last stored one (the previous week, on an empty start). The phone and the desktop use the same code, so they end up with the same data.
- **Older readings**: at the bottom of Days, Calendar: download back to the month on screen, or the full history (about 1.3 seconds a day of readings). Complete days are skipped, so it can be stopped and started again. Ambient answers an outage and the time before the station existed the same way, so after 7 empty days the app checks one day in every 14 for another year before it calls that the start.
- **Widget** (phone): temperature, feels like, today's rain and the time of the reading. While one is on the home screen, a background job fetches new readings about every 15 minutes, the shortest Android allows.
- **Settings**: theme (follow the device, light gray, dark, OLED black), and backup: share, save or import every reading and setting as an `.xz` file (7-Zip opens it).
- Updates keep stored readings and only add what is new.

## Download

[Releases](https://github.com/intelati26/BarnWX/releases): an APK for Android 8 or newer, a Windows installer or zip, a Linux AppImage or zip. BarnWX starts empty: add your Ambient keys in Settings, or import a backup.

## Build

1. `python3 tools/prep_db.py SOURCE.db` (SQLite, table `obs(dateutc, record)` holding the raw Ambient JSON) builds `app/src/main/assets/seed.db` (ignored by git). It copies only sensor readings, never the record's passkey, device id or location.
2. `./gradlew assembleDebug assembleRelease` (Gradle 9.8.2, AGP 9.4.1). The release build is optimized; it is about twice as fast to open.

### Desktop

`./gradlew :desktop:run` opens the same app in a window (Escape goes back). It keeps its own database in `~/.local/share/barnwx/` (`BARNWX_HOME` changes that), seeded from the same `seed.db`; after `prep_db.py` runs again, the next start adds what is new. With no `seed.db` it starts empty and can import a backup from the phone. On the desktop the keys can also come from the environment: `AMBIENT_API_KEY` and `AMBIENT_APP_KEY`. `BARNWX_SEED` points at another seed, `BARNWX_BENCH=1` prints timings.

### Downloads for other people

- **Phone**: `./gradlew :app:assembleRelease -Ppublic` builds a signed APK without `seed.db`. Never share a build made without `-Ppublic`: it holds your station's readings.
- **Release**: raise `versionCode` and `versionName` in `app/build.gradle.kts`, push, and run the `BarnWX / release` workflow on GitHub with that version. It builds the APK, a Windows installer and zip, and a Linux AppImage and zip, and publishes them as a pre-release. The desktop ones bring their own Java and start empty. The Windows files are not signed, so Windows warns before the first run.
- **Alpha**: every push to `main` replaces the downloads on the rolling `alpha` pre-release (`alpha.yml`). On a phone the alpha is a separate app, "BarnWX alpha", beside the released one.
- **Before pushing**: run `python3 tools/check_private.py --install` once per clone. Every push is then checked for private details (position, station, keys, places) and stopped if it holds any.
- The workflows sign the APK with the repository secrets `RELEASE_KEYSTORE_B64` (the key file in base64) and `RELEASE_KEYSTORE_PASSWORD`.

The code is in three parts: `shared/` (screens, daily maths, storage; no Android), `app/` and `desktop/` (each supplies its database, file windows and back key in `Platform.kt`).

Signing: an update installs over the app only if it is signed with the same key. Put yours in `~/.barnwx/signing.properties` (or point `BARNWX_SIGNING` at it) with `storeFile`, `keyAlias`, `storePassword` and `keyPassword`, and keep a copy somewhere else. Without it the computer's debug key is used.

Keys are kept in the app's own database, unencrypted, readable only by the app (on a computer, by your user). They are sent only to Ambient and never go into a backup.

The packaged database only seeds the app: a newer build adds readings it lacks and keeps the rest. A column added to `FIELDS` in `prep_db.py` also needs a line in `Fields.kt`, with the same Ambient name and scale; the cleaning rules in `convert()` are repeated in `Live.kt`.

## Good to know

- `≤` before a low or `≥` before a high: an hour or more of readings is missing, and a reading beside the gap is close enough that the real low or high may be inside it. How close depends on the length of the gap (`STRAY` in `Daily.kt`), measured by cutting gaps into about 600 complete days of one station. Such a day cannot be the warmest low or the coolest high, and counts in Records only where the missing part cannot change the answer.

- A day counts as above or below average when the middle of its high and low is half a degree or more from the average one. Days that may be missing their real high or low are left out. `tools/normals.py` makes `shared/resources/normals.xz` from NOAA's files.
- Calendar days are cut when the database is built, in the computer's time zone (or `TZ`). Build it in the same zone as the phone.

- Feels-like is the NWS wind chill (50 F or below, 3 mph or more) or heat index (80 F or above), using the mean wind of the last 10 minutes. It still steps by a few degrees when that wind crosses 3 mph, because the NWS formula starts there.
- If your station's pressure offset was wrong for a while, set `PRESSURE_FROM` (environment or `tools/local.cfg`) to leave the earlier readings out. This applies to the packaged database only, not to readings the app downloads itself.
- Timings go to logcat, tag `BENCH`; `--ez bench true` also scrolls the day cards and logs frame times.

## License

Copyright (C) 2026 Intelati26. GNU General Public License, version 3 or later; see `LICENSE`. No warranty.
