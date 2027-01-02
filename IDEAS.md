# BarnWX: ideas

Scope: the station and its climate, from the past up to now. Forecasts stay out, with two exceptions: the National Weather Service lines for today and tonight (tomorrow's high from the evening on), and the dotted guess up to now on the Area page.

## Built
- **Release 1**: stored 24-hour graphs for every sensor at start-up, one shared time cursor, light and dark.
- **Release 1.5**: a card for each calendar day, with that day's graphs one tap away.
- **Safe data**: one signing key, on GitHub too, so that a newer alpha or test APK installs over the older one; updates from inside the app that keep stored readings, backup and import (readings and settings, no keys).
- **One-screen front** with small graphs, and a **month calendar** with summary.
- **Desktop version**: the same screens in a window.
- **Records**: station records, counted days and streaks, dry and wet spells.
- **Live readings**: both versions fetch what is new every 5 minutes while open, and older readings back to a month or to the start of the record.
- **Widget**: temperature, feels like, today's rain and the NWS high, low and chance of rain or snow, with a background update.
- **Missed lows and highs**: marked where a gap in the readings may hide the real one.
- **Theme**: follow phone, light gray, dark, OLED black.
- **Units**: °F or °C, inches or mm, four for wind, miles or km, hPa or inHg, and a 12 or 24-hour clock, on every page, graph and the widget. Readings stay as Ambient sends them, and scales get marks that are round in the unit shown. The station check picture stays in °F and mph, like plotter.py.
- **Any Ambient sensor**: every field in Ambient's list is stored; a value that cannot be used is shown as an error.
- **Above and below average**: each day against the 1991-2020 average at the nearest long-term station.
- **Downloads**: a rolling alpha on GitHub (APK, Windows, Linux), and a release workflow for numbered versions. Neither goes out unless the tests pass.
- **Years**: a graph per year over the average range, rain through the year, seasons in numbers.
- **Compare with the area**: the station against NOAA's URMA, for anyone in the lower 48, off until turned on. Temperature and dew point, older hours on request, monthly averages. The Area page follows plotter.py of StationComparisonScripts, with RTMA for the hours URMA does not have yet, and a guess from HRRR for the last hour or two. The hours come straight from NOAA's files on Amazon (Noaa.kt): not compressed, so about 5 KB an hour is read, always from the same place in each file; dynamical.org is the backup.
- **Desktop comfort**: point at any graph to read them all at that time, scroll bars.
- **24-hour change**: a graph against the same time a day earlier, and how many stored days had a change that big.
- **Dusk and overnight** on the day cards, timed by the station's own light sensor.
- **Conditions in color** on the front page, always with a word (Freezing, Windy, Raining, Close lightning).
- **Refresh button**: the station's newest reading, between the 5-minute ones. It is shown but not stored.
- **Backup reminder** when the last one is more than 30 days old.
- **Dew point normals**: how humid it is for the date, from NOAA's 1991-2020 normals (410 stations), beside the word for how it feels.
- **Background download** on Android: a foreground service keeps the history download alive, with progress and Stop in a notification.
- **Today**: NWS cold and heat alerts for the zone, MRMS radar rain within 60 miles, the nearest lightning from the station's detector, and the NWS HeatRisk level, tinted by the graver of alert and HeatRisk. Off until opened. The zone is found once from a position rounded to 0.1 degree; no regional limits are kept in the app, because each NWS office sets its own.
- **Degree days**: heating, cooling and growing as front cards with a page each, on the day cards and in the month summary.
- **The rest of StationComparisonScripts**: this date in every year, climate by month, temperature against humidity, sunshine against a clear sky, a fuller month summary, and the area difference by hour and by temperature. Left out: daily highs and lows against the airport (tried on 350 days: within 0.4°F of what the afternoons and nights already say), the predicted low of hyperlocal and the forecast collection.
- **Station check**: the days on the Area page as a picture, in the manner of plotter.py.
- **Graphs of any length**, from any date and time to any other, with scales that fit the readings.
- **Widget graph**: the last 24 hours behind the numbers, or as a graph when it is made taller.
- **Indoor and outdoor** readings kept apart; each numbered sensor can be placed.
- **Rain gauge**: dates it did not work count as unknown rain, and a warning when it may be clogged. Radar rain from URMA fills in for the drought figures.
- **Drought**: the Drought Monitor's history, map, change and discussion, six weeks of rain and heat against past years, and vapor pressure among the graphs.
- **Nearby stations**: Weather Underground's personal stations around yours on a map and in a list, the odd ones marked, and up to three beside your own on a graph.
- **Newest airport reports from the Aviation Weather Center**, for an airport as home and beside your station, where every report is drawn and not only the hourly one. IEM steps in when it has none, and has the history and the comparison over weeks. Compared on 2026-12-31 at eight airports: the same 96 hourly reports of four days at each.
- **Wind and pressure of a large airport every five minutes**, beside your station's, for the last four days; older times stay hourly. From IEM, which had 280 of the 288 reports of a day where the Weather Service had 82; asked only while those graphs are shown, and about 12 KB a day.
- **An airport as home**, for people without a station: hourly reports, chosen by state or airport code, so no location is asked for. Every page works on them. One database holds one station: an airport can only be chosen while nothing is stored, and backups of another station are refused.
- **IEM's Autoplot**: of its 263 charts, 116 can be filled by a home station or a long daily record. All 116 were compared with the app. About 45 were here already in some form; 24 more are now, several as one chart with a choice of reading: 14, 15, 19, 31, 35, 42, 63, 67, 85, 104, 105, 115, 126, 132, 138, 139, 142, 146, 147, 153, 157, 173, 213 and 215, besides the first five (154, 169, 79, 20 and 93). Left out: those that repeat these for another span or value, those that need snow depth, cloud reports or crops, and a few that say little (the day of the month that is coldest, one month against another).
- **Any long-term station**: Explore takes stations from a search over all 2,272, besides the nearest five.
- **Sun and moon**: sunrise, sunset, daylight and the moon on the front page, on each day and in the calendar (the moon beside each date, nights shaded), worked out in the app for the long-term station nearest you; checked against the US Naval Observatory.
- **Heat stress**: the wet bulb globe temperature, from stations that send it or worked out from the station's other sensors (Liljegren 2008) for every stored reading, with the rest it calls for by the ranges of the National Weather Service in Tulsa.
- **Your own alerts**: for any sensor, at a limit, a rise, a fall, a change either way within some hours, or a difference from the same time the day before; also a low battery and a silent station. Each is told once, until it has been over for an hour. With the app closed the phone looks about every 15 minutes.
- **History of those alerts**, to filter and sort: replayed over all stored readings, so it needs no log and reaches back to the first one.
- **Rise and fall** for every sensor, with an alert from the change shown.
- **Highs**: the low, high and average of every sensor by day, week, month and year, with when.
- **Your own front page**: cards in any order and size, or hidden, and a card of your own for any reading the station sends, found by name in the list the alerts use. Warnings always show.
- **Picked graphs**: any graphs together under one time marker, and the station beside an airport and nearby stations.
- **Yours beside others**: the same comparison as a front card, with each place's last report against the reading of its own time.
- **How you compare with nearby stations**: the same over weeks for the stations picked under Nearby, after pair_matrix.py: hourly averages, as Weather Underground keeps, one request for a month of a station, and each station against the middle of the others. Left out of that script: each one's own error (for stations miles apart the weather differs too) and clock offsets.
- **How you compare with the airport**: 30 days, 120 days or a year of its hourly reports, each beside your reading within 5 minutes, after station_compare.py: calm and windy nights, afternoons, by month, through the day, and by how warm it was.
- **What a graph shows, and a picture of it**: a tap on the legend hides a line, and any graph, or all the picked ones, can be shared as a PNG.
- **Taller graphs**: a handle under each, with a scale closer around the readings.
- **Live feed**: readings about once a minute while the app is open, over Ambient's Realtime API. Shown, not stored.
- **Weather in a notification**, with the temperature in the status bar.
- **Published limits on the graphs** (EPA, National Weather Service, Health Canada and others), indoors as well, drawn only where a graph reaches them. Feels like has a graph of its own only from -19 or 90, since on other days it repeats the temperature.
- **Plain CSV**: every reading, or a line for each day, week, month or year, in the units shown.
- **Usability and design**: checked at 100 and 130 % text and in the light theme, by the list in USABILITY.md. The graph comes first with its choices folded into a line, Settings fold into sections, one color means "tap this".
- **Icon**: a barn with a cup anemometer.

## Next
1. **First numbered release.** (An update over an older version keeps its readings and settings: tried on an emulator.) Seen on a real phone (December 2026): alerts come with the app closed, battery use seems normal, the front page can be arranged by hand, scrolling is smooth, sharing and updates from inside the app work, the live feed keeps up while the app is open, the widget stays within 15 minutes, and the newest reading is there about half a second after the app is opened. Still to see there: the station beside a real airport and real nearby stations. It ran on a real Windows computer at about build 1015; what came later (pictures of graphs, CSV) has not been tried there.
2. **The rest of the usability check**: Area, Nearby and Drought at large text, and the date picker in its new colors. Only the main pages were looked at.
3. **Degree days and gaps**: a day without readings adds nothing to the season's sum, so a season with gaps looks milder than it was. Count the missing days and say so, or fill them from the average.

A single station misses nothing known from Ambient's own app (4.6.5, compared by its field names and Ambient's feature pages, not by using it). Left out on purpose: hourly and 10-day forecasts (see Scope); what needs a server or a community (text and email alerts, the feed, cameras, team accounts); more map layers (fires, tropical cyclones, river gauges).

