#!/usr/bin/env python3
"""Pack NOAA's 1991-2020 daily temperature normals into shared/resources/normals.xz, which both apps read.

    python3 tools/normals.py dly-temp-normal.csv inventory_30yr.txt

Both files are from https://www.ncei.noaa.gov/data/normals-daily/1991-2020/ : the first is inside archive/*daily_temperature_by-variable*.tar.gz,
the second is in doc/. Only stations whose high and low normals are complete and rated S (24 or more of the 30 years) are kept.

Unpacked: a line per station (id, name, latitude, longitude, years, tab-separated), an empty line, then every station's high and after that
every station's low: 366 days from 1 January in tenths F, the first as a big-endian 16-bit number, the rest as bytes holding the change of the change."""
import csv, collections, lzma, os, re, struct, sys

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'shared', 'resources', 'normals.xz')
WORDS = {'Ap': 'Airport', 'Rgnl': 'Regional', 'Intl': 'International', 'Muni': 'Municipal', 'Exp': 'Experiment', 'Stn': 'Station', 'Univ': 'University', 'Afb': 'AFB', 'Ne': 'NE', 'Nw': 'NW', 'Se': 'SE', 'Sw': 'SW',
         'Ene': 'ENE', 'Ese': 'ESE', 'Nne': 'NNE', 'Nnw': 'NNW', 'Sse': 'SSE', 'Ssw': 'SSW', 'Wnw': 'WNW', 'Wsw': 'WSW', 'Wfo': 'WFO', 'Wso': 'WSO', 'Ii': 'II'}


def title(name, state):
    return ' '.join(w.upper() if re.fullmatch(r'\d+[NESWnesw]+', w) else WORDS.get(w, w) for w in re.sub(r'\s+', ' ', name.strip()).title().split(' ')) + (', ' + state if state else '')


def pack(v):
    out = bytearray(struct.pack('>h', v[0])); last = 0
    for a, b in zip(v, v[1:]): out += struct.pack('b', b - a - last); last = b - a          # raises if a step does not fit
    return bytes(out)


def unpack(b):
    v = [struct.unpack('>h', b[:2])[0]]; step = 0
    for x in struct.unpack('365b', b[2:]): step += x; v.append(v[-1] + step)
    return v


def main():
    rows = csv.reader(open(sys.argv[1])); head = [h.strip() for h in next(rows)]
    cols = [head.index(f'{p}DLY-{c}-NORMAL') for c in ('TMAX', 'TMIN') for p in ('', 'comp_flag_', 'years_')]
    days = collections.defaultdict(list)
    for r in rows: days[r[0]].append((int(r[1]), int(r[2]), *(r[c].strip() for c in cols)))
    info = {l[:11]: (title(l[41:71], l[38:40].strip()), float(l[12:20]), float(l[21:30])) for l in open(sys.argv[2])}
    lines, highs, lows = [], [], []
    for k in sorted(days):
        d = sorted(days[k])
        if len(d) != 366 or any(x[3] != 'S' or x[6] != 'S' for x in d): continue
        hi, lo = [round(float(x[2]) * 10) for x in d], [round(float(x[5]) * 10) for x in d]
        if min(hi + lo) < -9000: continue
        name, lat, lon = info[k]
        lines.append(f'{k}\t{name}\t{lat}\t{lon}\t{min(int(x[i]) for x in d for i in (4, 7))}')
        highs.append(pack(hi)); lows.append(pack(lo))
        assert unpack(highs[-1]) == hi and unpack(lows[-1]) == lo
    data = ('\n'.join(lines) + '\n\n').encode() + b''.join(highs) + b''.join(lows)
    with open(OUT, 'wb') as f: f.write(lzma.compress(data, preset=9 | lzma.PRESET_EXTREME))
    print(len(lines), 'stations ->', os.path.getsize(OUT) // 1024, 'KB')


if __name__ == '__main__': main()
