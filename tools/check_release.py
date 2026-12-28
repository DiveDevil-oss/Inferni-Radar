"""Gets a release ready: tests, build, signature, version and notes. Publishes nothing."""
import hashlib, os, re, shutil, subprocess, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JAVA = os.environ.get("JAVA_HOME", "E:/Android/jdk/jdk-21.0.13.1+2")
SDK = Path(os.environ.get("ANDROID_HOME", "E:/Android/sdk"))
# The public half of the signing key. Phones refuse an update signed with anything else.
CERT = "102bfdb79a906d582edcf0fa2aae7ab58c5de780575d36e62b4f1dc14ac19fdb"

def git(*a):
    return subprocess.run(["git", *a], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()

def check():
    """Returns version, notes and the APK, or stops with the reason."""
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf8")
    version = re.search(r'versionName = "([\d.]+)"', gradle)[1]
    code = int(re.search(r"versionCode = (\d+)", gradle)[1])
    log = (ROOT / "CHANGELOG.md").read_text(encoding="utf8")
    notes = re.search(rf"^## {re.escape(version)}\n(.*?)(?=^## |\Z)", log, re.M | re.S)
    if not notes:
        sys.exit(f"CHANGELOG.md has nothing for {version}")
    if git("status", "--porcelain"):
        sys.exit("There are changes that are not committed")
    private = [f for f in git("ls-files").splitlines() if re.search(r"\.jks$|\.apk$|keystore\.properties|local\.", f)]
    if private:
        sys.exit(f"These must not be in git: {private}")
    env = {**os.environ, "JAVA_HOME": JAVA}
    gradlew = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    if subprocess.run([gradlew, "-q", "testDebugUnitTest", "assembleRelease"], cwd=ROOT, env=env).returncode:
        sys.exit("Tests or build failed")
    built = ROOT / "app/build/outputs/apk/release/app-release.apk"
    tools = sorted((SDK / "build-tools").iterdir())[-1]
    signed = subprocess.run([f"{JAVA}/bin/java", "-jar", str(tools / "lib/apksigner.jar"), "verify", "--print-certs", str(built)],
                            capture_output=True, text=True)
    if signed.returncode or CERT not in signed.stdout:
        sys.exit("Not signed with the release key")
    info = subprocess.run([str(tools / "aapt2"), "dump", "badging", str(built)], capture_output=True, text=True, encoding="utf8").stdout
    if f"versionCode='{code}' versionName='{version}'" not in info or "application-debuggable" in info:
        sys.exit("The built app has the wrong version, or is a test build")
    apk = ROOT / f"InferniRadar-{version}.apk"
    shutil.copyfile(built, apk)
    return version, notes[1].strip(), apk

if __name__ == "__main__":
    v, n, a = check()
    print(f"{v} is ready: {a.name}, {a.stat().st_size / 1e6:.1f} MB, sha256 {hashlib.sha256(a.read_bytes()).hexdigest()}\n\n{n}")
