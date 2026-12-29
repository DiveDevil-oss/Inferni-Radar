"""Puts the speed limit file on GitHub, where phones fetch it about monthly. Build it first:
python tools/build_limits.py
python tools/publish_limits.py
It is a pre-release with a fixed tag, so it is never the "latest" release that the app updates itself from."""
import sys, time
from build_limits import OUT
from release import gh

TAG = "speed-limits"
NOTES = """The UK speed limit file that Inferni Radar downloads. It is not the app: get that from the latest release.

Made from map data © OpenStreetMap contributors, under the Open Database Licence (ODbL), openstreetmap.org/copyright."""

def main():
    if not OUT.exists() or OUT.read_bytes()[:4] != b"IRL1":
        sys.exit("Build it first: python tools/build_limits.py")
    if OUT.stat().st_size < 3_000_000 or time.time() - OUT.stat().st_mtime > 7 * 86400:
        sys.exit("The file is too small or old. Build it again.")
    if gh("release", "view", TAG).returncode:
        r = gh("release", "create", TAG, str(OUT), "--prerelease", "--latest=false", "--title", "Speed limit data (UK)", "--notes", NOTES)
    else:
        r = gh("release", "upload", TAG, str(OUT), "--clobber")
    if r.returncode:
        sys.exit(r.stderr)
    latest = gh("release", "view", "--json", "tagName", "--jq", ".tagName").stdout.strip()
    if latest == TAG:
        sys.exit("WRONG: the data is now the latest release. App updates are broken until that is fixed.")
    print(f"published, map of {OUT.read_bytes()[4:14].decode()}. Latest release is still {latest}.")

if __name__ == "__main__":
    main()
