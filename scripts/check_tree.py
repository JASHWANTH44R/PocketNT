#!/usr/bin/env python3
"""Checks the KaliBox repository tree for clean-room and versioning rules."""
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FORBIDDEN_DIRS = ("kernel", "driver", "shell", "setup", "linux", "macos", "site")
FORBIDDEN_EXTS = (".exe", ".dll", ".esd", ".wim", ".iso", ".cab")
OLD_ID = "com.pocketnt.app"


def main():
    bad = []
    for d in FORBIDDEN_DIRS:
        if os.path.exists(os.path.join(ROOT, d)):
            bad.append(f"removed Windows/PocketNT directory still present: {d}")

    for dirpath, dirnames, filenames in os.walk(ROOT):
        dirnames[:] = [x for x in dirnames if x != ".git" and not x.startswith("build")]
        for f in filenames:
            low = f.lower()
            if low.endswith(FORBIDDEN_EXTS):
                bad.append(f"forbidden binary artifact in repo: {os.path.relpath(os.path.join(dirpath, f), ROOT)}")

    manifest = os.path.join(ROOT, "app", "AndroidManifest.xml")
    tree = ET.parse(manifest)
    root = tree.getroot()
    android = "{http://schemas.android.com/apk/res/android}"
    pkg = root.get("package", "")
    ver = root.get(android + "versionName", "")
    vcode = root.get(android + "versionCode", "")
    if pkg == OLD_ID or "pocketnt" in pkg.lower():
        bad.append(f"application ID must not reuse PocketNT: {pkg}")
    if "4" in ver or "4" in vcode:
        bad.append(f"version must not contain digit 4 (per AGENTS.md): versionName={ver}, versionCode={vcode}")

    if bad:
        print("\n".join(bad), file=sys.stderr)
        return 1
    print(f"[tree] ok ({pkg} v{ver} build {vcode})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
