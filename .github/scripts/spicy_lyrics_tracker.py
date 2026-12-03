#!/usr/bin/env python3
"""Track Spicy Lyrics stable releases without importing its Spotify extension code."""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path
from typing import Any


def release_record(release: dict[str, Any]) -> dict[str, str]:
    if release.get("draft") is True:
        raise ValueError("Draft releases must not be tracked.")
    if release.get("prerelease") is True:
        raise ValueError("Pre-releases must not be tracked as stable updates.")

    tag = str(release.get("tag_name") or "").strip()
    url = str(release.get("html_url") or "").strip()
    published_at = str(release.get("published_at") or "").strip()
    name = str(release.get("name") or tag).strip()

    if not tag or not published_at:
        raise ValueError("The upstream release is missing tag_name or published_at.")
    if not url.startswith("https://github.com/Spikerko/spicy-lyrics/releases/tag/"):
        raise ValueError("The upstream release URL is not the expected GitHub release page.")

    return {"tag": tag, "name": name or tag, "publishedAt": published_at, "url": url}


def update_tracker(release: dict[str, Any], tracker_path: Path) -> tuple[bool, dict[str, str]]:
    record = release_record(release)
    if not tracker_path.is_file():
        raise FileNotFoundError(f"Tracker file not found: {tracker_path}")

    current = json.loads(tracker_path.read_text(encoding="utf-8"))
    latest = current.get("latestObservedRelease") or {}
    if latest.get("tag") == record["tag"]:
        return False, record

    history = list(current.get("history") or [])
    if not any(item.get("tag") == record["tag"] for item in history):
        history.insert(0, {
            "tag": record["tag"],
            "publishedAt": record["publishedAt"],
            "url": record["url"],
        })

    current["latestObservedRelease"] = record
    current["history"] = history[:20]
    current["schemaVersion"] = 1
    current["upstreamRepository"] = "Spikerko/spicy-lyrics"
    # Observing a release is not the same as finishing its Android review.
    current.setdefault("lastAndroidCompatibilityReviewedRelease", "")

    tracker_path.write_text(
        json.dumps(current, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return True, record


def main() -> int:
    if len(sys.argv) != 3:
        print("Usage: spicy_lyrics_tracker.py <upstream-release.json> <tracker.json>", file=sys.stderr)
        return 2

    release = json.loads(Path(sys.argv[1]).read_text(encoding="utf-8"))
    changed, record = update_tracker(release, Path(sys.argv[2]))

    output_path = os.environ.get("GITHUB_OUTPUT")
    if output_path:
        with Path(output_path).open("a", encoding="utf-8") as output:
            output.write(f"changed={str(changed).lower()}\n")
            output.write(f"tag={record['tag']}\n")
            output.write(f"url={record['url']}\n")

    if changed:
        print(f"New Spicy Lyrics release detected: {record['tag']} ({record['url']})")
    else:
        print(f"No new Spicy Lyrics release. Latest observed tag is {record['tag']}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
