#!/usr/bin/env python3
"""Make the app's database from a station archive: SQLite, table obs(dateutc INTEGER ms, record TEXT: the raw Ambient JSON), read only.

    python3 tools/prep_db.py [SOURCE.db]   ->  app/src/main/assets/seed.db

SOURCE.db can also come from ARCHIVE; PRESSURE_FROM (ISO local time) drops relative pressure recorded before the station's offset was
set right; SENSOR_NAMES (temp1=Barn,soil2=Garden) names numbered sensors. All are read from the environment or tools/local.cfg.

obs    one row per reading, t = epoch seconds, a column per sensor: the core ones, and any other in FIELDS that the archive has. Values are whole numbers, value x scale (SQLite keeps small whole
       numbers in 1 to 3 bytes); the app divides by the same scale (Fields.kt, which must match FIELDS).
daily  one row per calendar day, in this computer's time zone (set TZ to use another; it should match the phone's). The station's own daily counters reset at the same midnight.
Only the fields listed are copied: never the record's passkey, device id or location. An `airport` table made by iem_fetch.py is kept.

Cleaning: PM of 999.9 (sensor error) and rain events over 30 in are left out. Rain and strikes per day are summed from counter
increases, because the station can report yesterday's total in the first reading after midnight."""
import bisect, collections, datetime as D, json, math, os, sqlite3, sys
from config import setting

SRC = sys.argv[1] if len(sys.argv) > 1 else setting('ARCHIVE')
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'app', 'src', 'main', 'assets', 'seed.db')
HPA = 33.8639
_pf = setting('PRESSURE_FROM')
OFFSET_FIXED = D.datetime.fromisoformat(_pf).timestamp() if _pf else 0
# column, Ambient field, scale
FIELDS = [('temp', 'tempf', 10), ('dew', 'dewPoint', 10), ('feels', 'feelsLike', 10), ('rh', 'humidity', 1),
          ('wind', 'windspeedmph', 10), ('gust', 'windgustmph', 10), ('dir', 'winddir', 1), ('dir10', 'winddir_avg10m', 1),
          ('pres', 'baromrelin', 10), ('pabs', 'baromabsin', 10),       # stored as hPa
          ('rrate', 'hourlyrainin', 100), ('rday', 'dailyrainin', 100), ('revent', 'eventrainin', 100), ('rweek', 'weeklyrainin', 100),
          ('rmonth', 'monthlyrainin', 100), ('ryear', 'yearlyrainin', 100), ('solar', 'solarradiation', 1), ('uv', 'uv', 1),
          ('lhour', 'lightning_hour', 1), ('lday', 'lightning_day', 1), ('ldist', 'lightning_distance', 10), ('ltime', 'lightning_time', 1),
          ('tin', 'tempinf', 10), ('rhin', 'humidityin', 1), ('dewin', 'dewPointin', 10), ('feelsin', 'feelsLikein', 10),
          ('t1', 'temp1f', 10), ('rh1', 'humidity1', 1), ('dew1', 'dewPoint1', 10), ('feels1', 'feelsLike1', 10),
          ('pm25', 'pm25', 10), ('pm25d', 'pm25_24h', 10), ('aqi', 'aqi_pm25', 1), ('pm25in', 'pm25_in_aqin', 10), ('pm10in', 'pm10_in_aqin', 10),
          ('co2', 'co2_in_aqin', 1), ('bout', 'battout', 1), ('bin', 'battin', 1), ('b1', 'batt1', 1), ('b25', 'batt_25', 1),
          ('bco2', 'batt_co2', 1), ('blight', 'batt_lightning', 1)]
