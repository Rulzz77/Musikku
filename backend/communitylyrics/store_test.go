package communitylyrics

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const validTTML = `<?xml version="1.0" encoding="UTF-8"?>
<tt xmlns="http://www.w3.org/ns/ttml">
  <body><div>
    <p begin="1.0" end="2.0">
      <span begin="1.0" end="1.5">shared </span><span begin="1.5" end="2.0">lyrics</span>
    </p>
  </div></body>
</tt>`

func TestValidateTTMLAcceptsClockAndUnitTimeFormats(t *testing.T) {
	for _, begin := range []string{"1.25", "1.25s", "1250ms", "1:02.5", "1:02:03.4"} {
		document := strings.Replace(validTTML, "begin=\"1.0\"", "begin=\""+begin+"\"", 1)
		if !ValidateTTML(document) {
			t.Errorf("valid TTML begin time %q was rejected", begin)
		}
	}
}

func TestPutGetAndReopenPreservesCommunityTTML(t *testing.T) {
	root := t.TempDir()
	store, err := NewStore(root, 10)
	if err != nil {
		t.Fatal(err)
	}
	created, saved, err := store.Put("video_123", "Shared Song", validTTML)
	if err != nil || !created {
		t.Fatalf("Put = created %v, err %v", created, err)
	}
	if saved.TrackID != "video_123" || saved.Title != "Shared Song" || saved.SHA256 == "" {
		t.Fatalf("unexpected saved document: %#v", saved)
	}

	reopened, err := NewStore(root, 10)
	if err != nil {
		t.Fatal(err)
	}
	got, err := reopened.Get("video_123")
	if err != nil {
		t.Fatal(err)
	}
	if got.TTML != validTTML || got.SHA256 != saved.SHA256 {
		t.Fatal("reopened store did not preserve the original TTML")
	}
}

func TestPutIsIdempotentAndNeverOverwritesDifferentTTML(t *testing.T) {
	store, err := NewStore(t.TempDir(), 10)
	if err != nil {
		t.Fatal(err)
	}
	if created, _, err := store.Put("track-1", "Song", validTTML); err != nil || !created {
		t.Fatalf("first Put = %v, %v", created, err)
	}
	if created, _, err := store.Put("track-1", "Song", validTTML); err != nil || created {
		t.Fatalf("identical retry = %v, %v; want idempotent success", created, err)
	}

	changed := strings.Replace(validTTML, "shared ", "different ", 1)
	if _, _, err := store.Put("track-1", "Song", changed); !errors.Is(err, ErrConflict) {
		t.Fatalf("different contribution error = %v, want ErrConflict", err)
	}
	got, err := store.Get("track-1")
	if err != nil {
		t.Fatal(err)
	}
	if got.TTML != validTTML {
		t.Fatal("a later contribution replaced the original")
	}
}

func TestRejectsInvalidTrackIDsAndUnsafeOrUntimedDocuments(t *testing.T) {
	for _, id := range []string{"", "../outside", "two words", strings.Repeat("a", 129)} {
		if ValidateTrackID(id) {
			t.Errorf("track ID %q unexpectedly valid", id)
		}
	}
	if !ValidateTrackID("youtube:abc_123-xy") {
		t.Fatal("valid opaque track ID rejected")
	}
	for _, value := range []string{
		"",
		"<not-ttml/>",
		"<tt><body><div><p>untimed words</p></div></body></tt>",
		strings.ReplaceAll(strings.ReplaceAll(validTTML, "begin=\"1.0\"", "begin=\"not-a-time\""), "begin=\"1.5\"", "begin=\"not-a-time\""),
		"<!DOCTYPE tt [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><tt/>",
		validTTML + strings.Repeat(" ", MaxTTMLBytes),
	} {
		if ValidateTTML(value) {
			t.Errorf("invalid TTML unexpectedly accepted: %q", value[:min(len(value), 80)])
		}
	}
}