## Heat (sketches, not built)
All three can use the estimated heat stress (WBGT), which reaches back over every stored reading with sun, wind and humidity.

### Heat over the day
WBGT above 80 added up over time, in degree-hours, as a bar a day beside the degree days, and the hours at each step of rest. One moment's WBGT does not tell ten minutes from six hours. Not a safety limit: the rest advice stays with WBGT itself.

### What makes the heat
Temperature across, a second sensor up (humidity, sun or wind), and heat stress as the color, with today's path through the past hours. Two days at the same temperature can differ in color, and it shows why.

### Heat so far
How hard the heat has been, 0 to 4, from the station's own readings. After NWS HeatRisk, which rates a forecast high and low against local thresholds that are not published; so this is a separate score and must not be called HeatRisk.

1. **Day**, by hours at a heat index: 1 = two hours at 90, 2 = two hours at 100, 3 = one hour at 107 or four at 103, 4 = five hours at 107.
2. **Night**, for days at 2 or more: one up when the low stayed at 75 or warmer, one down when it fell below 68.
3. **Run**: the fourth day in a row at 2 or more turns a 3 into a 4.

- Shown as a word and a color with the reason beside it ("4: 7 hours above 103, low 76, day 5"), on the front page in summer and on the day cards; the calendar could be colored by it.
- A second answer beside the number: how much a fan or shade helps, from how much moisture the air can still take (skin near 95 degrees against the dew point). Hot and dry is easier to manage than hot and humid. Never suggest a fan makes extreme heat safe.
- To settle: whether the hours go by heat index, as here, or by WBGT, which counts sun and wind too. The limits above are for the heat index and would have to be set again.
- To settle: level 4 comes up too often in this draft, mostly from the run rule. Try hours at a dew point of 75 or more as the way up to 4 instead.
- The levels are for a healthy person's sense of a day, not health advice, and the app has to say so.
- The next 24 hours belong in simplemodelviewer: the same score from the National Blend's high, low and dew point, corrected by how the station usually differs from it.

