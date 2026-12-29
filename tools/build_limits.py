"""Makes the UK speed limit file from OpenStreetMap (ODbL). Needs: pip install osmium
python tools/build_limits.py          download the UK map (about 2.3 GB, from Geofabrik), then build
python tools/build_limits.py --local  build from the last download
The result is tools/raw/limits/limits-gb.bin. The format is read by Limits.kt."""
import hashlib, math, re, struct, sys, time, urllib.request, zlib
from collections import defaultdict
from pathlib import Path

import osmium

ROOT = Path(__file__).resolve().parent.parent
FOLDER = ROOT / "tools/raw/limits"
MAP = FOLDER / "uk.osm.pbf"
OUT = FOLDER / "limits-gb.bin"
URL = "https://download.geofabrik.de/europe/united-kingdom-latest.osm.pbf"
ROADS = {f"{k}{e}" for k in ("motorway", "trunk", "primary", "secondary", "tertiary") for e in ("", "_link")} | \
        {"unclassified", "residential", "living_street"}
# All positions are whole steps of 0.00001 degree. A tile is 0.05 degree each way.
TILE = 5000
NONE = 255  # nobody drives this way
THIN = 5.0  # metres a line may move when points are dropped
NORTH = 1.1054  # metres in one step northwards
MPH = re.compile(r"\s*(\d+)\s*mph\s*")

def east(y):
    return 1.1132 * math.cos(math.radians(y / 1e5))

def mph(text):
    """Only limits clearly in miles. Anything else counts as not known."""
    m = MPH.fullmatch(text or "")
    n = int(m[1]) if m else 0
    return n if 5 <= n <= 70 and n % 5 == 0 else 0

def limits(tags):
    both = mph(tags.get("maxspeed"))
    fwd = mph(tags.get("maxspeed:forward")) or both
    back = mph(tags.get("maxspeed:backward")) or both
    oneway = tags.get("oneway")
    if oneway == "-1":
        fwd = NONE
    elif oneway in ("yes", "true", "1") or (oneway != "no" and (tags.get("junction") == "roundabout" or tags.get("highway") == "motorway")):
        back = NONE
    return fwd, back

def thin(p):
    """Douglas-Peucker, without recursion."""
    if len(p) < 3:
        return p
    keep = {0, len(p) - 1}
    todo = [(0, len(p) - 1)]
    while todo:
        a, b = todo.pop()
        k = east(p[a][1])
        bx, by = (p[b][0] - p[a][0]) * k, (p[b][1] - p[a][1]) * NORTH
        length = bx * bx + by * by
        worst, at = THIN, 0
        for i in range(a + 1, b):
            x, y = (p[i][0] - p[a][0]) * k, (p[i][1] - p[a][1]) * NORTH
            t = max(0.0, min(1.0, (x * bx + y * by) / length)) if length else 0.0
            d = math.hypot(x - t * bx, y - t * by)
            if d > worst:
                worst, at = d, i
        if at:
            keep.add(at)
            todo += [(a, at), (at, b)]
    return [p[i] for i in sorted(keep)]

