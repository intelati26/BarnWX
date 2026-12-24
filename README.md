# BarnWX

A native Android app for an Ambient Weather station: stored readings first, never wait on the network. Kotlin, Jetpack Compose, plain SQLite.
It covers the past up to now, not forecasts. Plans are in `IDEAS.md`. Times are shown in the phone's time zone.

- **Now**: one screen with the temperature, its 24-hour line and a small graph per sensor; tap one for the full graph.
- **Graphs**: every sensor's 24-hour panel. Tap or drag across any panel to read every panel at that time.
- **Days**: a month calendar (high and low, temperature line, hourly rain, strikes, month summary), a summary per month, or a list of day cards; tap a day for its panels.
- There is no live update yet: the data ends where the packaged database ends, and the tile says how old it is.

- **Settings**: theme (follow phone, light gray, dark, OLED black), and backup: share, save or import every reading and setting as an `.xz` file (7-Zip opens it).
- Updates keep stored readings and only add what is new.

## Build

1. `python3 tools/prep_db.py SOURCE.db` (SQLite, table `obs(dateutc, record)` holding the raw Ambient JSON) builds `app/src/main/assets/seed.db` (ignored by git). It copies only sensor readings, never the record's passkey, device id or location.
2. `./gradlew assembleDebug assembleRelease` (Gradle 9.8.2, AGP 9.4.1). The release build is optimized; it is about twice as fast to open.

Signing: an update installs over the app only if it is signed with the same key. Put yours in `~/.barnwx/signing.properties` (or point `BARNWX_SIGNING` at it) with `storeFile`, `keyAlias`, `storePassword` and `keyPassword`, and keep a copy somewhere else. Without it the computer's debug key is used.

The packaged database only seeds the app: a newer build adds readings it lacks and keeps the rest. A column added to `FIELDS` in `prep_db.py` also needs a line in `Field` in `Db.kt`, with the same scale.

## Good to know

- Calendar days are cut when the database is built, in the computer's time zone (or `TZ`). Build it in the same zone as the phone.

- Feels-like is the NWS wind chill (50 F or below, 3 mph or more) or heat index (80 F or above), using the mean wind of the last 10 minutes. It still steps by a few degrees when that wind crosses 3 mph, because the NWS formula starts there.
- If your station's pressure offset was wrong for a while, set `PRESSURE_FROM` (environment or `tools/local.cfg`) to leave the earlier readings out.
- Timings go to logcat, tag `BENCH`; `--ez bench true` also scrolls the day cards and logs frame times.

## License

Copyright (C) 2026 Intelati26. GNU General Public License, version 3 or later; see `LICENSE`. No warranty.
