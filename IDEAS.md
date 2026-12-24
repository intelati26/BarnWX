# BarnWX: ideas

Scope: the station and its climate, from the past up to now. Forecasts stay out.

## Built
- **Release 1**: stored 24-hour graphs for every sensor at start-up, one shared time cursor, light and dark.
- **Release 1.5**: a card for each calendar day, with that day's graphs one tap away.

## Next
- **Live fill-in**: fetch only readings newer than the last stored one, just after each 5-minute boundary; a background job keeps the table current. API keys go in app settings or a small backend, never in the APK.
- **History**: compare days and the same day across years; month and season views.

## Later
- Vapor pressure or mixing ratio beside humidity.
- A rolling 24-hour change card, ranked against the stored record.
- Dusk and overnight temperature, humidity and dew point.
- A nearby airport as a second line (`tools/iem_fetch.py` already stores its METARs).

## Open questions
- Speed and scrolling are measured on an emulator only; try a real phone and a baseline profile.
- Room against plain SQLite.
- Compose 1.13 needs compile SDK 37.1.
