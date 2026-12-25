#!/usr/bin/env python3
"""Makes shared/resources/outlines.xz, the state and county lines of the drought map, from the line files of simplemodelviewer, which has them from wX (both GPL-3.0, as this app):
python3 tools/outlines.py <simplemodelviewer>/androidApp/src/main/assets
Those files hold separate pieces: latitude and west longitude of both ends. Here pieces are joined to lines, thinned to about 200 m, and kept in steps of 0.001 degree.
Format, big-endian: for states and then for counties, the number of lines (int); for each line its number of points (short), the first point (2 ints, latitude and longitude), then each step (2 shorts)."""
import lzma, math, pathlib, struct, sys

TOL = 0.002


def lines(b):
    v = struct.unpack(f'<{len(b) // 4}f', b); out = []
    for i in range(0, len(v) - 3, 4):
        a, c = (v[i], -v[i + 1]), (v[i + 2], -v[i + 3])
        if a == c: continue
        if out and out[-1][-1] == a: out[-1].append(c)
        else: out.append([a, c])
    return out


def thin(r):
    k = math.cos(math.radians(r[0][0])); keep = {0, len(r) - 1}
    far = max(range(len(r)), key=lambda i: math.hypot(r[i][0] - r[0][0], (r[i][1] - r[0][1]) * k)); keep.add(far); todo = [(0, far), (far, len(r) - 1)]
    while todo:
        a, b = todo.pop(); worst = TOL; at = None
        ay, ax = r[a][0], r[a][1] * k; dy, dx = r[b][0] - ay, r[b][1] * k - ax; n = dx * dx + dy * dy or 1e-18
        for i in range(a + 1, b):
            y, x = r[i][0] - ay, r[i][1] * k - ax; t = max(0, min(1, (x * dx + y * dy) / n)); d = math.hypot(x - t * dx, y - t * dy)
            if d > worst: worst, at = d, i
        if at is not None: keep.add(at); todo += [(a, at), (at, b)]
    return [r[i] for i in sorted(keep)]


def pack(all_lines):
    out = []; n = 0
    for r in all_lines:
        p = [(round(a * 1000), round(b * 1000)) for a, b in thin(r)]; p = [q for i, q in enumerate(p) if i == 0 or q != p[i - 1]]
        # a step has to fit a short; long straight borders are cut
        q = [p[0]]
        for a, b in zip(p, p[1:]):
            m = max(abs(b[0] - a[0]), abs(b[1] - a[1])) // 32000 + 1
            q += [(a[0] + (b[0] - a[0]) * i // m, a[1] + (b[1] - a[1]) * i // m) for i in range(1, m + 1)]
        if len(q) < 2: continue
        n += len(q); out.append(struct.pack('>H2i', len(q), *q[0]) + b''.join(struct.pack('>2h', b[0] - a[0], b[1] - a[1]) for a, b in zip(q, q[1:])))
    print(len(out), 'lines', n, 'points'); return struct.pack('>i', len(out)) + b''.join(out)


src = pathlib.Path(sys.argv[1]); data = b''.join(pack(lines((src / f'{f}.f32').read_bytes())) for f in ('statev2', 'county'))
to = pathlib.Path(__file__).parent.parent / 'shared/resources/outlines.xz'; to.write_bytes(lzma.compress(data, preset=9)); print(to.stat().st_size, 'bytes')
