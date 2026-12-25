#!/usr/bin/env python3
"""Pack NOAA's 1991-2020 dew point normals into shared/resources/dew.xz, which both apps read.

    python3 tools/dew_normals.py hly-dewp-allall.csv hly_inventory_30yr.txt

Both files are from https://www.ncei.noaa.gov/data/normals-hourly/1991-2020/ : the first is inside archive/*hourly_multivariate_by-variable*.tar.gz,
the second is in doc/. For each day the 24 hourly values are averaged: the normal, the 10th and the 90th percentile. Only complete stations rated S are kept.

Unpacked it is laid out like normals.xz: the stations, an empty line, then every station's normal, every 10th and every 90th percentile. 29 February is halfway between its neighbors."""
import csv, itertools, lzma, os, struct, sys
from normals import pack, title, unpack

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'shared', 'resources', 'dew.xz')


def main():
    info = {l[:11]: (title(l[41:71], l[38:40].strip()), float(l[12:20]), float(l[21:30])) for l in open(sys.argv[2])}
    lines, parts, left = [], ([], [], []), 0
    rows = csv.reader(open(sys.argv[1])); next(rows)
    for k, g in itertools.groupby(rows, key=lambda r: r[0]):
        g = sorted(g, key=lambda r: (r[1], r[2], r[3])); cols = [[float(r[c]) for r in g] for c in (4, 8, 12)]
        if len(g) != 8760 or any(r[c].strip() != 'S' for r in g for c in (6, 10, 14)) or min(min(c) for c in cols) < -150: left += 1; continue
        year = []
        for c in cols:
            v = [sum(c[i:i + 24]) / 24 for i in range(0, 8760, 24)]; v.insert(59, (v[58] + v[59]) / 2); year.append([round(x * 10) for x in v])
        assert all(a < m < b for m, a, b in zip(*year)), k
        try: packed = [pack(v) for v in year]
        except struct.error: left += 1; continue
        assert [unpack(b) for b in packed] == year
        name, lat, lon = info[k]
        lines.append(f'{k}\t{name}\t{lat}\t{lon}\t{min(int(r[c]) for r in g for c in (7, 11, 15))}')
        for p, b in zip(parts, packed): p.append(b)
    data = ('\n'.join(lines) + '\n\n').encode() + b''.join(b''.join(p) for p in parts)
    with open(OUT, 'wb') as f: f.write(lzma.compress(data, preset=9 | lzma.PRESET_EXTREME))
    print(len(lines), 'stations,', left, 'left out ->', os.path.getsize(OUT) // 1024, 'KB')


if __name__ == '__main__': main()
