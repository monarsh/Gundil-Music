package selfupdate

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestNewer(t *testing.T) {
	pub := time.Date(2026, 12, 6, 7, 0, 0, 0, time.UTC)
	r := &Release{Commit: "5cc4b94abcdef0123", Published: pub}
	for own, want := range map[string]bool{"": false, "5cc4b94abcdef0123": false, "5cc4b94": false, "0249478aaaa": true} {
		if got := r.Newer(own, pub.Add(-time.Hour)); got != want {
			t.Errorf("Newer(%q) = %v, want %v", own, got, want)
		}
	}
	if r.Newer("8c96c48aaaa", pub.Add(time.Hour)) {
		t.Error("a build made after the release went back to it")
	}
}

func TestInstall(t *testing.T) {
	bin := []byte("new program")
	sum := sha256.Sum256(bin)
	mux := http.NewServeMux()
	mux.HandleFunc("/bin", func(w http.ResponseWriter, r *http.Request) { w.Write(bin) })
	mux.HandleFunc("/sums", func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, "%s  gundil-music-linux-amd64\n", hex.EncodeToString(sum[:]))
	})
	srv := httptest.NewServer(mux)
	defer srv.Close()

	path := filepath.Join(t.TempDir(), "gundil-music")
	os.WriteFile(path, []byte("old program"), 0o755)
	rel := &Release{Commit: "abc1234", Assets: map[string]string{
		"gundil-music-linux-amd64": srv.URL + "/bin", "SHA256SUMS.txt": srv.URL + "/sums"}}
	tg := &Target{Path: path, Asset: "gundil-music-linux-amd64"}
	if err := Install(context.Background(), rel, tg); err != nil {
		t.Fatal(err)
	}
	if got, _ := os.ReadFile(path); string(got) != string(bin) {
		t.Fatalf("file = %q", got)
	}

	bin = []byte("tampered")
	os.WriteFile(path, []byte("old program"), 0o755)
	if err := Install(context.Background(), rel, tg); err == nil {
		t.Fatal("a file that doesn't match SHA256SUMS.txt was installed")
	}
	if got, _ := os.ReadFile(path); string(got) != "old program" {
		t.Fatalf("file changed to %q", got)
	}

	delete(rel.Assets, "SHA256SUMS.txt")
	if err := Install(context.Background(), rel, tg); err == nil {
		t.Fatal("installed without SHA256SUMS.txt")
	}
}

func TestCheckNowUpToDate(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `{"target_commitish":"abc1234def","assets":[]}`)
	}))
	defer srv.Close()
	old := ReleaseURL
	ReleaseURL = srv.URL
	defer func() { ReleaseURL = old }()

	u := &Updater{Production: func() bool { return true }}
	u.st.Commit, u.st.Enabled = "abc1234def", true
	st := u.CheckNow()
	if st.Message != "The server is up to date." || st.Busy || st.Latest != "abc1234def" {
		t.Fatalf("status = %+v", st)
	}
	if New().CheckNow().Message == "" {
		t.Fatal("a development build says nothing")
	}
}

func TestLatestPrerelease(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, `[
			{"tag_name":"v1.3.0-beta.1","target_commitish":"ddd","draft":true},
			{"tag_name":"v1.2.0-beta.1","target_commitish":"bbb","prerelease":true,"published_at":"2026-12-10T10:00:00Z"},
			{"tag_name":"v1.1.1","target_commitish":"aaa","published_at":"2026-12-09T10:00:00Z"}]`)
	}))
	defer srv.Close()
	old := ReleasesURL
	ReleasesURL = srv.URL
	defer func() { ReleasesURL = old }()
	rel, err := Latest(context.Background(), true)
	if err != nil || rel.Tag != "v1.2.0-beta.1" || rel.Commit != "bbb" {
		t.Fatalf("rel = %+v, err = %v", rel, err)
	}
}
