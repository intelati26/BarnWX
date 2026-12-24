#!/usr/bin/env python3
"""Iowa Environmental Mesonet ASOS/METAR fetcher, in the way StationComparisonScripts does it (weather_common.fetch_iem_asos):
one plain GET per station to mesonet.agron.iastate.edu/cgi-bin/request/asos.py, CSV back, no key, stations strictly one at a time with a pause (IEM documents
a 1 second per IP throttle), rows already stored are skipped. Writes the app database's `airport` table (same columns as `obs`; F, mph, inHg).

    python3 tools/iem_fetch.py [--station ICAO] [--start YYYY-MM-DD] [--end YYYY-MM-DD] [--days N] [--db PATH]

Default station: HOME_AIRPORT from the environment, tools/local.cfg, or the file ENV_FILE names. Default range: the last 7 days of the `obs` table, so the two series overlap.
The first request of a run is the only one unless several stations are given (comma-separated); then each waits IEM_PAUSE seconds (default 1.5)."""
import argparse, csv, io, os, sqlite3, sys, time, urllib.error, urllib.parse, urllib.request
from datetime import datetime, timedelta, timezone
from config import setting

URL = "https://mesonet.agron.iastate.edu/cgi-bin/request/asos.py"
DB = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'assets', 'ambient_test.db')
KT_TO_MPH, MB_TO_INHG = 1.150779, 0.0295300


def env_value(name):
    if setting(name):
        return setting(name)
    path = setting('ENV_FILE')
    if path and os.path.exists(path):
        for line in open(path):
            if line.startswith(name + '='):
                return line.split('=', 1)[1].strip().strip('"\'')
    return None


def get(params, pause_state=[0.0]):
    """One paced GET. Retries once on 429/5xx, waiting Retry-After (10 to 60 s)."""
    gap = float(os.environ.get('IEM_PAUSE', '1.5'))
    for attempt in (1, 2):
        wait = pause_state[0] + gap - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        pause_state[0] = time.monotonic()
        req = urllib.request.Request(URL + '?' + urllib.parse.urlencode(params, doseq=True), headers={'User-Agent': 'ambient-app-test iem_fetch'})
        try:
            return urllib.request.urlopen(req, timeout=120).read().decode('utf-8', 'replace')
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 504) and attempt == 1:
                try:
                    ra = float(e.headers.get('Retry-After'))
                except (TypeError, ValueError):
                    ra = 10
                time.sleep(min(max(ra, 10), 60))
                continue
            raise
    return ''


def fetch_station(conn, station, start, end):
    have = {t for (t,) in conn.execute('select t from airport where station=?', (station,))}
    text = get({'station': station, 'data': ['tmpf', 'dwpf', 'relh', 'sknt', 'gust', 'mslp'], 'tz': 'UTC', 'format': 'onlycomma', 'latlon': 'no', 'missing': 'empty', 'trace': 'empty',
                'direct': 'no', 'report_type': [3, 4],      # 3 routine hourly METARs, 4 specials
                'year1': start.year, 'month1': start.month, 'day1': start.day, 'hour1': start.hour, 'minute1': 0,
                'year2': end.year, 'month2': end.month, 'day2': end.day, 'hour2': end.hour, 'minute2': 0})
    rows, new = 0, []
    for r in csv.DictReader(io.StringIO(text)):
        rows += 1
        try:
            t = int(datetime.strptime(r['valid'], '%Y-%m-%d %H:%M').replace(tzinfo=timezone.utc).timestamp())
        except (KeyError, ValueError):
            continue
        if t in have:
            continue
        f = lambda k, m=1.0: (float(r[k]) * m) if r.get(k) not in (None, '', 'M') else None
        new.append((station, t, f('tmpf'), f('dwpf'), f('relh'), f('sknt', KT_TO_MPH), f('gust', KT_TO_MPH), f('mslp', MB_TO_INHG)))
    conn.executemany('insert or ignore into airport values (?,?,?,?,?,?,?,?)', new)
    conn.commit()
    return rows, len(new)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--station', default=None); ap.add_argument('--start'); ap.add_argument('--end'); ap.add_argument('--days', type=float, default=7); ap.add_argument('--db', default=DB)
    a = ap.parse_args()
    stations = [s.strip().upper() for s in (a.station or env_value('HOME_AIRPORT') or '').split(',') if s.strip()]
    if not stations:
        sys.exit('no station: give --station or set HOME_AIRPORT')
    conn = sqlite3.connect(a.db)
    conn.execute('create table if not exists airport (station TEXT, t INTEGER, temp REAL, dew REAL, rh REAL, wind REAL, gust REAL, pres REAL, PRIMARY KEY (station, t)) WITHOUT ROWID')
    last = conn.execute('select max(t) from obs').fetchone()[0]
    end = datetime.fromisoformat(a.end).replace(tzinfo=timezone.utc) + timedelta(days=1) if a.end else datetime.fromtimestamp(last, timezone.utc) + timedelta(hours=1)
    start = datetime.fromisoformat(a.start).replace(tzinfo=timezone.utc) if a.start else end - timedelta(days=a.days)
    print(f'range {start:%Y-%m-%d %H:%M} -> {end:%Y-%m-%d %H:%M} UTC, {len(stations)} station(s), one at a time')
    for i, st in enumerate(stations):
        if i:
            time.sleep(float(os.environ.get('IEM_PAUSE', '1.5')))
        rows, new = fetch_station(conn, st, start, end)
        print(f'  station {i + 1}: {rows} rows returned, {new} new stored')
    print('airport table now has', conn.execute('select count(*) from airport').fetchone()[0], 'rows')


if __name__ == '__main__':
    main()
