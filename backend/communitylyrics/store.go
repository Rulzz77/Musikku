package communitylyrics

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"encoding/xml"
	"math"
	"strconv"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

const MaxTTMLBytes = 1 << 20

var (
	ErrNotFound = errors.New("community lyrics not found")
	ErrConflict = errors.New("a different community contribution already exists")
	ErrCapacity = errors.New("community lyrics storage is full")
	ErrCorrupt  = errors.New("stored community lyrics are corrupt")
)

type Document struct {
	TrackID  string    `json:"trackId"`
	Title    string    `json:"title"`
	TTML     string    `json:"ttml"`
	SHA256   string    `json:"sha256"`
	AddedAt  time.Time `json:"addedAt"`
}

type Store struct {
	root       string
	maxEntries int
	mu         sync.RWMutex
	supabase   *supabaseClient
}

// NewStore leaves the feature disabled when root is blank. The directory must
// live on persistent storage in production; the API never silently falls back
// to an ephemeral or in-memory store.
func NewStore(root string, maxEntries int) (*Store, error) {
	root = strings.TrimSpace(root)
	if root == "" {
		return nil, nil
	}
	if maxEntries <= 0 {
		maxEntries = 5000
	}
	if err := os.MkdirAll(root, 0700); err != nil {
		return nil, fmt.Errorf("create community lyrics directory: %w", err)
	}
	info, err := os.Stat(root)
	if err != nil {
		return nil, fmt.Errorf("stat community lyrics directory: %w", err)
	}
	if !info.IsDir() {
		return nil, errors.New("community lyrics path is not a directory")
	}
	return &Store{root: root, maxEntries: maxEntries}, nil
}

func ValidateTrackID(trackID string) bool {
	if trackID == "" || len(trackID) > 128 || !utf8.ValidString(trackID) || strings.TrimSpace(trackID) != trackID {
		return false
	}
	for _, r := range trackID {
		if !((r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') ||
			(r >= '0' && r <= '9') || strings.ContainsRune("._:-", r)) {
			return false
		}
	}
	return true
}

func validTTMLTime(raw string) bool {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return false
	}
	if strings.HasSuffix(raw, "ms") {
		value, err := strconv.ParseFloat(strings.TrimSuffix(raw, "ms"), 64)
		return err == nil && !math.IsNaN(value) && !math.IsInf(value, 0) && value >= 0
	}
	raw = strings.TrimSuffix(raw, "s")
	parts := strings.Split(raw, ":")
	if len(parts) < 1 || len(parts) > 3 {
		return false
	}
	values := make([]float64, len(parts))
	for index, part := range parts {
		value, err := strconv.ParseFloat(part, 64)
		if err != nil || math.IsNaN(value) || math.IsInf(value, 0) || value < 0 {
			return false
		}
		values[index] = value
	}
	var seconds float64
	switch len(values) {
	case 1:
		seconds = values[0]
	case 2:
		seconds = values[0]*60 + values[1]
	case 3:
		seconds = values[0]*3600 + values[1]*60 + values[2]
	}
	return !math.IsNaN(seconds) && !math.IsInf(seconds, 0) && seconds >= 0 && seconds <= 24*60*60
}

func ValidateTTML(ttml string) bool {
	if ttml == "" || len(ttml) > MaxTTMLBytes || !utf8.ValidString(ttml) {
		return false
	}

	decoder := xml.NewDecoder(strings.NewReader(ttml))
	decoder.Strict = true
	depth := 0
	rootSeen := false
	rootClosed := false
	paragraphDepth := 0
	paragraphHasText := false
	paragraphHasTime := false
	foundTimedLyrics := false

	for {
		token, err := decoder.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			return false
		}
		switch value := token.(type) {
		case xml.Directive:
			// Documents with DTDs or entity declarations are not accepted.
			return false
		case xml.StartElement:
			depth++
			if !rootSeen {
				rootSeen = true
				if value.Name.Local != "tt" {
					return false
				}
			}
			if value.Name.Local == "p" {
				paragraphDepth = depth
				paragraphHasText = false
				paragraphHasTime = false
			}
			if paragraphDepth > 0 {
				for _, attr := range value.Attr {
					if attr.Name.Local == "begin" && validTTMLTime(attr.Value) {
						paragraphHasTime = true
					}
				}
			}
		case xml.CharData:
			if paragraphDepth > 0 && strings.TrimSpace(string(value)) != "" {
				paragraphHasText = true
			}
		case xml.EndElement:
			if paragraphDepth == depth && value.Name.Local == "p" {
				if paragraphHasText && paragraphHasTime {
					foundTimedLyrics = true
				}
				paragraphDepth = 0
			}
			depth--
			if depth == 0 && rootSeen {
				rootClosed = true
			}
		}
	}
	return rootSeen && rootClosed && foundTimedLyrics
}

