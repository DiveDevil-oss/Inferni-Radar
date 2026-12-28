"""Makes assets/cameras_XX.tsv from OpenStreetMap (ODbL). The work is done by Builder.kt, as on the phone.
python tools/build_cameras.py          download every country, then build
python tools/build_cameras.py PL GB    download only these, then build all that are downloaded
python tools/build_cameras.py --local  build from the last downloads"""
import os, re, subprocess, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if "--local" not in sys.argv:
    if subprocess.run([sys.executable, str(ROOT / "tools/fetch.py"), *sys.argv[1:]]).returncode:
        sys.exit("Some countries did not download. Run again for those.")
env = {**os.environ, "RADAR_BUILD": "1", "JAVA_HOME": os.environ.get("JAVA_HOME", "E:/Android/jdk/jdk-21.0.13.1+2")}
r = subprocess.run([str(ROOT / "gradlew.bat"), "testDebugUnitTest", "--rerun", "--tests", "*BuildData*"], cwd=ROOT, env=env, capture_output=True, text=True)
for x in (ROOT / "app/build/test-results").rglob("*BuildData.xml"):
    print(*re.findall("built:.*", x.read_text()), sep="\n")
if r.returncode:
    sys.exit((r.stdout + r.stderr)[-3000:])
