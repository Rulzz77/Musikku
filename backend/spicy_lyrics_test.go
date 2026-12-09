package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/rulzz77/musikku/backend/config"
)

func TestSpicyLyricsProxyUsesExactMatchAndKeepsKeyServerSide(t *testing.T) {
	const trackID = "4PTG3Z6ehGkBFwjybzWkR8"
	upstreamCalls := 0
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		upstreamCalls++
		if got := r.Header.Get("Authorization"); got != "Bearer sl_sk_test" {
			t.Errorf("upstream Authorization = %q, want server secret bearer", got)
		}
		switch r.URL.Path {
		case "/v1/tracks/search":
			if r.URL.Query().Get("title") != "Track title" ||
				r.URL.Query().Get("artist") != "Artist name" ||
				r.URL.Query().Get("album") != "Album name" ||
				r.URL.Query().Get("duration") != "213.573" ||
				r.URL.Query().Get("limit") != "1" {
				t.Errorf("unexpected exact-match search query: %v", r.URL.Query())
			}
			w.Header().Set("Content-Type", "application/json")
			_, _ = fmt.Fprintf(w, `{"Status":200,"Body":{"results":[{"id":%q,"tier":"exact"}]}}`, trackID)
		case "/v1/lyrics/" + trackID:
			w.Header().Set("Content-Type", "application/json")
			_, _ = w.Write([]byte(`{"Status":200,"Body":{"source":"spicy_lyrics","Type":"Syllable","Content":[]}}`))
		default:
			t.Errorf("unexpected upstream path %q", r.URL.Path)
			http.NotFound(w, r)
		}
	}))
	defer upstream.Close()

	oldKey, oldBase, oldClient := config.SpicyLyricsSecretKey, spicyLyricsAPIBaseURL, spicyLyricsHTTPClient
	config.SpicyLyricsSecretKey = "sl_sk_test"
	spicyLyricsAPIBaseURL = upstream.URL
	spicyLyricsHTTPClient = upstream.Client()
	t.Cleanup(func() {
		config.SpicyLyricsSecretKey = oldKey
		spicyLyricsAPIBaseURL = oldBase
		spicyLyricsHTTPClient = oldClient
	})
	spicyLyricsReadLimiter = newIPRateLimiter(time.Minute, 10, 10)

	server := setupTestServer()
	defer server.Close()
	request, _ := http.NewRequest(http.MethodGet, server.URL+"/api/spicy-lyrics?title=Track%20title&artist=Artist%20name&album=Album%20name&duration=213.573", nil)
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		t.Fatalf("proxy status = %d, want 200", response.StatusCode)
	}
	if response.Header.Get("Cache-Control") != "no-store" {
		t.Fatalf("Cache-Control = %q, want no-store", response.Header.Get("Cache-Control"))
	}
	if upstreamCalls != 2 {
		t.Fatalf("upstream calls = %d, want search + lyrics", upstreamCalls)
	}
}

func TestSpicyLyricsProxyRejectsNonExactMatches(t *testing.T) {
	calledForLyrics := false
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/v1/lyrics/4PTG3Z6ehGkBFwjybzWkR8" {
			calledForLyrics = true
		}
		_, _ = w.Write([]byte(`{"Status":200,"Body":{"results":[{"id":"4PTG3Z6ehGkBFwjybzWkR8","tier":"likely"}]}}`))
	}))
	defer upstream.Close()

	oldKey, oldBase, oldClient := config.SpicyLyricsSecretKey, spicyLyricsAPIBaseURL, spicyLyricsHTTPClient
	config.SpicyLyricsSecretKey = "sl_sk_test"
	spicyLyricsAPIBaseURL = upstream.URL
	spicyLyricsHTTPClient = upstream.Client()
	t.Cleanup(func() {
		config.SpicyLyricsSecretKey = oldKey
		spicyLyricsAPIBaseURL = oldBase
		spicyLyricsHTTPClient = oldClient
	})

	server := setupTestServer()
	defer server.Close()
	response, err := http.Get(server.URL + "/api/spicy-lyrics?title=Track&artist=Artist&duration=200")
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusNotFound {
		t.Fatalf("proxy status = %d, want 404 for a non-exact match", response.StatusCode)
	}
	if calledForLyrics {
		t.Fatal("lyrics endpoint was called for an untrusted match tier")
	}
}

func TestSpicyLyricsProxyRequiresServerSecret(t *testing.T) {
	oldKey := config.SpicyLyricsSecretKey
	config.SpicyLyricsSecretKey = ""
	t.Cleanup(func() { config.SpicyLyricsSecretKey = oldKey })

	server := setupTestServer()
	defer server.Close()
	response, err := http.Get(server.URL + "/api/spicy-lyrics?title=Track&artist=Artist&duration=200")
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("proxy status = %d, want 503 with no configured server key", response.StatusCode)
	}
}

func TestSpicyLyricsProxyValidatesTrackMetadata(t *testing.T) {
	oldKey := config.SpicyLyricsSecretKey
	config.SpicyLyricsSecretKey = "sl_sk_test"
	t.Cleanup(func() { config.SpicyLyricsSecretKey = oldKey })

	server := setupTestServer()
	defer server.Close()
	response, err := http.Get(server.URL + "/api/spicy-lyrics?title=Track&duration=0")
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusUnprocessableEntity {
		t.Fatalf("proxy status = %d, want 422 for invalid duration", response.StatusCode)
	}
}
