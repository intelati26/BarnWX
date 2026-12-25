# BarnWX

An Android app, with a desktop version, for an Ambient Weather station: stored readings first, never wait on the network. Kotlin, Jetpack Compose, plain SQLite.
It covers the past up to now, not forecasts. Plans are in `IDEAS.md`. Times are shown in the device's time zone.

- **Now**: one screen with the temperature, its 24-hour line and a small graph per sensor; tap one for the full graph. Cards take a color and a word when something stands out (Freezing, Windy, Raining, Close lightning). Refresh asks for the station's newest reading between the 5-minute ones.
- **Graphs**: every sensor's 24-hour panel. Tap or drag across any panel, or point at it with a mouse, to read every panel at that time.
- **Degree days**: a card each for heating, cooling and growing degree days, today and over the last 30 days. Tap one for the week, month and year next to the same dates a year earlier, and next to the 1991-2020 average once a nearby station is downloaded in Explore. They are on the day cards and in the month summary too.
- **Sunshine**: solar radiation beside what a cloudless sky would give, and each day and month as a percent of it. BarnWX learns your sensor's cloudless sky from its own clear days (at least five), so shade and a dusty sensor are allowed for.
- **Any mix of sensors**: BarnWX stores every reading in [Ambient's device data list](https://github.com/ambient-weather/api-docs/blob/master/docs/device-data.md), 169 in all, and shows the ones your station sends. That includes up to 10 extra thermometers and 10 soil channels, leaf wetness, leak detectors, relays and air quality. Name the numbered ones in Settings. The calendar and records need an outdoor thermometer.
- **New sensors stand out**: readings without a graph are listed under Other readings. A sensor BarnWX has never seen, or a value it cannot read, is shown on the front screen for a day and listed in Settings. Known sensor faults (a 999.9 from an air quality sensor, an impossible lightning time) are left out quietly.
- **Days**: a month calendar (high and low, temperature line, hourly rain, strikes, month summary), a summary per month, a list of day cards, or **Records**: station records, days past a temperature you choose and the longest runs of them, dry and wet spells, and this date in each year. Tap a day for its panels.
- **Above and below average**: each day against the 1991-2020 average high and low of the nearest U.S. station with a long record, in the calendar, months, day cards and Records. NOAA's averages for 2,272 stations are in the app, so the nearest is found on your device and your location is not sent anywhere. Settings can pick another station.
- **Explore**: twelve kinds of graph over long records, in four sets (Years, Usual, Limits, Yours): one date in every year with its rank, five highest and lowest and the month so far; the usual temperatures, rain and snow of each month; how often each temperature and humidity come together; every year as one number, this year so far against all others, the usual range and records of each day, how likely a day is to pass a limit, first and last freeze (or any limit), longest streaks, how often each temperature comes up, your station against the ones around it, and a wind rose; Graphs has the rose for the past 24 hours, and each day's page its own. They work on your own station and on the five nearest long-term U.S. stations (or any other chosen in Settings), many of which go back a century. You download each station's record when you want it, about 1 MB, from ACIS, the Regional Climate Centers' service. ACIS is told which station, not where you are. A record is kept in a file beside the database, topped up at most once a day when you look at it, and not put in backups, as it can be fetched again.
- **Compare with the area** (off until you turn it on in Settings): your temperature and dew point against NOAA's URMA, an hourly estimate for the 1.6-mile square around you, with graphs by month, by hour of the day and by temperature. The Area page under Days draws both together over 2, 7 or 30 days with the difference below: every reading, a 3-hour average, 6-hour averages with your wind, and each day's ends. URMA is about 7 hours late; until then the newest hours come from RTMA, the same estimate made sooner, drawn dashed and never stored. The hours are read from NOAA's files on Amazon, about 45 MB for a year, with dynamical.org as the backup. It starts with 30 days; older hours, as far back as your readings (URMA begins in May 2017), are fetched when you ask, in the background on Android. It can be stopped and carries on from there. It shows whether your spot runs colder on calm nights, or whether a sensor may be badly placed. NOAA's files are asked for a row of squares 400 miles long that your station is somewhere in; only the backup, [dynamical.org](https://dynamical.org), is given the number of your square. Your exact position, name and keys are not sent. U.S. lower 48 only. URMA and RTMA data: NOAA NWS NCEP; from the backup, processed by dynamical.org, CC BY 4.0.
- **Years**: every stored year as a graph of daily lows and highs over the average range, rain added up through the year, and seasons in numbers. Tap a day to open it.
- **Humid for the date**: the dew point against the usual range for the day (NOAA normals, 1991-2020), kept apart from the word for how it feels: Muggy from a 60 degree dew point and Oppressive from 75, when it is 70 or warmer.
- **Today** (off until you open it): National Weather Service cold and heat alerts for your zone, radar rain within 60 miles with a ring for the nearest lightning your detector heard, and today's HeatRisk. The first lines are the National Weather Service forecast: today's high and tonight's low, from the evening on tonight's low and tomorrow's high, and the chance of rain or snow by its kind (Snow 40% tonight; on the widget a drop, a snowflake, both or a storm cloud, with freezing rain, sleet and wintry mix spelled out), and the chance of lightning when it is over 10%, called TSTM (thunderstorm) from 40% on. Once your station has read higher than the forecast high, its own is shown. Radar and HeatRisk come as national files and are cut down on the device. For the alerts and forecast, your location rounded to 0.1 degree (about 7 miles) is sent once to weather.gov to find the zone, and once to find the forecast square (about 1.6 miles across); after that only those are. You can change the zone in Settings.
- **Live readings**: add your two Ambient keys in Settings, on each device. While the app is open it looks for new readings every 5 minutes and first fills in everything since the last stored one (the previous week, on an empty start). The phone and the desktop use the same code, so they end up with the same data.
- **Older readings**: at the bottom of Days, Calendar: download back to the month on screen, or the full history (about 1.3 seconds a day of readings). Complete days are skipped, so it can be stopped and started again. Ambient answers an outage and the time before the station existed the same way, so after 7 empty days the app checks one day in every 14 for another year before it calls that the start. On Android it goes on when you leave the app, with a notification that shows how far it is and can stop it. A lost connection is waited out for up to about 9 minutes.
- **Widget** (phone): temperature, feels like, today's rain and the time of the reading; with Today on, also the high, low and chance of rain or snow, fetched at most once an hour. While one is on the home screen, a background job fetches new readings about every 15 minutes, the shortest Android allows.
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
- **Test APK**: `test-apk.yml` builds the phone app without the signing secrets, as a separate app, "BarnWX test". The APK is under the run on the Actions page, not in Releases. Each run signs with a new throwaway key, so export a backup and uninstall the old test app before installing a newer one.
- **Before pushing**: run `python3 tools/check_private.py --install` once per clone. Every push is then checked for private details (position, station, keys, places) and stopped if it holds any.
- The workflows sign the APK with the repository secrets `RELEASE_KEYSTORE_B64` (the key file in base64) and `RELEASE_KEYSTORE_PASSWORD`.

The code is in three parts: `shared/` (screens, daily maths, storage; no Android), `app/` and `desktop/` (each supplies its database, file windows and back key in `Platform.kt`).

Signing: an update installs over the app only if it is signed with the same key. Put yours in `~/.barnwx/signing.properties` (or point `BARNWX_SIGNING` at it) with `storeFile`, `keyAlias`, `storePassword` and `keyPassword`, and keep a copy somewhere else. Without it the computer's debug key is used.

Keys are kept in the app's own database, unencrypted, readable only by the app (on a computer, by your user). They are sent only to Ambient and never go into a backup.

The packaged database only seeds the app: a newer build adds readings it lacks and keeps the rest. A column added to `FIELDS` in `prep_db.py` also needs a line in `Fields.kt`, with the same Ambient name and scale; the cleaning rules in `convert()` are repeated in `Live.kt`.

## Good to know

- `≤` before a low or `≥` before a high: an hour or more of readings is missing, and a reading beside the gap is close enough that the real low or high may be inside it. How close depends on the length of the gap (`STRAY` in `Daily.kt`), measured by cutting gaps into about 600 complete days of one station. Such a day cannot be the warmest low or the coolest high, and counts in Records only where the missing part cannot change the answer.

- A day counts as above or below average when the middle of its high and low is more than 3 degrees from the average one. Settings and the Years page can change that to 1 to 5 degrees. Days that may be missing their real high or low are left out. `tools/normals.py` makes `shared/resources/normals.xz` from NOAA's files.
- Indoor readings are shown apart from the weather, under Indoors. The numbered temperature sensors and a CO₂ meter count as outdoors until Settings, under Sensors, says otherwise. Either way they are not in the records, which use only the main outdoor sensor.
- Calm in the wind rose is 2.3 mph (2 knots) or less, the rule of the airport stations (ASOS); those readings count in the average speed but in no direction.
- Rain and strikes come from counters that restart at midnight. After an outage past midnight, all of the new day's count goes to the new day; what fell during the outage on the day before is not known.
- Calendar days are cut when the database is built, in the computer's time zone (or `TZ`). Build it in the same zone as the phone.

- Feels-like is the NWS wind chill (50 F or below, 3 mph or more) or heat index (80 F or above), using the mean wind of the last 10 minutes. It still steps by a few degrees when that wind crosses 3 mph, because the NWS formula starts there.
- The cloudless sky is Haurwitz's formula (1945) times a correction by sun height and time of year, taken from the clear days. The sun's height is worked out for the long-record station in use, not for your own position. A 100% day is as sunny as your usual clear day.
- If your station's pressure offset was wrong for a while, set `PRESSURE_FROM` (environment or `tools/local.cfg`) to leave the earlier readings out. This applies to the packaged database only, not to readings the app downloads itself.
- Timings go to logcat, tag `BENCH`; `--ez bench true` also scrolls the day cards and logs frame times.

## License

Copyright (C) 2026 Intelati26. GNU General Public License, version 3 or later; see `LICENSE`. No warranty.
