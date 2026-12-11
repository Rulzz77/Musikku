package communitylyrics

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

const (
	maxPendingSubmissions = 200
	maxReviewBatch = 20
	maxHistoryPerTrack = 10
)

var (
	ErrAlreadyPublished = errors.New("identical community lyrics are already published")
	ErrAlreadyPending = errors.New("identical community lyrics are already awaiting review")
	ErrNoPendingCapacity = errors.New("community review queue is full")
)

type Submission struct {
	ID string `json:"id"`
	TrackID string `json:"trackId"`
	Title string `json:"title"`
	TTML string `json:"ttml"`
	SHA256 string `json:"sha256"`
	SubmittedAt time.Time `json:"submittedAt"`
}

type SubmissionReceipt struct {
	ID string `json:"id"`
	TrackID string `json:"trackId"`
	Title string `json:"title"`
	SHA256 string `json:"sha256"`
	SubmittedAt time.Time `json:"submittedAt"`
	Status string `json:"status"`
}

func (submission Submission) Receipt() SubmissionReceipt {
	return SubmissionReceipt{
		ID: submission.ID, TrackID: submission.TrackID, Title: submission.Title,
		SHA256: submission.SHA256, SubmittedAt: submission.SubmittedAt, Status: "pending_review",
	}
}

// Submit stores a candidate for review. It does not change the published
// document. Content hashes make retries idempotent for a particular recording.
func (s *Store) Submit(trackID, title, ttml string) (Submission, error) {
	if s == nil {
		return Submission{}, errors.New("community lyrics storage is disabled")
	}
	if !ValidateTrackID(trackID) {
		return Submission{}, errors.New("invalid track ID")
	}
	title = strings.TrimSpace(title)
	if title == "" || len(title) > 256 {
		return Submission{}, errors.New("title must be between 1 and 256 UTF-8 bytes")
	}
	if !ValidateTTML(ttml) {
		return Submission{}, errors.New("invalid, untimed, or oversized TTML")
	}
	if s.supabase != nil {
		return s.supabase.submit(trackID, title, ttml, s.maxEntries)
	}

	sum := sha256.Sum256([]byte(ttml))
	id := hex.EncodeToString(sum[:])
	submission := Submission{
		ID: id, TrackID: trackID, Title: title, TTML: ttml,
		SHA256: id, SubmittedAt: time.Now().UTC(),
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	if published, err := s.readLocked(trackID); err == nil {
		if published.SHA256 == id {
			return submission, ErrAlreadyPublished
		}
	} else if !errors.Is(err, ErrNotFound) {
		return Submission{}, err
	}

	path := s.pendingPath(trackID, id)
	if existing, err := readSubmission(path); err == nil {
		if existing.SHA256 == id {
			return existing, ErrAlreadyPending
		}
		return Submission{}, ErrCorrupt
	} else if !errors.Is(err, fs.ErrNotExist) {
		return Submission{}, err
	}

	pendingCount, err := s.countPendingLocked()
	if err != nil {
		return Submission{}, err
	}
	if pendingCount >= maxPendingSubmissions {
		return Submission{}, ErrNoPendingCapacity
	}
	if _, readErr := s.readLocked(trackID); errors.Is(readErr, ErrNotFound) {
		entries, readErr := os.ReadDir(s.root)
		if readErr != nil {
			return Submission{}, readErr
		}
		publishedCount := 0
		for _, entry := range entries {
			if !entry.IsDir() && filepath.Ext(entry.Name()) == ".json" {
				publishedCount++
			}
		}
		if publishedCount >= s.maxEntries {
			return Submission{}, ErrCapacity
		}
	} else if readErr != nil {
		return Submission{}, readErr
	}

	payload, err := json.Marshal(submission)
	if err != nil {
		return Submission{}, err
	}
	if err := writeAtomic(path, payload, false); err != nil {
		if errors.Is(err, fs.ErrExist) {
			if existing, readErr := readSubmission(path); readErr == nil {
				return existing, ErrAlreadyPending
			}
		}
		return Submission{}, err
	}
	return submission, nil
}

// Pending returns the newest candidate submissions first. Only the requested
// page is loaded into memory, keeping a review request bounded to 20 MiB.
func (s *Store) Pending(limit int) ([]Submission, error) {
	if s == nil {
		return nil, errors.New("community lyrics storage is disabled")
	}
	if limit <= 0 {
		limit = 10
	}
	if limit > maxReviewBatch {
		limit = maxReviewBatch
	}
	if s.supabase != nil {
		return s.supabase.pending(limit)
	}

	s.mu.RLock()
	defer s.mu.RUnlock()

	root := filepath.Join(s.root, "pending")
	entries := make([]pendingFile, 0, maxPendingSubmissions)
	err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, walkErr error) error {
		if errors.Is(walkErr, fs.ErrNotExist) {
			return nil
		}
		if walkErr != nil {
			return walkErr
		}
		if entry.IsDir() || filepath.Ext(entry.Name()) != ".json" {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		entries = append(entries, pendingFile{path: path, modTime: info.ModTime()})
		return nil
	})
	if errors.Is(err, fs.ErrNotExist) {
		return []Submission{}, nil
	}
	if err != nil {
		return nil, err
	}
	sort.Slice(entries, func(i, j int) bool {
		return entries[i].modTime.After(entries[j].modTime)
	})
	if len(entries) > limit {
		entries = entries[:limit]
	}

	out := make([]Submission, 0, len(entries))
	for _, entry := range entries {
		submission, err := readSubmission(entry.path)
		if err != nil {
			return nil, err
		}
		out = append(out, submission)
	}
	return out, nil
}

