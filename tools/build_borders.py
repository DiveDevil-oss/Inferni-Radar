"""Makes assets/borders.tsv from Natural Earth (public domain), rounded to about 300 m."""
import json
from pathlib import Path
ROOT = Path(__file__).resolve().parent.parent
WANT = "GB PL IE MT EE LV LT DK CY BG SK SI PT RO GR HU NL FI HR AT CZ BE SE ES IT DE LU FR CH".split()

def thin(p, tol=.003):
    keep, stack = {0, len(p) - 1}, [(0, len(p) - 1)]
    while stack:
        a, b = stack.pop()
        (x1, y1), (x2, y2) = p[a], p[b]
        L = (x2 - x1) ** 2 + (y2 - y1) ** 2
        worst, at = tol, None
        for i in range(a + 1, b):
            x, y = p[i]
            t = max(0, min(1, ((x - x1) * (x2 - x1) + (y - y1) * (y2 - y1)) / L)) if L else 0
            d = ((x - x1 - t * (x2 - x1)) ** 2 + (y - y1 - t * (y2 - y1)) ** 2) ** .5
            if d > worst:
                worst, at = d, i
        if at:
            keep.add(at); stack += [(a, at), (at, b)]
    return [p[i] for i in sorted(keep)]

rows = []
for f in json.loads((ROOT / "tools/raw/ne.json").read_text(encoding="utf8"))["features"]:
    cc = f["properties"]["ISO_A2_EH"]
    if cc not in WANT:
        continue
    g = f["geometry"]
    for poly in g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]:
        for ring in poly:  # holes too: odd-even counting handles them
            x, y = ring[0][:2]
            if not (-32 < x < 45 and 27 < y < 72):
                continue
            r = thin([tuple(q[:2]) for q in ring])
            if len(r) > 3:
                rows.append(cc + "\t" + " ".join(f"{round(b * 1000)},{round(a * 1000)}" for a, b in r))
(ROOT / "app/src/main/assets/borders.tsv").write_text("\n".join(rows) + "\n", newline="\n")
print(len(rows), "shapes", len({r[:2] for r in rows}), "countries")
