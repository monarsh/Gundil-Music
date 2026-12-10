// Package selfupdate keeps the server on the newest release.
//
// It follows GitHub's "latest" release. A release can be replaced by a
// rebuild of the same version, so a new release is told apart by its commit:
// when the release's commit differs from the commit this program was built from, the release's file for this platform
// is downloaded, checked against SHA256SUMS.txt, and put in place of the
// running program. The caller then restarts (see Restart).
package selfupdate

import (
	"archive/zip"
	"bufio"
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"runtime/debug"
	"strings"
	"time"
)

// ReleaseURL is the GitHub API address of the newest production release.
// ReleasesURL lists the releases, pre-releases included, newest first.
var (
	ReleaseURL  = "https://api.github.com/repos/monarsh/Gundil-Music/releases/latest"
	ReleasesURL = "https://api.github.com/repos/monarsh/Gundil-Music/releases?per_page=30"
)

// Commit is the git commit this program was built from, or "".
func Commit() string {
	info, ok := debug.ReadBuildInfo()
	if !ok {
		return ""
	}
	rev, dirty := "", false
	for _, s := range info.Settings {
		switch s.Key {
		case "vcs.revision":
			rev = s.Value
		case "vcs.modified":
			dirty = s.Value == "true"
		}
	}
	if dirty {
		return "" // a local build with changes: never replace it
	}
	return rev
}

// Built is when the commit this program was built from was made, or zero.
func Built() time.Time {
	info, ok := debug.ReadBuildInfo()
	if !ok {
		return time.Time{}
	}
	for _, s := range info.Settings {
		if s.Key == "vcs.time" {
			t, _ := time.Parse(time.RFC3339, s.Value)
			return t
		}
	}
	return time.Time{}
}

// Release is what the newest release offers.
type Release struct {
	Tag       string // e.g. v1.2.0-beta.1
	Commit    string
	Published time.Time
	Assets    map[string]string // file name -> download URL
}

type release struct {
	Tag       string    `json:"tag_name"`
	Target    string    `json:"target_commitish"`
	Draft     bool      `json:"draft"`
	Published time.Time `json:"published_at"`
	Assets    []struct {
		Name string `json:"name"`
		URL  string `json:"browser_download_url"`
	} `json:"assets"`
}

// Latest reads the release to follow: with pre, the newest published
// release, pre-releases included; else the newest production release.
func Latest(ctx context.Context, pre bool) (*Release, error) {
	var r release
	if pre {
		body, err := get(ctx, ReleasesURL, 8<<20)
		if err != nil {
			return nil, err
		}
		var all []release
		if err := json.Unmarshal(body, &all); err != nil {
			return nil, err
		}
		found := false
		for _, a := range all {
			if !a.Draft && (!found || a.Published.After(r.Published)) {
				r, found = a, true
			}
		}
		if !found {
			return nil, errors.New("no published release")
		}
	} else {
		body, err := get(ctx, ReleaseURL, 1<<20)
		if err != nil {
			return nil, err
		}
		if err := json.Unmarshal(body, &r); err != nil {
			return nil, err
		}
	}
	rel := &Release{Tag: r.Tag, Commit: r.Target, Published: r.Published, Assets: map[string]string{}}
	for _, a := range r.Assets {
		rel.Assets[a.Name] = a.URL
	}
	return rel, nil
}

// Newer: the release was built from another commit than this program, and
// published after this program's commit was made, so a build newer than the
// release (a test build, say) never goes back to it.
func (r *Release) Newer(own string, built time.Time) bool {
	if own == "" || len(r.Commit) < 7 {
		return false
	}
	n := min(len(own), len(r.Commit))
	if strings.EqualFold(own[:n], r.Commit[:n]) {
		return false
	}
	return built.IsZero() || r.Published.After(built)
}

// Target is the file to replace and how the release carries it.
type Target struct {
	Path  string // the program file to replace
	Asset string // the release file holding it
	inZip string // for the Windows zip: the program's name inside it
}

