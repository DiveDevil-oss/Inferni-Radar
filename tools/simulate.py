"""Drives the pretend phone along a real road, through the phone's own GPS.
python tools/simulate.py [mph] [seconds] [start metres] [road file]"""
import os, math, subprocess, sys, time
from pathlib import Path
ADB = os.path.join(os.environ.get("ANDROID_HOME", "E:/Android/sdk"), "platform-tools", "adb")
mph, secs, start = (float(a) for a in (sys.argv[1:4] + ["34", "60", "0"][len(sys.argv[1:4]):]))
root = Path(__file__).parent.parent
road = Path(sys.argv[4]) if len(sys.argv) > 4 else root / "app/src/main/assets/demo.txt"
pts = [tuple(map(float, l.split(","))) for l in road.read_text().split()]
def dist(a, b): return math.hypot((b[0] - a[0]) * 110540, (b[1] - a[1]) * 111320 * math.cos(math.radians(a[0])))
v = mph * .44704
t0 = time.time()
while time.time() - t0 < secs:
    want, i = start + (time.time() - t0) * v, 0
    while i < len(pts) - 2 and want > dist(pts[i], pts[i + 1]):
        want -= dist(pts[i], pts[i + 1]); i += 1
    a, b = pts[i], pts[i + 1]
    f = min(1, want / max(.1, dist(a, b)))
    head = math.degrees(math.atan2((b[1] - a[1]) * math.cos(math.radians(a[0])), b[0] - a[0])) % 360
    subprocess.run([ADB, "-e", "emu", "geo", "fix", f"{a[1] + (b[1] - a[1]) * f:.6f}", f"{a[0] + (b[0] - a[0]) * f:.6f}",
                    "50", "9", f"{mph * .868976:.1f}", f"{head:.0f}"], capture_output=True)
    time.sleep(1)
