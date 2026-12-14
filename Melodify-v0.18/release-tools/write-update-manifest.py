"""Write stable-release metadata from a built APK without reading any signing secrets."""
import argparse
import json
from pathlib import Path
import re
import subprocess

p = argparse.ArgumentParser()
p.add_argument("--aapt", required=True)
p.add_argument("apk", type=Path)
p.add_argument("--output", type=Path, default=Path("melodify-update.json"))
a = p.parse_args()
if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._+-]+\.apk", a.apk.name):
    p.error("Use an APK filename containing only simple letters, numbers and punctuation.")
badging = subprocess.check_output([a.aapt, "dump", "badging", str(a.apk)], text=True)
identity = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)'", badging, re.M)
minimum = re.search(r"^(?:minSdkVersion|sdkVersion):'([0-9]+)'", badging, re.M)
native = re.search(r"^native-code:(.+)$", badging, re.M)
if not identity or not minimum or not native:
    p.error("APK must have a numeric version, minimum Android SDK and at least one native ABI.")
abis = re.findall(r"'([^']+)'", native[1])
if not abis:
    p.error("No supported ABIs found.")
result = {"schema": 1, "apks": [
    {"packageName": identity[1], "versionCode": int(identity[2]), "minSdk": int(minimum[1]),
     "abi": abi, "name": a.apk.name} for abi in abis
]}
a.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
