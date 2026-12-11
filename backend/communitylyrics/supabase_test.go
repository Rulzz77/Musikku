package communitylyrics

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSupabaseStoreUsesSecretOnlyOnApikeyAndPersistsReviewFlow(t *testing.T) {
	sum := sha256.Sum256([]byte(validTTML))
	hash := hex.EncodeToString(sum[:])
	document := Document{TrackID: "track-remote-1", Title: "Remote Song", TTML: validTTML, SHA256: hash}
	submission := Submission{ID: hash, TrackID: document.TrackID, Title: document.Title, TTML: validTTML, SHA256: hash}

	var calls []string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if got := r.Header.Get("apikey"); got != "sb_secret_test_only" {
			t.Errorf("apikey = %q, want Supabase secret key", got)
		}
		if got := r.Header.Get("Authorization"); got != "" {
			t.Errorf("new secret key must not be sent as a JWT bearer token: %q", got)
		}
		if r.Method != http.MethodPost {
			t.Errorf("method = %s, want POST", r.Method)
		}
		function := strings.TrimPrefix(r.URL.Path, "/rest/v1/rpc/")
		calls = append(calls, function)
		switch function {
		case "get_community_lyrics":
			_ = json.NewEncoder(w).Encode(document)
		case "submit_community_lyrics":
			_ = json.NewEncoder(w).Encode(map[string]any{"status": "pending", "submission": submission})
		case "list_pending_community_lyrics":
			_ = json.NewEncoder(w).Encode([]Submission{submission})
		case "approve_community_lyrics":
			_ = json.NewEncoder(w).Encode(document)
		case "reject_community_lyrics":
			_ = json.NewEncoder(w).Encode(true)
		default:
			http.Error(w, "unknown RPC", http.StatusNotFound)
		}
	}))
	defer server.Close()

	store, err := NewSupabaseStore(server.URL, "sb_secret_test_only", 5000)
	if err != nil {
		t.Fatal(err)
	}
	store.supabase.client = server.Client()

	got, err := store.Get(document.TrackID)
	if err != nil || got.SHA256 != hash {
		t.Fatalf("Get = %#v, err %v", got, err)
	}
	queued, err := store.Submit(document.TrackID, document.Title, validTTML)
	if err != nil || queued.ID != hash {
		t.Fatalf("Submit = %#v, err %v", queued, err)
	}
	pending, err := store.Pending(10)
	if err != nil || len(pending) != 1 || pending[0].ID != hash {
		t.Fatalf("Pending = %#v, err %v", pending, err)
	}
	approved, err := store.Approve(document.TrackID, hash)
	if err != nil || approved.SHA256 != hash {
		t.Fatalf("Approve = %#v, err %v", approved, err)
	}
	if err := store.Reject(document.TrackID, hash); err != nil {
		t.Fatalf("Reject: %v", err)
	}

	want := []string{"get_community_lyrics", "submit_community_lyrics", "list_pending_community_lyrics", "approve_community_lyrics", "reject_community_lyrics"}
	if fmt.Sprint(calls) != fmt.Sprint(want) {
		t.Fatalf("RPC calls = %v, want %v", calls, want)
	}
}

func TestNewSupabaseStoreRejectsUnsafeCredentialsAndURLs(t *testing.T) {
	if _, err := NewSupabaseStore("https://project.supabase.co", "sb_publishable_not_secret", 10); err == nil {
		t.Fatal("publishable key must not be accepted for backend storage")
	}
	if _, err := NewSupabaseStore("http://example.com", "sb_secret_valid", 10); err == nil {
		t.Fatal("non-TLS remote Supabase URL must be rejected")
	}
	if _, err := NewSupabaseStore("https://project.supabase.co", "", 10); err == nil {
		t.Fatal("empty secret must be rejected")
	}
}