def split(p, longest):
    """No piece longer than this, so a lookup only has to search a short way around."""
    out = [p[0]]
    for a, b in zip(p, p[1:]):
        n = int(math.hypot((b[0] - a[0]) * east(a[1]), (b[1] - a[1]) * NORTH) // longest) + 1
        out += [(a[0] + round((b[0] - a[0]) * i / n), a[1] + round((b[1] - a[1]) * i / n)) for i in range(1, n + 1)]
    return out

# Cells of about 70 x 110 m, to find known roads near an unknown one.
def cell(x, y):
    return (x // 100, y // 100)

def direction(a, b):
    return math.degrees(math.atan2((b[0] - a[0]) * east(a[1]), (b[1] - a[1]) * NORTH)) % 180

def competes(a, b, grid):
    """True when a known road runs close by and much the same way, so the phone could mistake one for the other."""
    k = east(a[1])
    heading = direction(a, b)
    steps = int(math.hypot((b[0] - a[0]) * k, (b[1] - a[1]) * NORTH) // 10) + 1
    for s in range(steps + 1):
        x = a[0] + (b[0] - a[0]) * s / steps
        y = a[1] + (b[1] - a[1]) * s / steps
        cx, cy = cell(int(x), int(y))
        for i in (-1, 0, 1):
            for j in (-1, 0, 1):
                for c, d, h in grid.get((cx + i, cy + j), ()):
                    turn = abs(heading - h)
                    if min(turn, 180 - turn) > 35:
                        continue
                    ax, ay = (c[0] - x) * k, (c[1] - y) * NORTH
                    dx, dy = (d[0] - c[0]) * k, (d[1] - c[1]) * NORTH
                    length = dx * dx + dy * dy
                    t = max(0.0, min(1.0, -(ax * dx + ay * dy) / length)) if length else 0.0
                    if math.hypot(ax + t * dx, ay + t * dy) <= 25:
                        return True
    return False

def number(out, n):
    n = n * 2 if n >= 0 else -n * 2 - 1
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    out.append(n)

def write(path, date, roads, pieces):
    """pieces: {(tile x, tile y): [(fwd, back, points)]}"""
    blocks = []
    for (tx, ty), lines in pieces.items():
        out = bytearray()
        for fwd, back, p in sorted(lines, key=lambda l: (l[2][0], l[0], l[1])):
            out += bytes((fwd, back))
            number(out, len(p))
            x, y = tx * TILE, ty * TILE
            for q in p:
                number(out, q[0] - x)
                number(out, q[1] - y)
                x, y = q
        blocks.append((ty * 100000 + tx + 50000, zlib.compress(bytes(out), 9)))
    blocks.sort()
    at = 22 + 12 * len(blocks)
    index = bytearray()
    for key, data in blocks:
        index += struct.pack(">iii", key, at, len(data))
        at += len(data)
    path.write_bytes(b"IRL1" + date.encode("ascii") + struct.pack(">ii", roads, len(blocks)) + index + b"".join(d for _, d in blocks))

def add(pieces, fwd, back, p):
    """Each segment goes in the tile where it starts. Segments in a row in one tile stay one line."""
    line, tile = [], None
    for a, b in zip(p, p[1:]):
        t = (a[0] // TILE, a[1] // TILE)
        if t != tile or line[-1] != a:
            if line:
                pieces[tile].append((fwd, back, line))
            line, tile = [a], t
        line.append(b)
    if line:
        pieces[tile].append((fwd, back, line))

def build(source=MAP, out=OUT):
    start = time.time()
    stamp = osmium.io.Reader(str(source)).header().get("osmosis_replication_timestamp")
    date = stamp[:10] if stamp else time.strftime("%Y-%m-%d", time.gmtime(source.stat().st_mtime))
    pieces, grid, unknown = defaultdict(list), defaultdict(list), []
    roads = known = 0
    ways = osmium.FileProcessor(str(source)).with_locations().with_filter(osmium.filter.EntityFilter(osmium.osm.WAY)) \
        .with_filter(osmium.filter.KeyFilter("highway"))
    for w in ways:
        tags = w.tags
        if tags.get("highway") not in ROADS:
            continue
        p = [(round(n.location.lon * 1e5), round(n.location.lat * 1e5)) for n in w.nodes if n.location.valid()]
        if len(p) < 2:
            continue
        roads += 1
        fwd, back = limits(tags)
        p = thin(p)
        if fwd in (0, NONE) and back in (0, NONE):
            unknown.append((fwd, back, p))
            continue
        known += 1
        p = split(p, 400)
        add(pieces, fwd, back, p)
        for a, b in zip(p, p[1:]):
            h = direction(a, b)
            q = split([a, b], 50)
            for c in {cell(*v) for v in q}:
                grid[c].append((a, b, h))
        if known % 200000 == 0:
            print(known, "roads with a limit", round(time.time() - start), "s", flush=True)
    print(f"{roads} roads, {known} with a limit. Checking the {len(unknown)} without.", flush=True)
    blockers = 0
    for fwd, back, p in unknown:
        p = split(p, 80)
        near = [competes(a, b, grid) for a, b in zip(p, p[1:])]
        i = 0
        while i < len(near):
            if not near[i]:
                i += 1
                continue
            j = i
            while j < len(near) and near[j]:
                j += 1
            add(pieces, fwd, back, p[i:j + 1])
            blockers += 1
            i = j
    write(out, date, known, pieces)
    print(f"built: {out.name} {out.stat().st_size / 1e6:.1f} MB, map of {date}, {known} of {roads} roads with a limit "
          f"({known * 100 // roads}%), {blockers} stretches without one kept, {len(pieces)} tiles, {round(time.time() - start)} s")

def download():
    FOLDER.mkdir(parents=True, exist_ok=True)
    def get(url):
        return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "InferniRadar/limits-builder"}), timeout=120)
    part = MAP.with_suffix(".part")
    md5 = hashlib.md5()
    with get(URL) as r, part.open("wb") as f:
        final = r.url  # "latest" points at a dated file; its checksum is beside it
        while chunk := r.read(1 << 20):
            md5.update(chunk)
            f.write(chunk)
    with get(final + ".md5") as r:
        if r.read().split()[0].decode() != md5.hexdigest():
            sys.exit("The download is damaged. Run again.")
    part.replace(MAP)

if __name__ == "__main__":
    if "--local" not in sys.argv:
        download()
    build()