// FindTarget says what to replace on this machine, or why it can't.
func FindTarget(rel *Release) (*Target, error) {
	if p := os.Getenv("APPIMAGE"); p != "" {
		for name := range rel.Assets {
			if strings.HasPrefix(name, "Gundil_Music-") && strings.HasSuffix(name, "-x86_64.AppImage") {
				return &Target{Path: p, Asset: name}, nil
			}
		}
		return nil, errors.New("the release has no AppImage")
	}
	exe, err := os.Executable()
	if err != nil {
		return nil, err
	}
	if exe, err = filepath.EvalSymlinks(exe); err != nil {
		return nil, err
	}
	switch runtime.GOOS + "/" + runtime.GOARCH {
	case "linux/amd64":
		return &Target{Path: exe, Asset: "gundil-music-linux-amd64"}, nil
	case "windows/amd64":
		for name := range rel.Assets {
			if strings.HasPrefix(name, "gundil-music-") && strings.HasSuffix(name, "-windows-x86_64.zip") {
				return &Target{Path: exe, Asset: name, inZip: "gundil-music.exe"}, nil
			}
		}
		return nil, errors.New("the release has no Windows zip")
	}
	return nil, fmt.Errorf("releases have no build for %s/%s", runtime.GOOS, runtime.GOARCH)
}

// Install downloads the target's release file, checks it, and puts it in
// place of the program. The running program keeps working until restarted.
func Install(ctx context.Context, rel *Release, t *Target) error {
	url, ok := rel.Assets[t.Asset]
	sumsURL, ok2 := rel.Assets["SHA256SUMS.txt"]
	if !ok || !ok2 {
		return errors.New("the release is still being published")
	}
	sums, err := get(ctx, sumsURL, 1<<16)
	if err != nil {
		return err
	}
	want := ""
	sc := bufio.NewScanner(bytes.NewReader(sums))
	for sc.Scan() {
		f := strings.Fields(sc.Text())
		if len(f) == 2 && strings.TrimPrefix(f[1], "*") == t.Asset {
			want = strings.ToLower(f[0])
		}
	}
	if want == "" {
		return fmt.Errorf("SHA256SUMS.txt has no %s", t.Asset)
	}
	data, err := get(ctx, url, 1<<30)
	if err != nil {
		return err
	}
	got := sha256.Sum256(data)
	if hex.EncodeToString(got[:]) != want {
		return fmt.Errorf("%s does not match SHA256SUMS.txt", t.Asset)
	}
	if t.inZip != "" {
		if data, err = fromZip(data, t.inZip); err != nil {
			return err
		}
	}
	return replace(t.Path, data)
}

// replace swaps the file at path for data. A running program's file can be
// renamed (on Windows too) but not written, so the new file is written next
// to it and renamed into place.
func replace(path string, data []byte) error {
	dir := filepath.Dir(path)
	tmp, err := os.CreateTemp(dir, ".gundil-update-*")
	if err != nil {
		return fmt.Errorf("can't write to %s: %w", dir, err)
	}
	defer os.Remove(tmp.Name())
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Chmod(tmp.Name(), 0o755); err != nil {
		return err
	}
	if runtime.GOOS == "windows" {
		old := path + ".old"
		os.Remove(old) // from the update before
		if err := os.Rename(path, old); err != nil {
			return err
		}
		if err := os.Rename(tmp.Name(), path); err != nil {
			os.Rename(old, path)
			return err
		}
		return nil
	}
	return os.Rename(tmp.Name(), path)
}

func fromZip(data []byte, name string) ([]byte, error) {
	zr, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		return nil, err
	}
	for _, f := range zr.File {
		if filepath.Base(f.Name) == name {
			rc, err := f.Open()
			if err != nil {
				return nil, err
			}
			defer rc.Close()
			return io.ReadAll(io.LimitReader(rc, 1<<30))
		}
	}
	return nil, fmt.Errorf("the zip has no %s", name)
}

func get(ctx context.Context, url string, max int64) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, "GET", url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "gundil-music-updater")
	c := &http.Client{Timeout: 15 * time.Minute}
	res, err := c.Do(req)
	if err != nil {
		return nil, err
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return nil, fmt.Errorf("%s: %s", url, res.Status)
	}
	return io.ReadAll(io.LimitReader(res.Body, max))
}

// restartArgs: this program's arguments, less the -open the AppImage's
// launcher adds by itself.
func restartArgs() []string {
	args := os.Args[1:]
	if os.Getenv("APPIMAGE") != "" && len(args) > 0 && args[0] == "-open" {
		args = args[1:]
	}
	return args
}