func TestCapacityAndDisabledStore(t *testing.T) {
	disabled, err := NewStore("", 10)
	if err != nil || disabled != nil {
		t.Fatalf("blank path should disable storage, got %#v, %v", disabled, err)
	}
	if _, _, err := disabled.Put("track", "Song", validTTML); err == nil {
		t.Fatal("disabled store accepted an upload")
	}

	root := t.TempDir()
	store, err := NewStore(root, 1)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := store.Put("first", "One", validTTML); err != nil {
		t.Fatal(err)
	}
	second := strings.Replace(validTTML, "shared ", "second ", 1)
	if _, _, err := store.Put("second", "Two", second); !errors.Is(err, ErrCapacity) {
		t.Fatalf("second upload error = %v, want ErrCapacity", err)
	}
}

func TestStoredDocumentDoesNotExposeTrackIDAsAFilePath(t *testing.T) {
	root := t.TempDir()
	store, err := NewStore(root, 10)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := store.Put("opaque-track-id", "Song", validTTML); err != nil {
		t.Fatal(err)
	}
	entries, err := os.ReadDir(root)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 1 || filepath.Ext(entries[0].Name()) != ".json" ||
		strings.Contains(entries[0].Name(), "opaque-track-id") {
		t.Fatalf("unexpected storage filenames: %#v", entries)
	}
}


func TestSubmitApprovalAndCorrectionHistory(t *testing.T) {
	store, err := NewStore(t.TempDir(), 20)
	if err != nil {
		t.Fatal(err)
	}

	first, err := store.Submit("track-review-1", "Review Song", validTTML)
	if err != nil {
		t.Fatal(err)
	}
	if first.ID == "" || first.SHA256 != first.ID {
		t.Fatalf("unexpected submission receipt: %#v", first)
	}
	if _, err := store.Get("track-review-1"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("unapproved submission became public: %v", err)
	}
	pending, err := store.Pending(10)
	if err != nil || len(pending) != 1 || pending[0].ID != first.ID {
		t.Fatalf("Pending = %#v, err %v", pending, err)
	}
	if _, err := store.Submit("track-review-1", "Review Song", validTTML); !errors.Is(err, ErrAlreadyPending) {
		t.Fatalf("identical retry error = %v, want ErrAlreadyPending", err)
	}

	published, err := store.Approve("track-review-1", first.ID)
	if err != nil || published.TTML != validTTML {
		t.Fatalf("Approve first version = %#v, err %v", published, err)
	}
	changed := strings.Replace(validTTML, "shared ", "corrected ", 1)
	correction, err := store.Submit("track-review-1", "Review Song", changed)
	if err != nil {
		t.Fatal(err)
	}
	stillPublished, err := store.Get("track-review-1")
	if err != nil || stillPublished.TTML != validTTML {
		t.Fatalf("correction changed public lyrics before approval: %#v, err %v", stillPublished, err)
	}

	revised, err := store.Approve("track-review-1", correction.ID)
	if err != nil || revised.TTML != changed {
		t.Fatalf("Approve correction = %#v, err %v", revised, err)
	}
	history := store.historyPath("track-review-1", published.SHA256)
	if _, err := os.Stat(history); err != nil {
		t.Fatalf("previous public version was not retained in history: %v", err)
	}
	latest, err := store.Get("track-review-1")
	if err != nil || latest.TTML != changed {
		t.Fatalf("Get after correction = %#v, err %v", latest, err)
	}
	if pending, err := store.Pending(10); err != nil || len(pending) != 0 {
		t.Fatalf("pending queue after approvals = %#v, err %v", pending, err)
	}
}

func TestRejectDoesNotChangePublishedLyrics(t *testing.T) {
	store, err := NewStore(t.TempDir(), 20)
	if err != nil {
		t.Fatal(err)
	}
	first, err := store.Submit("track-review-2", "Song", validTTML)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := store.Approve("track-review-2", first.ID); err != nil {
		t.Fatal(err)
	}

	changed := strings.Replace(validTTML, "shared ", "wrong ", 1)
	candidate, err := store.Submit("track-review-2", "Song", changed)
	if err != nil {
		t.Fatal(err)
	}
	if err := store.Reject("track-review-2", candidate.ID); err != nil {
		t.Fatal(err)
	}
	got, err := store.Get("track-review-2")
	if err != nil || got.TTML != validTTML {
		t.Fatalf("rejection changed the public version: %#v, err %v", got, err)
	}
	if err := store.Reject("track-review-2", candidate.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("rejecting a missing candidate = %v, want ErrNotFound", err)
	}
}
