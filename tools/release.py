"""Package the signed APK's GitHub-compatible fallback feed. No GitHub token needed."""

import hashlib
import json
import os
import re
from pathlib import Path


def main():
    tag = os.environ["GITHUB_REF_NAME"]
    repo = os.environ["GITHUB_REPOSITORY"]
    if not re.fullmatch(r"v(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})", tag):
        raise ValueError("Expected vMAJOR.MINOR.PATCH")
    major, minor, patch = map(int, tag[1:].split("."))
    code = major * 1_000_000 + minor * 1_000 + patch
    metadata = json.loads(Path("app/build/outputs/apk/release/output-metadata.json").read_text(encoding="utf-8"))
    build, = metadata["elements"]
    if (metadata["applicationId"] != "ru.boboba.ryad" or build["versionName"] != tag[1:]
            or build["versionCode"] != code or not 0 < code < 2_100_000_000):
        raise ValueError("APK version or package does not match the release")

    apk = Path(f"ryad-{tag}.apk")
    size = apk.stat().st_size
    if not 0 < size <= 16 * 1024 * 1024:
        raise ValueError("Unexpected APK size")
    sha = hashlib.sha256(apk.read_bytes()).hexdigest()
    asset = {
        "name": apk.name,
        "state": "uploaded",
        "size": size,
        "digest": f"sha256:{sha}",
        "browser_download_url": f"https://github.com/{repo}/releases/download/{tag}/{apk.name}",
    }
    feed = {"tag_name": tag, "draft": False, "prerelease": False, "assets": [asset]}
    Path("ryad-update.json").write_text(json.dumps(feed, indent=2) + "\n", encoding="utf-8")
    Path(f"{apk}.sha256").write_text(f"{sha}  {apk.name}\n", encoding="ascii", newline="\n")


if __name__ == "__main__":
    main()