CORE = [f[0] for f in FIELDS]      # always columns; the rest only if the archive has them
each = lambda col, key, scale, a, b: [(f'{col}{n}', key.replace('#', str(n)), scale) for n in range(a, b + 1)]
FIELDS += [*each('t', 'temp#f', 10, 2, 10), *each('rh', 'humidity#', 1, 2, 10), *each('dew', 'dewPoint#', 10, 2, 10), *each('feels', 'feelsLike#', 10, 2, 10), *each('b', 'batt#', 1, 2, 10),
           ('gdir', 'windgustdir', 1), ('gmax', 'maxdailygust', 10), ('wind2', 'windspdmph_avg2m', 10), ('dir2', 'winddir_avg2m', 1), ('wind10', 'windspdmph_avg10m', 10),
           ('r24', '24hourrainin', 100), ('rtotal', 'totalrainin', 100), ('rlast', 'lastRain', 1),
           ('pm25i', 'pm25_in', 10), ('pm25id', 'pm25_in_24h', 10), ('pm25ind', 'pm25_in_24h_aqin', 10), ('pm10ind', 'pm10_in_24h_aqin', 10),
           ('aqid', 'aqi_pm25_24h', 1), ('aqii', 'aqi_pm25_in', 1), ('aqiid', 'aqi_pm25_in_24h', 1), ('aqin', 'aqi_pm25_aqin', 1), ('aqind', 'aqi_pm25_24h_aqin', 1),
           ('aqi10', 'aqi_pm10_aqin', 1), ('aqi10d', 'aqi_pm10_24h_aqin', 1), ('co2x', 'co2', 1), ('co2ind', 'co2_in_24h_aqin', 1),
           ('tair', 'pm_in_temp_aqin', 10), ('rhair', 'pm_in_humidity_aqin', 1),
           *each('st', 'soiltemp#', 10, 1, 10), *each('sm', 'soilhum#', 1, 1, 10), *each('sc', 'soiltens#', 10, 1, 4), *each('lw', 'leafwetness#', 1, 1, 8),
           ('gdd', 'gdd', 10), ('etos', 'etos', 1000), ('etrs', 'etrs', 1000), *each('leak', 'leak#', 1, 1, 4), *each('relay', 'relay#', 1, 1, 10),
           ('b25in', 'batt_25in', 1), *each('bsm', 'battsm#', 1, 1, 4), ('bcell', 'batt_cellgateway', 1), *each('bleak', 'batleak#', 1, 1, 4), ('wbgt', 'wbgtf', 10)]
COLS = [f[0] for f in FIELDS]; IX = {c: i for i, c in enumerate(COLS)}
PM = {'pm25', 'pm25d', 'pm25in', 'pm10in', 'pm25i', 'pm25id', 'pm25ind', 'pm10ind'}
INDEX = {'aqi': 'pm25', 'aqid': 'pm25_24h', 'aqii': 'pm25_in', 'aqiid': 'pm25_in_24h', 'aqin': 'pm25_in_aqin', 'aqind': 'pm25_in_24h_aqin', 'aqi10': 'pm10_in_aqin', 'aqi10d': 'pm10_in_24h_aqin'}


ASIDE = {'dateutc', 'date', 'tz', 'time', 'loc', 'passkey', 'macaddress', 'deviceid', 'device'}      # not readings; see Unused.kt
KNOWN = {f[1] for f in FIELDS}
unused = collections.Counter()      # what was left out, and how often


def convert(t, d):
    r = []
    for k in d.keys() - KNOWN:
        if k.lower() not in ASIDE: unused[k + ' (not known)'] += 1
    for col, key, scale in FIELDS:
        v = d.get(key)
        if v is not None:
            if col == 'rlast': v = D.datetime.fromisoformat(v.replace('Z', '+00:00')).timestamp() // 1
            if col in ('pres', 'pabs'): v *= HPA
            if col == 'pres' and t < OFFSET_FIXED: v = None
            elif col in PM and v >= 999: v = None
            elif col in INDEX and (d.get(INDEX[col]) or 0) >= 999: v = None
            elif col == 'revent' and v > 30: v = None
            elif col == 'ltime': v = v // 1000 if v > 1.7e12 else None
        if v is None and d.get(key) is not None: unused[key + (' (before PRESSURE_FROM)' if col == 'pres' else ' (sensor error)')] += 1
        r.append(None if v is None else round(v * scale))
    return r


def vapor(dew_f):
    c = (dew_f - 32) / 1.8
    return 6.112 * math.exp(17.67 * c / (c + 243.5))


DAILY = '''day INTEGER PRIMARY KEY, start_t INTEGER, end_t INTEGER, n INTEGER, tmin REAL, tmin_t INTEGER, tmax REAL, tmax_t INTEGER, tmean REAL,
 dmin REAL, dmax REAL, rhmin REAL, rhmax REAL, vp REAL, gust REAL, gust_t INTEGER, wmean REAL, wdir REAL, pmin REAL, pmax REAL, dp3 REAL, dp3_t INTEGER,
 rain REAL, wet INTEGER, solar REAL, uv REAL, strikes INTEGER, near REAL, d24 REAL, d24_t INTEGER, low_open INTEGER, high_open INTEGER'''