## Later
- **More than one station.** With several on an account, one is chosen at the start. What Ambient's API gives: one pair of keys lists up to 100 devices, the live feed sends them all, and history is asked for one device and one day at a time, at most one request a second. Next steps, smaller first:
   - the account's other stations beside yours, on the compare card (no new keys);
   - switching: a database file for each station, as some 60 queries in 15 files take all readings for one station's; theme, units and keys shared; alerts, widget and backups for each.
- **Airport reports: less load on IEM**, after 0.1.0. In this order, each step useful alone:
   1. Keep the reports of the airport beside your station in the database, apart from your readings. Now they are only in memory and fetched again after each start. A stretch is then asked for once, and stays on the graph when IEM is down.
   2. Temperature every five minutes, from the Weather Service (api.weather.gov). Tried on 2026-12-31: it had about a third of a large airport's five-minute reports, with gaps of up to an hour and whole degrees Celsius. Hardly worth it.
   - Small airports have no five-minute reports, and the one tried whole degrees Celsius only (steps of 1.8°F) from every source. For times more than four days back the app asks IEM for one report an hour; with `report_type=4` as well it would get all three, for the graph.
   - Not Synoptic (MesoWest). By its terms, read on 2026-12-31, public data is for internal purposes only without its written consent, and the free access is for members of U.S. colleges. Looking at its [viewer](https://viewer.synopticdata.com/mw) is fine; fetching from it in the app is not.
   - History without IEM: NOAA's GHCNh, but one airport's year is a file of 34 MB, too much for a phone, and about three days behind.
- **Another make of station as home**, after 0.1.0 and by one connection only: Weather Underground, where most makes can upload, with the owner's key. No connection for each brand: BarnWX is to stay simple and fast.
   - What it gives: temperature, humidity, wind, pressure, rain; sun and UV only as the high of each interval. Its documents list no indoor sensors, CO2, PM2.5, soil, lightning or batteries, so Ambient's own connection stays the better one for its owners.
   - Calls: one a day of history, 288 a day for a reading every 5 minutes. The limit is said to be 1,500 a day and 30 a minute (some say 10); that is from users, not from an official page. How far back it goes is not stated.
   - To try it without other hardware: a station that uploads to both, read through Weather Underground and set beside the same readings from Ambient.
   - Only if people ask: Ecowitt's own service, which has the extra sensors and, by StormDesk's notes, 5-minute history for 90 days.
   - Only if someone suggests it, third: services that give no more than the current reading, as Davis does without a paid plan (a 15-minute record, with a key and a secret; 1,000 calls an hour). One general way of saving what arrives, not one for Davis. What is missed stays missing and has to be marked as a gap, and the history starts empty.
   - StormDesk (d4vid87, MIT) takes Tempest, Ecowitt, Ambient, Davis, AcuRite, La Crosse and WeeWX. Most of them send to a computer that is always on, which a phone app is not. Its table of field names and its tests with sample reports (`src-tauri/src/ingest.rs`) are worth a look; anything copied needs its license notice.
- **The phone's own temperature** as a line of its own beside the outdoor one. It is the battery's, warmed by charging, use, pocket and sun, so never part of heat stress.

- **Rain beside other places**: the one thing the comparison with an airport and nearby stations leaves out so far.
- **Hidden lines that stay hidden** after the app is closed, if tapping them away each time gets tiresome.

## Open questions
- Heat stress, estimated: how far is it from the WBGT a station sends? The graph draws both. The wind counts as measured at 2 m, so a high sensor makes it a little low.
- Test APKs of `claude/` branches are signed with the lasting key, so whoever can push a branch can use it. A key of their own would end that, for one uninstall of "BarnWX test".
- Alerts on a computer (Windows, Linux) are not tried yet.
- Room against plain SQLite.
- Compose 1.13 needs compile SDK 37.1.
