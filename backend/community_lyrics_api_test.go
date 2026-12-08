package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/rulzz77/musikku/backend/communitylyrics"
)

const apiTestTTML = `<tt xmlns="http://www.w3.org/ns/ttml"><body><div>
<p begin="1.0" end="2.0"><span begin="1.0">community lyrics</span></p>
</div></body></tt>`

func TestCommunityLyricsAPIStoresAndServesWithoutOverwriting(t *testing.T) {
	server := setupTestServer()
	defer server.Close()

	previousStore := communityLyricsStore
	defer func() { communityLyricsStore = previousStore }()
	store, err := communitylyrics.NewStore(t.TempDir(), 10)
	if err != nil {
		t.Fatal(err)
	}
	communityLyricsStore = store
	communityLyricsReadLimiter = newIPRateLimiter(time.Minute, 100, 10)
	communityLyricsUploadLimiter = newIPRateLimiter(time.Minute, 100, 10)

	upload := func(ttml string) *http.Response {
		body, _ := json.Marshal(communityLyricsUpload{Title: "Song", TTML: ttml})
		req, _ := http.NewRequest(http.MethodPost, server.URL+"/api/community-lyrics/video_123", bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		res, requestErr := http.DefaultClient.Do(req)
		if requestErr != nil {
			t.Fatalf("upload request: %v", requestErr)
		}
		return res
	}

	first := upload(apiTestTTML)
	if first.StatusCode != http.StatusCreated {
		t.Fatalf("first upload status = %d, want 201", first.StatusCode)
	}
	first.Body.Close()

	retry := upload(apiTestTTML)
	if retry.StatusCode != http.StatusOK {
		t.Fatalf("identical retry status = %d, want 200", retry.StatusCode)
	}
	retry.Body.Close()

	changed := strings.Replace(apiTestTTML, "community", "replacement", 1)
	conflict := upload(changed)
	if conflict.StatusCode != http.StatusConflict {
		t.Fatalf("different contribution status = %d, want 409", conflict.StatusCode)
	}
	conflict.Body.Close()

	get, err := http.Get(server.URL + "/api/community-lyrics/video_123")
	if err != nil {
		t.Fatal(err)
	}
	defer get.Body.Close()
	if get.StatusCode != http.StatusOK {
		t.Fatalf("GET status = %d, want 200", get.StatusCode)
	}
	var saved communitylyrics.Document
	if err := json.NewDecoder(get.Body).Decode(&saved); err != nil {
		t.Fatal(err)
	}
	if saved.TTML != apiTestTTML {
		t.Fatal("GET returned a later contribution instead of the original")
	}
	if get.Header.Get("Cache-Control") == "" {
		t.Fatal("GET response should provide a bounded public cache policy")
	}
}

func TestCommunityLyricsAPIRejectsInvalidPayloadAndTrackID(t *testing.T) {
	server := setupTestServer()
	defer server.Close()

	previousStore := communityLyricsStore
	defer func() { communityLyricsStore = previousStore }()
	store, err := communitylyrics.NewStore(t.TempDir(), 10)
	if err != nil {
		t.Fatal(err)
	}
	communityLyricsStore = store
	communityLyricsUploadLimiter = newIPRateLimiter(time.Minute, 100, 10)

	cases := []struct {
		path string
		body communityLyricsUpload
	}{
		{path: "bad%20id", body: communityLyricsUpload{Title: "Song", TTML: apiTestTTML}},
		{path: "video_456", body: communityLyricsUpload{Title: "Song", TTML: "<not-ttml/>"}},
		{path: "video_457", body: communityLyricsUpload{Title: " ", TTML: apiTestTTML}},
	}
	for _, test := range cases {
		payload, _ := json.Marshal(test.body)
		req, _ := http.NewRequest(http.MethodPost, server.URL+"/api/community-lyrics/"+test.path, bytes.NewReader(payload))
		req.Header.Set("Content-Type", "application/json")
		res, requestErr := http.DefaultClient.Do(req)
		if requestErr != nil {
			t.Fatal(requestErr)
		}
		if res.StatusCode != http.StatusUnprocessableEntity {
			t.Errorf("POST %q status = %d, want 422", test.path, res.StatusCode)
		}
		res.Body.Close()
	}
}

func TestCommunityLyricsAPIIsDisabledWithoutPersistentStorage(t *testing.T) {
	server := setupTestServer()
	defer server.Close()

	previousStore := communityLyricsStore
	defer func() { communityLyricsStore = previousStore }()
	communityLyricsStore = nil

	res, err := http.Get(server.URL + "/api/community-lyrics/video_123")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("GET without persistent storage status = %d, want 503", res.StatusCode)
	}
}