DAILY_VERSION = '4'      # raise with DAILY in Store.kt when the daily table changes
# minutes missing -> how far (F) the temperature can stray beyond the readings beside a gap; the same table as Daily.kt
STRAY = [(60, 2.0), (120, 3.0), (240, 5.9), (480, 11.5)]


def stray(m):
    if m > STRAY[-1][0]: return math.inf
    for (a, x), (b, y) in zip(STRAY, STRAY[1:]):
        if m <= b: return x + (y - x) * max(0, m - a) / (b - a)


def missed(before, day, after, start, end):
    """Whether the real low, and high, may lie in a gap (see open() in Daily.kt). Each reading is (time, temperature)."""
    lo, hi = min(v for _, v in day), max(v for _, v in day)
    low = high = before is None and day[0][0] - start >= 3600
    seq = ([before] if before else []) + day + ([after] if after else [])
    for (t0, a), (t1, b) in zip(seq, seq[1:]):
        if min(t1, end) - max(t0 + 300, start) < 3600: continue
        s = stray((t1 - t0 - 300) / 60)
        low |= min(a, b) - s < lo; high |= max(a, b) + s > hi
    return int(low), int(high)


def restarted(before, now):
    """After an outage past midnight the new day's count can be higher than the old one's (see restarted() in Daily.kt)."""
    return now - before > 900 and D.datetime.fromtimestamp(now - 600).date() > D.datetime.fromtimestamp(before).date()


class Counter:
    """Follows a day counter from reading to reading; `early`: what the last one added fell before midnight (see Counter in Daily.kt)."""
    was, at, old, early = None, 0, False, False

    def next(self, v, t):
        d = D.datetime.fromtimestamp(t); start = int(D.datetime(d.year, d.month, d.day).timestamp())
        known, soon = self.was is not None, t - start <= 600
        again = known and (v < self.was or restarted(self.at, t) or (self.old and not soon and t - self.at > 900))
        self.early = known and not again and self.at < start and start - self.at > t - start
        self.old = soon and not again and (((self.at < start or self.old) and (self.was > 0 or self.early)) if known else (t == start and v > 0))
        by = 0 if not known else v if again else v - self.was
        self.was, self.at = v, t
        return by