// Put is create-only. Identical submissions are idempotent; a different
// contribution for the same recording is rejected instead of overwriting the
// original. There is intentionally no delete operation in this store.
func (s *Store) Put(trackID, title, ttml string) (created bool, doc Document, err error) {
	if s == nil {
		return false, Document{}, errors.New("community lyrics storage is disabled")
	}
	if !ValidateTrackID(trackID) {
		return false, Document{}, errors.New("invalid track ID")
	}
	title = strings.TrimSpace(title)
	if title == "" || len(title) > 256 || !utf8.ValidString(title) {
		return false, Document{}, errors.New("title must be between 1 and 256 UTF-8 bytes")
	}
	if !ValidateTTML(ttml) {
		return false, Document{}, errors.New("invalid, untimed, or oversized TTML")
	}

	sum := sha256.Sum256([]byte(ttml))
	doc = Document{
		TrackID: trackID,
		Title:   title,
		TTML:    ttml,
		SHA256:  hex.EncodeToString(sum[:]),
		AddedAt: time.Now().UTC(),
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	finalPath := s.path(trackID)
	if existing, readErr := s.readLocked(trackID); readErr == nil {
		if existing.SHA256 == doc.SHA256 {
			return false, existing, nil
		}
		return false, existing, ErrConflict
	} else if !errors.Is(readErr, ErrNotFound) {
		return false, Document{}, readErr
	}

	entries, readErr := os.ReadDir(s.root)
	if readErr != nil {
		return false, Document{}, readErr
	}
	count := 0
	for _, entry := range entries {
		if !entry.IsDir() && strings.HasSuffix(entry.Name(), ".json") {
			count++
		}
	}
	if count >= s.maxEntries {
		return false, Document{}, ErrCapacity
	}

	payload, marshalErr := json.Marshal(doc)
	if marshalErr != nil {
		return false, Document{}, marshalErr
	}
	temp, createErr := os.CreateTemp(s.root, ".community-lyrics-*.tmp")
	if createErr != nil {
		return false, Document{}, createErr
	}
	tempPath := temp.Name()
	defer os.Remove(tempPath)

	if _, writeErr := temp.Write(payload); writeErr != nil {
		_ = temp.Close()
		return false, Document{}, writeErr
	}
	if syncErr := temp.Sync(); syncErr != nil {
		_ = temp.Close()
		return false, Document{}, syncErr
	}
	if closeErr := temp.Close(); closeErr != nil {
		return false, Document{}, closeErr
	}

	// Link creation is atomic and refuses to replace an existing contribution.
	// Both paths are in the same directory, so they share one filesystem.
	if linkErr := os.Link(tempPath, finalPath); linkErr != nil {
		if existing, existingErr := s.readLocked(trackID); existingErr == nil {
			if existing.SHA256 == doc.SHA256 {
				return false, existing, nil
			}
			return false, existing, ErrConflict
		}
		return false, Document{}, linkErr
	}
	return true, doc, nil
}

func (s *Store) Get(trackID string) (Document, error) {
	if s == nil {
		return Document{}, errors.New("community lyrics storage is disabled")
	}
	if !ValidateTrackID(trackID) {
		return Document{}, errors.New("invalid track ID")
	}
	if s.supabase != nil {
		return s.supabase.get(trackID)
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.readLocked(trackID)
}

func (s *Store) readLocked(trackID string) (Document, error) {
	payload, err := os.ReadFile(s.path(trackID))
	if errors.Is(err, os.ErrNotExist) {
		return Document{}, ErrNotFound
	}
	if err != nil {
		return Document{}, err
	}
	var doc Document
	if json.Unmarshal(payload, &doc) != nil || doc.TrackID != trackID || doc.Title == "" ||
		!ValidateTTML(doc.TTML) {
		return Document{}, ErrCorrupt
	}
	sum := sha256.Sum256([]byte(doc.TTML))
	if doc.SHA256 != hex.EncodeToString(sum[:]) {
		return Document{}, ErrCorrupt
	}
	return doc, nil
}

func (s *Store) path(trackID string) string {
	hash := sha256.Sum256([]byte(trackID))
	return filepath.Join(s.root, hex.EncodeToString(hash[:])+".json")
}
