package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/rulzz77/musikku/backend/communitylyrics"
	"github.com/rulzz77/musikku/backend/config"
)

const apiTestTTML = `<tt xmlns="http://www.w3.org/ns/ttml"><body><div>
<p begin="1.0" end="2.0"><span begin="1.0">community lyrics</span></p>
</div></body></tt>`

func TestCommunityLyricsAPIRequiresReviewForFirstUploadAndCorrections(t *testing.T) {
	server := setupTestServer()
	defer server.Close()

	previousStore := communityLyricsStore
	defer func() { communityLyricsStore = previousStore }()
	previousToken := config.CommunityLyricsAdminToken
	defer func() { config.CommunityLyricsAdminToken = previousToken }()
	config.CommunityLyricsAdminToken = strings.Repeat("m", 40)

	store, err := communitylyrics.NewStore(t.TempDir(), 20)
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
	adminRequest := func(method, path, token string) *http.Response {
		req, _ := http.NewRequest(method, server.URL+path, nil)
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		res, requestErr := http.DefaultClient.Do(req)
		if requestErr != nil {
			t.Fatalf("admin request: %v", requestErr)
		}
		return res
	}

	first := upload(apiTestTTML)
	if first.StatusCode != http.StatusAccepted {
		t.Fatalf("first submission status = %d, want 202", first.StatusCode)
	}
	var firstReceipt communitylyrics.SubmissionReceipt
	if err := json.NewDecoder(first.Body).Decode(&firstReceipt); err != nil {
		t.Fatal(err)
	}
	first.Body.Close()
	if firstReceipt.ID == "" || firstReceipt.Status != "pending_review" {
		t.Fatalf("unexpected receipt: %#v", firstReceipt)
	}

	// Pending material is never visible from the public read endpoint.
	unpublished, err := http.Get(server.URL + "/api/community-lyrics/video_123")
	if err != nil {
		t.Fatal(err)
	}
	if unpublished.StatusCode != http.StatusNotFound {
		t.Fatalf("public read before approval = %d, want 404", unpublished.StatusCode)
	}
	unpublished.Body.Close()

	unauthorized := adminRequest(http.MethodGet, "/api/admin/community-lyrics/pending", "")
	if unauthorized.StatusCode != http.StatusUnauthorized {
		t.Fatalf("admin endpoint without token = %d, want 401", unauthorized.StatusCode)
	}
	unauthorized.Body.Close()

	pending := adminRequest(http.MethodGet, "/api/admin/community-lyrics/pending", config.CommunityLyricsAdminToken)
	if pending.StatusCode != http.StatusOK {
		t.Fatalf("admin pending list = %d, want 200", pending.StatusCode)
	}
	var pendingReply struct {
		Items []communitylyrics.Submission `json:"items"`
	}
	if err := json.NewDecoder(pending.Body).Decode(&pendingReply); err != nil {
		t.Fatal(err)
	}
	pending.Body.Close()
	if len(pendingReply.Items) != 1 || pendingReply.Items[0].ID != firstReceipt.ID {
		t.Fatalf("unexpected pending list: %#v", pendingReply.Items)
	}

	approveFirst := adminRequest(
		http.MethodPost,
		"/api/admin/community-lyrics/video_123/"+firstReceipt.ID+"/approve",
		config.CommunityLyricsAdminToken,
	)
	if approveFirst.StatusCode != http.StatusOK {
		t.Fatalf("approve first contribution = %d, want 200", approveFirst.StatusCode)
	}
	approveFirst.Body.Close()

	published, err := http.Get(server.URL + "/api/community-lyrics/video_123")
	if err != nil {
		t.Fatal(err)
	}
	var saved communitylyrics.Document
	if err := json.NewDecoder(published.Body).Decode(&saved); err != nil {
		t.Fatal(err)
	}
	published.Body.Close()
	if published.StatusCode != http.StatusOK || saved.TTML != apiTestTTML {
		t.Fatalf("public lyrics after approval = status %d, body %#v", published.StatusCode, saved)
	}
	if published.Header.Get("Cache-Control") == "" {
		t.Fatal("public response should provide a bounded cache policy")
	}

	changed := strings.Replace(apiTestTTML, "community", "corrected", 1)
	correction := upload(changed)
	if correction.StatusCode != http.StatusAccepted {
		t.Fatalf("correction submission status = %d, want 202", correction.StatusCode)
	}
	var correctionReceipt communitylyrics.SubmissionReceipt
	if err := json.NewDecoder(correction.Body).Decode(&correctionReceipt); err != nil {
		t.Fatal(err)
	}
	correction.Body.Close()

	beforeApproval, err := http.Get(server.URL + "/api/community-lyrics/video_123")
	if err != nil {
		t.Fatal(err)
	}
	var stillOriginal communitylyrics.Document
	_ = json.NewDecoder(beforeApproval.Body).Decode(&stillOriginal)
	beforeApproval.Body.Close()
	if stillOriginal.TTML != apiTestTTML {
		t.Fatal("correction overwrote the live document before review")
	}

	approveCorrection := adminRequest(
		http.MethodPost,
		"/api/admin/community-lyrics/video_123/"+correctionReceipt.ID+"/approve",
		config.CommunityLyricsAdminToken,
	)
	if approveCorrection.StatusCode != http.StatusOK {
		t.Fatalf("approve correction = %d, want 200", approveCorrection.StatusCode)
	}
	approveCorrection.Body.Close()

	afterApproval, err := http.Get(server.URL + "/api/community-lyrics/video_123")
	if err != nil {
		t.Fatal(err)
	}
	var corrected communitylyrics.Document
	_ = json.NewDecoder(afterApproval.Body).Decode(&corrected)
	afterApproval.Body.Close()
	if corrected.TTML != changed {
		t.Fatal("approved correction was not returned by public read")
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
