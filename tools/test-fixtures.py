"""Fetch the independently distributed packages used by the optional integration tests."""
import argparse
import hashlib
from pathlib import Path
import urllib.request

parser = argparse.ArgumentParser()
parser.add_argument("directory", type=Path)
directory = parser.parse_args().directory
directory.mkdir(parents=True, exist_ok=True)
fixtures = [
    ("stock.fwsc", "https://raw.githubusercontent.com/m-vave/fm1_open/b178ac43c25f010c60a878056fb5331fe693fd62/sdk/firmware/FM-1_015.fwsc", "db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a"),
    ("stock016.fwsc", "https://yms-file-store.oss-cn-hongkong.aliyuncs.com/software/firmware/FM-1.fwsc", "d017fb65e70aca97ee29d944470c3515a74581df5c0576bf70de917c7b2b61d5"),
    ("Felucca.fwsc", "https://api.github.com/repos/hugelton/Felucca/releases/assets/800634112", "fdc33af18a8af69a5c4a490afe94e116a5b486608ebb0a17ecb6e539ee3c4ebe"),
]
for filename, url, digest in fixtures:
    request = urllib.request.Request(url, headers={"User-Agent": "jukebox-fm1/1.0", "Accept": "application/octet-stream"})
    with urllib.request.urlopen(request, timeout=30) as response:
        data = response.read(4 * 1024 * 1024 + 1)
    if hashlib.sha256(data).hexdigest() != digest:
        raise SystemExit(f"Unexpected package bytes for {filename}")
    (directory / filename).write_bytes(data)
print(directory.resolve())
