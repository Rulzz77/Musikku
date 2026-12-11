package communitylyrics

import (
	"bytes"
	"encoding/base64"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

const maxSupabaseResponseBytes = 2 * MaxTTMLBytes

type supabaseClient struct {
	baseURL string
	apiKey  string
	client  *http.Client
}

type supabaseSubmitResponse struct {
	Status     string     `json:"status"`
	Submission Submission `json:"submission"`
	Document   Document   `json:"document"`
}

// NewSupabaseStore connects community lyrics to a Supabase PostgreSQL project
// through its PostgREST RPC API. Only the backend receives the service-role key.
func NewSupabaseStore(projectURL, serviceRoleKey string, maxEntries int) (*Store, error) {
	projectURL = strings.TrimRight(strings.TrimSpace(projectURL), "/")
	serviceRoleKey = strings.TrimSpace(serviceRoleKey)
	parsed, err := url.Parse(projectURL)
	if err != nil || parsed.Host == "" || parsed.Path != "" || parsed.RawQuery != "" || parsed.Fragment != "" || parsed.User != nil || (parsed.Scheme != "https" && !isLoopbackHTTP(parsed)) {
		return nil, errors.New("Supabase URL must be an HTTPS project URL")
	}
	if !isSupabaseSecretKey(serviceRoleKey) {
		return nil, errors.New("Supabase secret key must be an sb_secret key or a legacy service_role JWT")
	}
	if maxEntries <= 0 {
		maxEntries = 5000
	}
	return &Store{
		maxEntries: maxEntries,
		supabase: &supabaseClient{
			baseURL: projectURL,
			apiKey: serviceRoleKey,
			client: &http.Client{Timeout: 12 * time.Second},
		},
	}, nil
}

func isSupabaseSecretKey(key string) bool {
	if strings.HasPrefix(key, "sb_secret_") {
		return true
	}
	parts := strings.Split(key, ".")
	if len(parts) != 3 || !strings.HasPrefix(key, "eyJ") {
		return false
	}
	payload, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return false
	}
	var claims struct {
		Role string `json:"role"`
	}
	return json.Unmarshal(payload, &claims) == nil && claims.Role == "service_role"
}

func isLoopbackHTTP(parsed *url.URL) bool {
	if parsed.Scheme != "http" {
		return false
	}
	host := parsed.Hostname()
	return host == "localhost" || host == "127.0.0.1" || host == "::1"
}

func (c *supabaseClient) rpc(ctx context.Context, function string, input any, output any) error {
	payload, err := json.Marshal(input)
	if err != nil {
		return fmt.Errorf("encode Supabase request: %w", err)
	}
	endpoint := c.baseURL + "/rest/v1/rpc/" + url.PathEscape(function)
	request, err := http.NewRequestWithContext(ctx, http.MethodPost, endpoint, bytes.NewReader(payload))
	if err != nil {
		return fmt.Errorf("create Supabase request: %w", err)
	}
	request.Header.Set("apikey", c.apiKey)
	// New Supabase secret keys are opaque, not JWTs: send them only as apikey.
	// Legacy service_role keys are JWTs and also need the Authorization header.
	if strings.HasPrefix(c.apiKey, "eyJ") {
		request.Header.Set("Authorization", "Bearer "+c.apiKey)
	}
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Accept", "application/json")

	response, err := c.client.Do(request)
	if err != nil {
		return fmt.Errorf("Supabase request failed: %w", err)
	}
	defer response.Body.Close()

	body, err := io.ReadAll(io.LimitReader(response.Body, maxSupabaseResponseBytes+1))
	if err != nil {
		return fmt.Errorf("read Supabase response: %w", err)
	}
	if len(body) > maxSupabaseResponseBytes {
		return errors.New("Supabase response exceeded the configured size limit")
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		// Do not include response bodies: Postgres errors can reveal schema details.
		return fmt.Errorf("Supabase RPC %s returned HTTP %d", function, response.StatusCode)
	}
	if output == nil || len(bytes.TrimSpace(body)) == 0 {
		return nil
	}
	if err := json.Unmarshal(body, output); err != nil {
		return fmt.Errorf("decode Supabase response for %s: %w", function, err)
	}
	return nil
}

func (c *supabaseClient) get(trackID string) (Document, error) {
	var raw json.RawMessage
	if err := c.rpc(context.Background(), "get_community_lyrics", map[string]string{
		"p_track_id": trackID,
	}, &raw); err != nil {
		return Document{}, err
	}
	if len(raw) == 0 || string(raw) == "null" {
		return Document{}, ErrNotFound
	}
	var document Document
	if err := json.Unmarshal(raw, &document); err != nil {
		return Document{}, ErrCorrupt
	}
	if document.TrackID != trackID || document.Title == "" || !ValidateTTML(document.TTML) {
		return Document{}, ErrCorrupt
	}
	sum := sha256.Sum256([]byte(document.TTML))
	if document.SHA256 != hex.EncodeToString(sum[:]) {
		return Document{}, ErrCorrupt
	}
	return document, nil
}

func (c *supabaseClient) submit(trackID, title, ttml string, maxEntries int) (Submission, error) {
	sum := sha256.Sum256([]byte(ttml))
	hash := hex.EncodeToString(sum[:])
	var result supabaseSubmitResponse
	err := c.rpc(context.Background(), "submit_community_lyrics", map[string]any{
		"p_track_id": trackID,
		"p_title": title,
		"p_ttml": ttml,
		"p_sha256": hash,
		"p_max_entries": maxEntries,
		"p_max_pending": maxPendingSubmissions,
	}, &result)
	if err != nil {
		return Submission{}, err
	}
	switch result.Status {
	case "pending", "pending_duplicate":
		return result.Submission, nil
	case "published":
		return Submission{}, ErrAlreadyPublished
	case "queue_full":
		return Submission{}, ErrNoPendingCapacity
	case "storage_full":
		return Submission{}, ErrCapacity
	default:
		return Submission{}, errors.New("Supabase returned an unknown community submission status")
	}
}

func (c *supabaseClient) pending(limit int) ([]Submission, error) {
	var result []Submission
	err := c.rpc(context.Background(), "list_pending_community_lyrics", map[string]int{
		"p_limit": limit,
	}, &result)
	if result == nil && err == nil {
		result = []Submission{}
	}
	return result, err
}

func (c *supabaseClient) approve(trackID, submissionID string) (Document, error) {
	var raw json.RawMessage
	if err := c.rpc(context.Background(), "approve_community_lyrics", map[string]string{
		"p_track_id": trackID,
		"p_submission_id": submissionID,
	}, &raw); err != nil {
		return Document{}, err
	}
	if len(raw) == 0 || string(raw) == "null" {
		return Document{}, ErrNotFound
	}
	var document Document
	if err := json.Unmarshal(raw, &document); err != nil {
		return Document{}, ErrCorrupt
	}
	return document, nil
}

func (c *supabaseClient) reject(trackID, submissionID string) error {
	var deleted bool
	if err := c.rpc(context.Background(), "reject_community_lyrics", map[string]string{
		"p_track_id": trackID,
		"p_submission_id": submissionID,
	}, &deleted); err != nil {
		return err
	}
	if !deleted {
		return ErrNotFound
	}
	return nil
}

func normalizeSupabaseURL(raw string) string {
	return strings.TrimRight(strings.TrimSpace(raw), "/")
}
