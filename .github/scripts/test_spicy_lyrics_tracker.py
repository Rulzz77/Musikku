import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from spicy_lyrics_tracker import update_tracker


class SpicyLyricsTrackerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.path = Path(self.temp.name) / "tracker.json"
        self.path.write_text(json.dumps({
            "schemaVersion": 1,
            "upstreamRepository": "Spikerko/spicy-lyrics",
            "latestObservedRelease": {
                "tag": "6.6.10",
                "name": "6.6.10",
                "publishedAt": "2026-12-02T16:22:41Z",
                "url": "https://github.com/Spikerko/spicy-lyrics/releases/tag/6.6.10",
            },
            "lastAndroidCompatibilityReviewedRelease": "6.6.10",
            "history": [{"tag": "6.6.10"}],
        }), encoding="utf-8")

    def tearDown(self):
        self.temp.cleanup()

    def release(self, tag="6.7.0", draft=False, prerelease=False):
        return {
            "tag_name": tag,
            "name": tag,
            "published_at": "2026-12-04T10:00:00Z",
            "html_url": f"https://github.com/Spikerko/spicy-lyrics/releases/tag/{tag}",
            "draft": draft,
            "prerelease": prerelease,
        }

    def test_same_release_does_not_rewrite_tracker(self):
        before = self.path.read_text(encoding="utf-8")
        changed, record = update_tracker(self.release("6.6.10"), self.path)
        self.assertFalse(changed)
        self.assertEqual("6.6.10", record["tag"])
        self.assertEqual(before, self.path.read_text(encoding="utf-8"))

    def test_new_release_updates_observed_but_not_reviewed_version(self):
        changed, record = update_tracker(self.release(), self.path)
        self.assertTrue(changed)
        self.assertEqual("6.7.0", record["tag"])
        tracker = json.loads(self.path.read_text(encoding="utf-8"))
        self.assertEqual("6.7.0", tracker["latestObservedRelease"]["tag"])
        self.assertEqual("6.6.10", tracker["lastAndroidCompatibilityReviewedRelease"])
        self.assertEqual("6.7.0", tracker["history"][0]["tag"])

    def test_draft_release_is_rejected(self):
        with self.assertRaises(ValueError):
            update_tracker(self.release(draft=True), self.path)

    def test_prerelease_is_rejected(self):
        with self.assertRaises(ValueError):
            update_tracker(self.release(prerelease=True), self.path)

    def test_unexpected_release_host_is_rejected(self):
        release = self.release()
        release["html_url"] = "https://example.com/release"
        with self.assertRaises(ValueError):
            update_tracker(release, self.path)


if __name__ == "__main__":
    unittest.main()
