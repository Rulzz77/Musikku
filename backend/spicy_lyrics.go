package main

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/rulzz77/musikku/backend/config"
)

const spicyLyricsMaximumResponseBytes = 4 << 20

var (
	spicyLyricsAPIBaseURL = "https://api.spicylyrics.org"
	spicyLyricsHTTPClient = &http.Client{Timeout: 20 * time.Second}
	spicyLyricsReadLimiter = newIPRateLimiter(time.Minute, config.SpicyLyricsRequestsPerMinute, config.RateLimitMaxEntries)
	spicySpotifyTrackID = regexp.MustCompile(`^[A-Za-z0-9]{22}$`)
)

type spicyLyricsSearchResponse struct {
	Status int `json:"Status"`
	Body struct {
		Results []struct {
			ID    string `json:"id"`
			Tier  string `json:"tier"`
			IDs   struct {
				Spotify string `json:"spotify"`
			} `json:"ids"`
		} `json:"results"`
	} `json:"Body"`
}

// handleSpicyLyrics is an app-facing, metadata-only proxy for MusikKu's own
// player. It never accepts arbitrary provider URLs or track IDs, and it only
// fetches lyrics after Spicy's matcher confirms an exact recording match.
func handleSpicyLyrics(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")

	if config.SpicyLyricsSecretKey == "" {
		jsonError(w, http.StatusServiceUnavailable, "spicy_lyrics_not_configured", "Spicy Lyrics access is not configured on the MusikKu server.")
		return
	}
	if !spicyLyricsReadLimiter.Allow(clientIP(r)) {
		jsonError(w, http.StatusTooManyRequests, "rate_limited", "Too many Spicy Lyrics requests.")
		return
	}

	query := r.URL.Query()
	title := strings.TrimSpace(query.Get("title"))
	artist := strings.TrimSpace(query.Get("artist"))
	album := strings.TrimSpace(query.Get("album"))
	durationText := strings.TrimSpace(query.Get("duration"))
	if title == "" || artist == "" || len(title) > 200 || len(artist) > 200 || len(album) > 200 {
		jsonError(w, http.StatusUnprocessableEntity, "invalid_track_metadata", "A title and artist (up to 200 characters each) are required.")
		return
	}
	duration, err := strconv.ParseFloat(durationText, 64)
	if err != nil || duration <= 0 || duration > 86400 {
		jsonError(w, http.StatusUnprocessableEntity, "invalid_duration", "Track duration must be between 0 and 86400 seconds.")
		return
	}

	searchURL, err := url.Parse(strings.TrimRight(spicyLyricsAPIBaseURL, "/") + "/v1/tracks/search")
	if err != nil {
		jsonError(w, http.StatusBadGateway, "spicy_lyrics_unavailable", "Spicy Lyrics could not be reached.")
		return
	}
	params := searchURL.Query()
	params.Set("title", title)
	params.Set("artist", artist)
	params.Set("duration", strconv.FormatFloat(duration, 'f', -1, 64))
	params.Set("limit", "1")
	if album != "" {
		params.Set("album", album)
	}
	searchURL.RawQuery = params.Encode()

	searchBody, searchStatus, retryAfter, err := spicyLyricsUpstreamGet(r, searchURL.String())
	if err != nil {
		jsonError(w, http.StatusBadGateway, "spicy_lyrics_unavailable", "Spicy Lyrics could not be reached.")
		return
	}
	if searchStatus != http.StatusOK {
		spicyLyricsUpstreamError(w, searchStatus, retryAfter)
		return
	}
	var search spicyLyricsSearchResponse
	if err := json.Unmarshal(searchBody, &search); err != nil || search.Status != http.StatusOK || len(search.Body.Results) == 0 {
		jsonError(w, http.StatusNotFound, "lyrics_not_found", "Spicy Lyrics has no exact match for this track.")
		return
	}

	match := search.Body.Results[0]
	if !strings.EqualFold(match.Tier, "exact") {
		jsonError(w, http.StatusNotFound, "lyrics_not_found", "Spicy Lyrics has no exact match for this recording.")
		return
	}
	trackID := match.ID
	if match.IDs.Spotify != "" {
		trackID = match.IDs.Spotify
	}
	if !spicySpotifyTrackID.MatchString(trackID) {
		jsonError(w, http.StatusBadGateway, "invalid_provider_match", "Spicy Lyrics returned an invalid track match.")
		return
	}

	lyricsURL := strings.TrimRight(spicyLyricsAPIBaseURL, "/") + "/v1/lyrics/" + url.PathEscape(trackID)
	lyricsBody, lyricsStatus, lyricsRetryAfter, err := spicyLyricsUpstreamGet(r, lyricsURL)
	if err != nil {
		jsonError(w, http.StatusBadGateway, "spicy_lyrics_unavailable", "Spicy Lyrics could not be reached.")
		return
	}
	if lyricsStatus != http.StatusOK {
		spicyLyricsUpstreamError(w, lyricsStatus, lyricsRetryAfter)
		return
	}
	if !json.Valid(lyricsBody) {
		jsonError(w, http.StatusBadGateway, "invalid_provider_response", "Spicy Lyrics returned an invalid response.")
		return
	}

	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(lyricsBody)
}

func spicyLyricsUpstreamGet(r *http.Request, target string) ([]byte, int, string, error) {
	request, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target, nil)
	if err != nil {
		return nil, 0, "", err
	}
	request.Header.Set("Authorization", "Bearer "+config.SpicyLyricsSecretKey)
	request.Header.Set("Accept", "application/json")
	request.Header.Set("User-Agent", "MusikKu/SpicyLyrics")

	response, err := spicyLyricsHTTPClient.Do(request)
	if err != nil {
		return nil, 0, "", err
	}
	defer response.Body.Close()

	body, err := io.ReadAll(io.LimitReader(response.Body, spicyLyricsMaximumResponseBytes+1))
	if err != nil {
		return nil, response.StatusCode, response.Header.Get("Retry-After"), err
	}
	if len(body) > spicyLyricsMaximumResponseBytes {
		return nil, response.StatusCode, response.Header.Get("Retry-After"), fmt.Errorf("Spicy Lyrics response exceeded %d bytes", spicyLyricsMaximumResponseBytes)
	}
	return body, response.StatusCode, response.Header.Get("Retry-After"), nil
}

func spicyLyricsUpstreamError(w http.ResponseWriter, status int, retryAfter string) {
	switch status {
	case http.StatusNotFound:
		jsonError(w, http.StatusNotFound, "lyrics_not_found", "Spicy Lyrics has no lyrics for this recording.")
	case http.StatusTooManyRequests:
		if retryAfter != "" {
			w.Header().Set("Retry-After", retryAfter)
		}
		jsonError(w, http.StatusTooManyRequests, "spicy_lyrics_rate_limited", "Spicy Lyrics request limit reached. Try again later.")
	case http.StatusUnauthorized, http.StatusForbidden:
		jsonError(w, http.StatusServiceUnavailable, "spicy_lyrics_access_refused", "The Spicy Lyrics server key was refused. Check its application access in the developer dashboard.")
	case http.StatusServiceUnavailable:
		if retryAfter != "" {
			w.Header().Set("Retry-After", retryAfter)
		}
		jsonError(w, http.StatusServiceUnavailable, "spicy_lyrics_unavailable", "Spicy Lyrics is temporarily unavailable.")
	default:
		jsonError(w, http.StatusBadGateway, "spicy_lyrics_upstream_error", "Spicy Lyrics could not answer this request.")
	}
}
