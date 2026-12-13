package fs

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

var (
	ErrPathTraversal = errors.New("path traversal or symlink outside canonical project root")
	ErrStaleRevision = errors.New("stale file revision (HTTP 412 conflict)")
)

type WorkspaceFS struct {
	mu           sync.Mutex
	ProjectsRoot string
}

func NewWorkspaceFS(projectsRoot string) *WorkspaceFS {
	_ = os.MkdirAll(projectsRoot, 0o700)
	return &WorkspaceFS{ProjectsRoot: projectsRoot}
}

func (w *WorkspaceFS) ResolveSafePath(projectID, relPath string) (string, error) {
	if strings.ContainsRune(projectID, '/') || strings.ContainsRune(projectID, '\\') || strings.Contains(projectID, "..") || strings.ContainsRune(projectID, 0) {
		return "", ErrPathTraversal
	}
	if strings.ContainsRune(relPath, 0) || filepath.IsAbs(relPath) || strings.HasPrefix(relPath, "/") || strings.ContainsRune(relPath, '\\') {
		return "", ErrPathTraversal
	}
	projectRoot, err := filepath.Abs(filepath.Join(w.ProjectsRoot, projectID))
	if err != nil {
		return "", err
	}
	cleaned := filepath.Clean(filepath.Join(projectRoot, relPath))
	if cleaned != projectRoot && !strings.HasPrefix(cleaned, projectRoot+string(os.PathSeparator)) {
		return "", ErrPathTraversal
	}
	// Reject symlinks escaping canonical root
	if info, lerr := os.Lstat(cleaned); lerr == nil && (info.Mode()&os.ModeSymlink != 0) {
		return "", ErrPathTraversal
	}
	return cleaned, nil
}

func RevisionHex(data []byte) string {
	sum := sha256.Sum256(data)
	return hex.EncodeToString(sum[:])[:16]
}

func (w *WorkspaceFS) ReadSnapshot(projectID, relPath string) ([]byte, string, error) {
	target, err := w.ResolveSafePath(projectID, relPath)
	if err != nil {
		return nil, "", err
	}
	data, err := os.ReadFile(target)
	if err != nil {
		return nil, "", err
	}
	return data, RevisionHex(data), nil
}

func (w *WorkspaceFS) ConditionalAtomicWrite(projectID, relPath string, content []byte, expectedRevision string) (string, error) {
	w.mu.Lock()
	defer w.mu.Unlock()

	target, err := w.ResolveSafePath(projectID, relPath)
	if err != nil {
		return "", err
	}
	if existing, err := os.ReadFile(target); err == nil && expectedRevision != "*" && expectedRevision != "" {
		actual := RevisionHex(existing)
		if actual != expectedRevision {
			return actual, ErrStaleRevision
		}
	}
	if err := os.MkdirAll(filepath.Dir(target), 0o700); err != nil {
		return "", err
	}
	tmpPath := fmt.Sprintf("%s.narutama.tmp", target)
	if err := os.WriteFile(tmpPath, content, 0o600); err != nil {
		return "", err
	}
	if err := os.Rename(tmpPath, target); err != nil {
		_ = os.Remove(tmpPath)
		return "", err
	}
	return RevisionHex(content), nil
}
