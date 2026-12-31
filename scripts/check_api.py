#!/usr/bin/env python3
"""Finds Android API uses in classes.dex newer than API 29 that are not explicitly guarded."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

OLDEST = 29  # Android 10

# Used only inside explicit Build.VERSION.SDK_INT guards.
GUARDED = {
    "android/os/Environment.isExternalStorageManager()Z",
    "android/provider/Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
    "android/provider/Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION",
    "android/Manifest$permission.POST_NOTIFICATIONS",
    # Present since API 1; android-36 api-versions.xml omits package-private AbstractStringBuilder.
    "java/lang/StringBuilder.setLength(I)V",
}


def main():
    dexdump, versions, dex = sys.argv[1:]
    classes = {}
    for c in ET.parse(versions).getroot().iter("class"):
        since = int(c.get("since", "1").split(".")[0])
        members = {m.get("name"): int(m.get("since", str(since)).split(".")[0]) for m in c if m.tag in ("method", "field")}
        parents = [p.get("name") for p in c if p.tag in ("extends", "implements")]
        classes[c.get("name")] = (since, members, parents)

    def since(cls, member):
        if cls not in classes:
            return None
        own, members, parents = classes[cls]
        found = [max(own, members[member])] if member in members else []
        found += [max(own, s) for s in (since(p, member) for p in parents) if s]
        return min(found, default=None)

    text = subprocess.run([dexdump, "-d", dex], capture_output=True, text=True, check=True).stdout
    used = set(re.findall(r"L([\w/$]+);\.([\w$<>]+):(\S+)", text))
    bad = []
    for cls, name, kind in sorted(used):
        if cls not in classes:
            continue
        s = since(cls, name + kind if kind.startswith("(") else name)
        what = f"{cls}.{name}{kind if kind.startswith('(') else ''}"
        if (s is None or s > OLDEST) and what not in GUARDED:
            bad.append(f"{what}: {'unknown' if s is None else f'only from API {s}'}")
    if bad:
        print("\n".join(bad))
    print(f"[api] {len(used)} uses, {len(bad)} not in API {OLDEST}")
    return bool(bad)


if __name__ == "__main__":
    sys.exit(main())
