"""Puts the version in this folder on GitHub, where every phone finds it. Run it from main."""
import subprocess, sys
from check_release import ROOT, check, git

REPO = "DiveDevil-oss/Inferni-Radar"

def gh(*a):
    return subprocess.run(["gh", *a, "--repo", REPO], cwd=ROOT, capture_output=True, text=True, encoding="utf8")

def main():
    if git("branch", "--show-current") != "main":
        sys.exit("Go to main first")
    version, notes, apk = check()
    if gh("release", "view", f"v{version}").returncode == 0:
        sys.exit(f"{version} is already released")
    git("push", "origin", "main")
    # The app must see the release and its file at the same moment, so it stays a draft until the file is there.
    for step in (("release", "create", f"v{version}", str(apk), "--draft", "--target", git("rev-parse", "HEAD"),
                  "--title", f"Inferni Radar {version}", "--notes", notes),
                 ("release", "edit", f"v{version}", "--draft=false", "--latest")):
        r = gh(*step)
        if r.returncode:
            sys.exit(r.stderr)
    print(f"{version} is live: https://github.com/{REPO}/releases/tag/v{version}")

if __name__ == "__main__":
    main()