type pendingFile struct {
	path string
	modTime time.Time
}

// Approve promotes a reviewed candidate to the public version. The previous
// published version is kept in a bounded per-track history before replacement.
func (s *Store) Approve(trackID, submissionID string) (Document, error) {
	if s == nil {
		return Document{}, errors.New("community lyrics storage is disabled")
	}
	if !ValidateTrackID(trackID) || !validSubmissionID(submissionID) {
		return Document{}, errors.New("invalid track or submission ID")
	}
	if s.supabase != nil {
		return s.supabase.approve(trackID, submissionID)
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	pendingPath := s.pendingPath(trackID, submissionID)
	submission, err := readSubmission(pendingPath)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return Document{}, ErrNotFound
		}
		return Document{}, err
	}
	if submission.TrackID != trackID || submission.ID != submissionID {
		return Document{}, ErrCorrupt
	}

	doc := Document{
		TrackID: trackID, Title: submission.Title, TTML: submission.TTML,
		SHA256: submission.SHA256, AddedAt: time.Now().UTC(),
	}
	if previous, readErr := s.readLocked(trackID); readErr == nil {
		if previous.SHA256 == doc.SHA256 {
			if err := os.Remove(pendingPath); err != nil && !errors.Is(err, fs.ErrNotExist) {
				return Document{}, err
			}
			return previous, nil
		}
		historyPath := s.historyPath(trackID, previous.SHA256)
		payload, marshalErr := json.Marshal(previous)
		if marshalErr != nil {
			return Document{}, marshalErr
		}
		if err := writeAtomic(historyPath, payload, false); err != nil && !errors.Is(err, fs.ErrExist) {
			return Document{}, err
		}
		s.trimHistoryLocked(trackID)
	} else if !errors.Is(readErr, ErrNotFound) {
		return Document{}, readErr
	}

	payload, err := json.Marshal(doc)
	if err != nil {
		return Document{}, err
	}
	if err := writeAtomic(s.path(trackID), payload, true); err != nil {
		return Document{}, err
	}
	if err := os.Remove(pendingPath); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return Document{}, err
	}
	return doc, nil
}

