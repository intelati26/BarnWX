# BarnWX: ideas

Scope: the station and its climate, from the past up to now. Forecasts stay out.

## Built
- **Release 1**: stored 24-hour graphs for every sensor at start-up, one shared time cursor, light and dark.
- **Release 1.5**: a card for each calendar day, with that day's graphs one tap away.
- **Safe data**: one signing key, updates that keep stored readings, backup and import (readings and settings, no keys).
- **One-screen front** with small graphs, and a **month calendar** with summary.
- **Desktop version**: the same screens in a window.
- **Records**: station records, counted days and streaks, dry and wet spells.
- **Live readings**: both versions fetch what is new every 5 minutes while open, and older readings back to a month or to the start of the record.
- **Widget**: temperature, feels like and today's rain, with a background update.
- **Missed lows and highs**: marked where a gap in the readings may hide the real one.
- **Theme**: follow phone, light gray, dark, OLED black.

## Next
- **History**: compare days and the same day across years; month and season views.

## Nearby stations and map (chosen next idea)
- Weather Underground personal stations around yours: current readings on a map, and a few picked neighbors as extra lines on the 24-hour graphs.
- Needs your own API key (free for people whose station uploads to Weather Underground); it goes in app settings, never in the repo or APK.
- The search for neighbors sends only a location rounded to 0.1 degree. Station positions stay on the phone, and the map stays one tap away so start-up is not slowed.
- Fetch politely: cache results, refresh only when the map is open, stay far under the daily call limit.
- Neighbors' sensors vary in siting and quality: show the distance and flag outliers.

## Choose home (for people without an Ambient station)
On first start, pick where "home" comes from. Panels and cards show only the sensors that source has.

| You have | Home can be | Key |
|---|---|---|
| Ambient station | your station, every sensor | Ambient |
| Another station that uploads to Weather Underground | your station, or one nearby | your Weather Underground key |
| No station | a nearby airport or public weather station (IEM, api.weather.gov) | none |

- A Weather Underground key only goes to station owners, so the no-station path cannot depend on it.
- Public stations usually report hourly or so, not every 5 minutes, and have no indoor, air quality or lightning sensors.
- Picking by location sends only a position rounded to 0.1 degree, or let the user type a station code.

## Later
- Degree days, wind rose, monthly normals and a climograph (from StationComparisonScripts).
- Desktop: hover to read the graphs, scroll bars, an installable package.
- Vapor pressure or mixing ratio beside humidity.
- A rolling 24-hour change card, ranked against the stored record.
- Dusk and overnight temperature, humidity and dew point.
- A nearby airport as a second line (`tools/iem_fetch.py` already stores its METARs).

## Open questions
- Speed and scrolling are measured on an emulator only; try a real phone and a baseline profile.
- Room against plain SQLite.
- Compose 1.13 needs compile SDK 37.1.
