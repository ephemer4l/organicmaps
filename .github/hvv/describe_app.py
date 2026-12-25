#!/usr/bin/env python3
"""Describes an APK for the app's updater.

Usage: describe_app.py APK COMMIT CHANGES DIRECTORY

CHANGES is a file with the first line of every commit since the last build that was published, oldest first. The
directory gets a copy of the APK named after its version, hvv-app.json with what the updater has to know about it, and
notes.md with the text of the release.
"""

import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys

MAX_CHANGES = 12


def version_of(tool):
    return [int(number) for number in re.findall(r"\d+", os.path.basename(os.path.dirname(tool)))]


def read_badging(apk):
    """What the manifest inside of the APK says about its version."""
    tools = glob.glob(os.path.join(os.environ["ANDROID_HOME"], "build-tools", "*", "aapt2"))
    text = subprocess.run(
        [max(tools, key=version_of), "dump", "badging", apk], check=True, capture_output=True, text=True
    ).stdout
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", text, re.M)
    # Older tools call it sdkVersion.
    min_sdk = re.search(r"^(?:minSdkVersion|sdkVersion):'(\d+)'", text, re.M)
    return package[1], int(package[2]), package[3], int(min_sdk[1])


def main():
    apk, commit, changes_file, directory = sys.argv[1:]
    _, code, name, min_sdk = read_badging(apk)
    with open(changes_file, encoding="utf-8") as file:
        changes = [line.strip() for line in file if line.strip() and not line.startswith("Merge ")]
    changes = changes[::-1][:MAX_CHANGES]
    file_name = f"organicmaps-hvv-{code}.apk"
    with open(apk, "rb") as file:
        content = file.read()
    os.makedirs(directory, exist_ok=True)
    shutil.copyfile(apk, os.path.join(directory, file_name))
    info = {
        "version_code": code,
        "version_name": name,
        "min_sdk": min_sdk,
        "file": file_name,
        "size": len(content),
        "sha256": hashlib.sha256(content).hexdigest(),
        "commit": commit,
        "news": changes,
    }
    with open(os.path.join(directory, "hvv-app.json"), "w", encoding="utf-8") as file:
        json.dump(info, file, indent=2, ensure_ascii=False)
        file.write("\n")
    with open(os.path.join(directory, "notes.md"), "w", encoding="utf-8") as file:
        file.write(f"Version {name}, for arm64 phones. The app looks here for updates of itself once a day.\n")
        if changes:
            file.write("\nWhat has changed:\n\n" + "".join(f"- {change}\n" for change in changes))
    print(f"{file_name}: {len(content)} bytes, {len(changes)} changes")


if __name__ == "__main__":
    main()