// Reject removes a candidate from the review queue without changing the live
// version. Rejected TTML is not retained in the public store.
func (s *Store) Reject(trackID, submissionID string) error {
	if s == nil {
		return errors.New("community lyrics storage is disabled")
	}
	if !ValidateTrackID(trackID) || !validSubmissionID(submissionID) {
		return errors.New("invalid track or submission ID")
	}
	if s.supabase != nil {
		return s.supabase.reject(trackID, submissionID)
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	path := s.pendingPath(trackID, submissionID)
	submission, err := readSubmission(path)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return ErrNotFound
		}
		return err
	}
	if submission.TrackID != trackID || submission.ID != submissionID {
		return ErrCorrupt
	}
	if err := os.Remove(path); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	return nil
}

func (s *Store) countPendingLocked() (int, error) {
	count := 0
	root := filepath.Join(s.root, "pending")
	err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, walkErr error) error {
		if errors.Is(walkErr, fs.ErrNotExist) {
			return nil
		}
		if walkErr != nil {
			return walkErr
		}
		if !entry.IsDir() && filepath.Ext(entry.Name()) == ".json" {
			count++
		}
		return nil
	})
	if errors.Is(err, fs.ErrNotExist) {
		return 0, nil
	}
	return count, err
}

func (s *Store) pendingPath(trackID, submissionID string) string {
	return filepath.Join(s.root, "pending", hashTrackID(trackID), submissionID+".json")
}

func (s *Store) historyPath(trackID, digest string) string {
	return filepath.Join(s.root, "history", hashTrackID(trackID), digest+".json")
}

func (s *Store) trimHistoryLocked(trackID string) {
	root := filepath.Dir(s.historyPath(trackID, "placeholder"))
	entries, err := os.ReadDir(root)
	if err != nil {
		return
	}
	type historyEntry struct {
		path string
		modTime time.Time
	}
	files := make([]historyEntry, 0, len(entries))
	for _, entry := range entries {
		if entry.IsDir() || filepath.Ext(entry.Name()) != ".json" {
			continue
		}
		info, err := entry.Info()
		if err == nil {
			files = append(files, historyEntry{path: filepath.Join(root, entry.Name()), modTime: info.ModTime()})
		}
	}
	sort.Slice(files, func(i, j int) bool { return files[i].modTime.After(files[j].modTime) })
	if len(files) <= maxHistoryPerTrack {
		return
	}
	for _, old := range files[maxHistoryPerTrack:] {
		_ = os.Remove(old.path)
	}
}

func readSubmission(path string) (Submission, error) {
	payload, err := os.ReadFile(path)
	if err != nil {
		return Submission{}, err
	}
	var submission Submission
	if err := json.Unmarshal(payload, &submission); err != nil {
		return Submission{}, ErrCorrupt
	}
	if !ValidateTrackID(submission.TrackID) || !validSubmissionID(submission.ID) ||
		submission.ID != submission.SHA256 || submission.Title == "" ||
		!ValidateTTML(submission.TTML) || hashContent(submission.TTML) != submission.ID {
		return Submission{}, ErrCorrupt
	}
	return submission, nil
}

func validSubmissionID(id string) bool {
	if len(id) != 64 {
		return false
	}
	_, err := hex.DecodeString(id)
	return err == nil
}

func hashTrackID(trackID string) string {
	sum := sha256.Sum256([]byte(trackID))
	return hex.EncodeToString(sum[:])
}

func hashContent(content string) string {
	sum := sha256.Sum256([]byte(content))
	return hex.EncodeToString(sum[:])
}

func writeAtomic(path string, payload []byte, replace bool) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	temp, err := os.CreateTemp(dir, ".community-review-*.tmp")
	if err != nil {
		return err
	}
	tempPath := temp.Name()
	defer os.Remove(tempPath)

	if err := temp.Chmod(0600); err != nil {
		_ = temp.Close()
		return err
	}
	if _, err := temp.Write(payload); err != nil {
		_ = temp.Close()
		return err
	}
	if err := temp.Sync(); err != nil {
		_ = temp.Close()
		return err
	}
	if err := temp.Close(); err != nil {
		return err
	}
	if replace {
		return os.Rename(tempPath, path)
	}
	return os.Link(tempPath, path)
}