def main():
    if not SRC:
        sys.exit('no archive: give SOURCE.db or set ARCHIVE')
    src = sqlite3.connect(f'file:{SRC}?mode=ro', uri=True)
    rows = [(ms // 1000, convert(ms // 1000, json.loads(rec))) for ms, rec in src.execute('select dateutc, record from obs order by dateutc')]
    airport = []
    if os.path.exists(OUT):
        old = sqlite3.connect(OUT)
        if old.execute("select 1 from sqlite_master where name='airport'").fetchone(): airport = old.execute('select * from airport').fetchall()
        old.close()
    tmp = OUT + '.new'
    if os.path.exists(tmp): os.remove(tmp)
    o = sqlite3.connect(tmp)
    keep = [c for c in COLS if c in CORE or any(r[IX[c]] is not None for _, r in rows)]; at = [IX[c] for c in keep]
    o.execute(f"CREATE TABLE obs (t INTEGER PRIMARY KEY, {', '.join(c + ' INTEGER' for c in keep)})")
    o.executemany(f"insert into obs values ({','.join('?' * (len(keep) + 1))})", ((t, *(r[i] for i in at)) for t, r in rows))
    o.execute('create table settings (k TEXT PRIMARY KEY, v TEXT)')
    o.executemany('insert into settings values (?, ?)', [('name_' + n.split('=')[0].strip(), n.split('=')[1].strip()) for n in (setting('SENSOR_NAMES') or '').split(',') if '=' in n])
    o.execute(f'CREATE TABLE daily ({DAILY})')
    o.execute('create table meta (k TEXT PRIMARY KEY, v TEXT)')
    zone = os.environ.get('TZ') or os.path.realpath('/etc/localtime').split('zoneinfo/')[-1]
    o.execute("insert into meta values ('zone', ?)", (zone,))
    o.execute("insert into meta values ('daily', ?)", (DAILY_VERSION,))
    o.execute('create table airport (station TEXT, t INTEGER, temp REAL, dew REAL, rh REAL, wind REAL, gust REAL, pres REAL, PRIMARY KEY (station, t)) WITHOUT ROWID')
    o.executemany('insert into airport values (?,?,?,?,?,?,?,?)', airport)

    scale = {c: s for c, _, s in FIELDS}
    val = lambda r, c: None if r[IX[c]] is None else r[IX[c]] / scale[c]
    temp_at = {t // 300: val(r, 'temp') for t, r in rows}; pres_at = {t // 300: val(r, 'pres') for t, r in rows}
    days, count = {}, {'rday': Counter(), 'lday': Counter()}
    for t, r in rows:
        dt = D.datetime.fromtimestamp(t)
        a = today = days.setdefault(dt.date(), {'r': [], 'rain': 0.0, 'strikes': 0, 'wet': 0, 'run': 0, 'last_wet': None, 'near': None, 'lt': False, 'gauge': False})
        a['r'].append((t, r))
        for col, out in (('rday', 'rain'), ('lday', 'strikes')):
            v = val(r, col)
            if v is None: continue
            inc = count[col].next(v, t)
            a = days.get(dt.date() - D.timedelta(days=1), today) if count[col].early else today
            a[out] += inc
            if col == 'lday' and inc > 0 and val(r, 'ldist') is not None: a['near'] = min(a['near'] or 99, val(r, 'ldist'))
            if col == 'rday' and inc > 0:      # a wet spell: rain tips no more than 30 minutes apart
                a['spell'] = a['spell'] if a['last_wet'] and t - a['last_wet'] <= 1800 else t
                a['last_wet'] = t; a['wet'] = max(a['wet'], (t - a['spell']) // 60 + 5)
        if r[IX['lday']] is not None: today['lt'] = True
        if r[IX['rday']] is not None: today['gauge'] = True

    temps = [(t, val(r, 'temp')) for t, r in rows if r[IX['temp']] is not None]; at = [t for t, _ in temps]
    out = []
    for day, a in sorted(days.items()):
        s = lambda c: [(val(r, c), t) for t, r in a['r'] if r[IX[c]] is not None]
        T = s('temp')
        if not T: continue
        mid = lambda x: int(D.datetime(x.year, x.month, x.day).timestamp())
        v = lambda c: [x for x, _ in s(c)]
        lo, hi = min(T), max(T, key=lambda x: (x[0], -x[1])); g = max(s('gust'), key=lambda x: (x[0], -x[1]), default=(None, None))
        ws = [(val(r, 'wind'), val(r, 'dir')) for _, r in a['r'] if r[IX['wind']] and r[IX['dir']] is not None]
        x, y = sum(w * math.sin(math.radians(b)) for w, b in ws), sum(w * math.cos(math.radians(b)) for w, b in ws)
        def change(at, col, back):                                  # largest change over `back` seconds that ends in this day
            best = (None, None)
            for q, t in s(col):
                p = at.get((t - back) // 300)
                if p is not None and (best[0] is None or abs(q - p) > abs(best[0])): best = (q - p, t)
            return best
        P = v('pres'); d3 = change(pres_at, 'pres', 10800); d24 = change(temp_at, 'temp', 86400)
        s0, e0 = mid(day), mid(day + D.timedelta(days=1)); i, j = bisect.bisect_left(at, s0), bisect.bisect_left(at, e0)
        gaps = missed(temps[i - 1] if i else None, temps[i:j], temps[j] if j < len(temps) else None, s0, e0)
        mn = lambda q, f: f(q) if q else None
        out.append((day.year * 10000 + day.month * 100 + day.day, mid(day), mid(day + D.timedelta(days=1)), len(T), lo[0], lo[1], hi[0], hi[1], sum(q for q, _ in T) / len(T),
                    mn(v('dew'), min), mn(v('dew'), max), mn(v('rh'), min), mn(v('rh'), max), mn(v('dew'), lambda q: sum(map(vapor, q)) / len(q)), g[0], g[1],
                    mn(v('wind'), lambda q: sum(q) / len(q)), math.degrees(math.atan2(x, y)) % 360 if ws else None, mn(P, min), mn(P, max), *d3,
                    round(a['rain'], 2) if a['gauge'] else None, a['wet'], mn(v('solar'), max), mn(v('uv'), max), int(a['strikes']) if a['lt'] else None, a['near'], *d24, *gaps))
    o.executemany(f"insert into daily values ({','.join('?' * 32)})", out)
    o.commit(); o.execute('vacuum'); o.close(); os.replace(tmp, OUT)
    print(len(rows), 'readings,', len(out), 'days,', len(airport), 'airport rows kept ->', os.path.getsize(OUT) // 1024, 'KB')
    for k, n in unused.most_common(): print('  not used:', k, n)


if __name__ == '__main__':
    main()
