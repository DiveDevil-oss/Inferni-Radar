"""Downloads the OpenStreetMap camera data, one country at a time. python tools/fetch.py [PL IT ...]"""
import gzip, sys, time, urllib.error, urllib.parse, urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# Not DE, FR, CH: camera warnings are banned or limited there (see Countries.kt), so the app never has their cameras.
ALL = "GB PL IE MT EE LV LT DK CY BG SK SI PT RO GR HU NL FI HR AT CZ LU BE SE ES IT".split()

def fetch(cc):
    out = ROOT / f"tools/raw/osm_{cc}.json"
    q = (ROOT / "app/src/main/res/raw/cameras_query.txt").read_text().replace("COUNTRY", cc)
    for wait in (0, 30, 60, 120):
        time.sleep(wait)
        t = time.time()
        try:
            req = urllib.request.Request("https://overpass-api.de/api/interpreter", urllib.parse.urlencode({"data": q}).encode(),
                                         {"User-Agent": "speedcam-dataset-builder/1.0", "Accept-Encoding": "gzip"})
            with urllib.request.urlopen(req, timeout=650) as r:
                body = r.read()
                if r.headers.get("Content-Encoding") == "gzip":
                    body = gzip.decompress(body)
            if b'"remark"' in body[-2000:]:
                raise OSError(body[-300:])
            out.write_bytes(body)
            print(cc, len(body) // 1000000, "MB", round(time.time() - t), "s", flush=True)
            return True
        except (urllib.error.URLError, OSError) as e:
            print(cc, "failed:", str(e)[:150], flush=True)
    return False

if __name__ == "__main__":
    bad = []
    for cc in sys.argv[1:] or ALL:
        if not fetch(cc):
            bad.append(cc)
        time.sleep(3)
    print("done", "missing " + " ".join(bad) if bad else "all")
    sys.exit(bool(bad))
