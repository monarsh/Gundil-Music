// Gundil Music is a YouTube Music style player you host yourself: one small
// server that streams the YouTube Music catalogue to a web app on every
// device, and can play through its own speakers or a Bluetooth speaker when
// it runs headless on a Raspberry Pi or Orange Pi.
package main

import (
	"context"
	"crypto/sha256"
	"embed"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"io/fs"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"runtime/debug"
	"strings"
	"syscall"
	"time"

	"github.com/monarsh/gundil-music/internal/bluetooth"
	"github.com/monarsh/gundil-music/internal/model"
	"github.com/monarsh/gundil-music/internal/player"
	"github.com/monarsh/gundil-music/internal/remote"
	"github.com/monarsh/gundil-music/internal/selfupdate"
	"github.com/monarsh/gundil-music/internal/server"
	"github.com/monarsh/gundil-music/internal/settings"
	"github.com/monarsh/gundil-music/internal/store"
	"github.com/monarsh/gundil-music/internal/users"
	"github.com/monarsh/gundil-music/internal/yt"
)

//go:embed web
var webFiles embed.FS

var version = "dev"

func env(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

func main() {
	home, _ := os.UserHomeDir()
	configDir, err := os.UserConfigDir()
	if err != nil {
		configDir = home
	}

	addr := flag.String("addr", env("GUNDIL_ADDR", ":8338"), "address to listen on")
	dataDir := flag.String("data", env("GUNDIL_DATA", filepath.Join(configDir, "gundil-music")),
		"folder for your library (likes, playlists, history)")
	auth := flag.String("auth", env("GUNDIL_AUTH", ""), "require a login, as user:password")
	python := flag.String("python", env("GUNDIL_PYTHON", ""), "Python 3 with ytmusicapi and yt-dlp (default: python3 in PATH)")
	helper := flag.String("helper", env("GUNDIL_HELPER", ""), "use this helper script instead of the built-in one")
	mpvPath := flag.String("mpv", env("GUNDIL_MPV", ""), "path to mpv (default: look in PATH)")
	cookies := flag.String("cookies", env("GUNDIL_COOKIES", ""), "cookies.txt for YouTube, if it asks this server to sign in")
	open := flag.Bool("open", runtime.GOOS == "windows", "open the app in the web browser once started")
	updateNow := flag.Bool("update-youtube", false, "update yt-dlp and ytmusicapi now, then exit")
	diagnose := flag.Bool("diagnose-youtube", false, "try each way of getting streams from YouTube on this network, print what works, then exit (optionally give a video id)")
	selfUpdate := flag.Bool("self-update", env("GUNDIL_SELF_UPDATE", "true") != "false", "install a new Gundil Music release by itself, then restart")
	autoUpdate := flag.Bool("auto-update", env("GUNDIL_AUTO_UPDATE", "true") != "false", "update yt-dlp and ytmusicapi daily when newer versions exist")
	showVersion := flag.Bool("version", false, "print the version and exit")
	version = withCommit(version)
	resetPassword := flag.String("reset-password", "", "set a Gundil Music account's password, as name:newpassword, then exit")
	modeFlag := flag.String("mode", env("GUNDIL_MODE", ""), "server, or client of the server given with -connect (remembered; also changeable in the app)")
	connect := flag.String("connect", env("GUNDIL_CONNECT", ""), "be a client of the Gundil Music server at this address, like 192.168.1.20 (remembered)")
	flag.Parse()
	restarted := os.Getenv("GUNDIL_RESTARTED") != ""
	if restarted {
		os.Unsetenv("GUNDIL_RESTARTED")
		*open = false // the browser is open already
	}

	if *showVersion {
		fmt.Println(version)
		return
	}
	if err := os.MkdirAll(*dataDir, 0o755); err != nil {
		log.Fatalf("cannot create data folder: %v", err)
	}

	if *cookies == "" {
		if p := filepath.Join(*dataDir, "cookies.txt"); fileExists(p) {
			*cookies = p
		}
	}
	if *cookies != "" {
		abs, _ := filepath.Abs(*cookies)
		os.Setenv("GUNDIL_COOKIES", abs) // read by the helper
		log.Printf("using YouTube cookies from %s", abs)
	}
	accts := users.Load(filepath.Join(*dataDir, "users.json"))
	if *resetPassword != "" {
		name, pw, _ := strings.Cut(*resetPassword, ":")
		if err := accts.SetPassword(name, pw, ""); err != nil {
			fmt.Fprintln(os.Stderr, "cannot set the password:", err)
			os.Exit(1)
		}
		fmt.Printf("Password for %s changed; it is signed out on every device.\n", name)
		return
	}
	// Settings chosen in the app; the command-line options are the defaults.
	cfg := settings.Load(filepath.Join(*dataDir, "settings.json"), settings.Settings{
		Region: os.Getenv("GUNDIL_REGION"), Language: os.Getenv("GUNDIL_LANG"), AutoUpdate: *autoUpdate,
	})
	applyEnv := func(c settings.Settings) {
		os.Setenv("GUNDIL_REGION", c.Region) // read by the helper
		os.Setenv("GUNDIL_LANG", c.Language)
	}
	applyEnv(cfg.Get())
	ytc, err := yt.New(*python, *helper, *dataDir)
	if err != nil {
		log.Fatalf("cannot set up the YouTube helper: %v", err)
	}
	if *diagnose {
		diagnoseYouTube(ytc, flag.Arg(0), *dataDir)
		ytc.Close()
		return
	}
	if *updateNow {
		fmt.Println("Updating YouTube support (yt-dlp, ytmusicapi)...")
		r, err := ytc.Update(context.Background(), true)
		ytc.Close()
		if err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Printf("%s: yt-dlp %s, ytmusicapi %s\n", r.Message, r.Versions["yt-dlp"], r.Versions["ytmusicapi"])
		fmt.Println("Restart Gundil Music if it is running, so it uses the new versions.")
		return
	}
	ytc.SetAudioQuality(cfg.Get().AudioQuality)
	ytc.SetCacheFor(cfg.Get().Region + "|" + cfg.Get().Language)
	ytc.LoadCache() // pages from the last run show at once while fresh ones load
	stopSaving := make(chan struct{})
	savedCache := make(chan struct{})
	go func() { ytc.KeepCacheSaved(stopSaving); close(savedCache) }()
	saveCache := func() {
		close(stopSaving)
		select {
		case <-savedCache:
		case <-time.After(5 * time.Second):
		}
	}
	st := store.New(filepath.Join(*dataDir, "library.json"))
	if *mpvPath == "" {
		// The Windows zip and the AppImage may carry mpv next to the program.
		if exe, err := os.Executable(); err == nil {
			for _, name := range []string{"mpv.exe", "mpv"} {
				if p := filepath.Join(filepath.Dir(exe), name); fileExists(p) {
					*mpvPath = p
					break
				}
			}
		}
	}
	pl := player.New(*mpvPath)
	bt := bluetooth.New()

	ln, err := net.Listen("tcp", *addr)
	for i := 0; err != nil && restarted && i < 60; i++ {
		// Restarted after an update: the old program may still hold the port.
		time.Sleep(500 * time.Millisecond)
		ln, err = net.Listen("tcp", *addr)
	}
	if err != nil {
		// Started again while already running (closing the browser window
		// leaves the server on): show the running one instead of failing.
		if u := runningAt(*addr); u != "" {
			log.Printf("Gundil Music is already running at %s", u)
			if *open {
				openBrowser(u)
				time.Sleep(time.Second) // let the browser start before exiting
			}
			return
		}
		log.Fatalf("cannot listen on %s: %v", *addr, err)
	}
	tcp := ln.Addr().(*net.TCPAddr)

	web, _ := fs.Sub(webFiles, "web")
	srv := &server.Server{YT: ytc, Store: st, Player: pl, BT: bt, Web: web, Version: version, WebBuild: webBuild(web), Auth: *auth, Port: tcp.Port, Settings: cfg,
		Users: accts, DataDir: *dataDir}
	srv.OnSettings = func(old, now settings.Settings) {
		ytc.SetAudioQuality(now.AudioQuality)
		if old.Region != now.Region || old.Language != now.Language {
			applyEnv(now)
			ytc.SetCacheFor(now.Region + "|" + now.Language)
			go ytc.Restart(false) // results in the new region and language
		}
	}

	pl.Resolve = srv.StreamURL
	pl.OnChange = srv.BroadcastPlayer
	pl.OnPlay = func(t model.Track) { srv.PlayerLibrary().AddHistory(t) }
	pl.Prefetch = srv.PlayerPrefetch // signed in, when YouTube asks for that
	ytc.OnSignInCheck(func(st yt.SignInCheck) {
		if st.Active {
			log.Printf("YouTube is asking this server to sign in (account works: %v, account signed out: %v, no account: %v)", st.AccountWorks, st.AccountFailed, st.NoAccount)
		} else {
			log.Printf("YouTube's sign-in check is over")
		}
		srv.Broadcast("info", map[string]any{"signInCheck": st})
	})
	pl.More = func(last model.Track) []model.Track {
		ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
		defer cancel()
		data, err := ytc.Call(ctx, "watch", map[string]string{"videoId": last.VideoID, "radio": "1"})
		if err != nil {
			log.Printf("autoplay: %v", err)
			return nil
		}
		var w struct {
			Tracks []model.Track `json:"tracks"`
		}
		json.Unmarshal(data, &w)
		out := w.Tracks[:0]
		for _, t := range w.Tracks {
			if !srv.PlayerLibrary().Disliked(t.VideoID) {
				out = append(out, t)
			}
		}
		return out
	}

	sw := remote.New(remote.DefaultPath(*dataDir))
	sw.Local, sw.Version, sw.Auth, sw.Port = srv.Handler(), version, *auth, tcp.Port
	sw.Pages, _ = fs.Sub(webFiles, "web")
	if *connect != "" || *modeFlag != "" {
		c := sw.Get()
		if *connect != "" {
			c = remote.Config{Mode: remote.Client, Server: *connect}
		}
		if *modeFlag != "" {
			c.Mode = *modeFlag
		}
		if _, err := sw.Set(c); err != nil {
			log.Fatalf("cannot set the mode: %v", err)
		}
	}
	sw.OnQuit = func() {
		log.Printf("quitting (asked from the app)")
		pl.Close()
		saveCache()
		ytc.Close()
		os.Exit(0)
	}
	sw.OnChange = func(old, now remote.Config) {
		if now.Mode == remote.Client {
			pl.Stop() // this computer's speakers now belong to the other server
			log.Printf("now a client of the server at %s", now.Server)
		} else {
			log.Printf("now the server")
			go logYouTubeStatus(ytc)
		}
	}
	serving := func() bool { return sw.Get().Mode == remote.Server }

	log.Printf("Gundil Music %s", version)
	go func() {
		// YouTube changes often; keep yt-dlp current. First check shortly
		// after start, then once a day, unless turned off in Settings.
		time.Sleep(3 * time.Minute)
		for {
			if cfg.Get().AutoUpdate && serving() {
				ctx, cancel := context.WithTimeout(context.Background(), 20*time.Minute)
				r, err := ytc.Update(ctx, false)
				cancel()
				if err != nil {
					log.Printf("YouTube auto-update: %v", err)
				} else {
					log.Printf("YouTube auto-update: %s", r.Message)
					if r.Updated {
						srv.Broadcast("info", map[string]bool{"youtubeUpdated": true})
					}
				}
			}
			time.Sleep(24 * time.Hour)
		}
	}()
	if *selfUpdate {
		go keepUpdated(func() bool {
			ps := pl.State()
			return (ps.Playing && !ps.Paused) || srv.StreamedWithin(10*time.Minute)
		}, func() {
			pl.Close()
			saveCache()
			ytc.Close()
		})
	}
	if serving() {
		go func() {
			logYouTubeStatus(ytc)
			srv.Warm() // Home and Explore ready before anyone opens them
		}()
	} else {
		log.Printf("client mode: using the server at %s (change it at http://localhost:%d/_gundil/ or with -mode server)", sw.Get().Server, tcp.Port)
	}
	if serving() && !pl.Available() {
		log.Printf("mpv not found: playing through this machine's speakers is disabled (browser playback still works)")
	}
	for _, u := range urls(tcp) {
		log.Printf("open %s", u)
	}
	if *open {
		go openBrowser(fmt.Sprintf("http://localhost:%d", tcp.Port))
	}

	go func() {
		sig := make(chan os.Signal, 1)
		signal.Notify(sig, os.Interrupt, syscall.SIGTERM)
		<-sig
		pl.Close()
		saveCache()
		ytc.Close()
		os.Exit(0)
	}()

	log.Fatal(http.Serve(ln, sw))
}

func logYouTubeStatus(ytc *yt.Client) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	status := ytc.Status(ctx)
	if e, ok := status["error"]; ok {
		log.Printf("YouTube Music is not ready: %v", e)
	} else if w, ok := status["warning"]; ok {
		log.Printf("warning: %v", w)
	} else {
		log.Printf("YouTube Music ready (ytmusicapi %v, yt-dlp %v, js %v)", status["ytmusicapi"], status["yt_dlp"], status["js"])
	}
}

func fileExists(p string) bool {
	st, err := os.Stat(p)
	return err == nil && !st.IsDir()
}

// runningAt returns the address of a Gundil Music already listening on
// addr's port on this computer, or "" if something else holds it.
func runningAt(addr string) string {
	_, port, err := net.SplitHostPort(addr)
	if err != nil {
		return ""
	}
	u := "http://localhost:" + port
	c := http.Client{Timeout: 5 * time.Second}
	res, err := c.Get("http://127.0.0.1:" + port + "/_gundil/mode")
	if err != nil {
		return ""
	}
	defer res.Body.Close()
	if res.Header.Get("X-Gundil-Instance") == "" {
		return ""
	}
	return u
}

// openBrowser shows the app in the default browser (desktop builds).
func openBrowser(url string) {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", url)
	case "darwin":
		cmd = exec.Command("open", url)
	default:
		cmd = exec.Command("xdg-open", url)
	}
	if err := cmd.Start(); err != nil {
		log.Printf("could not open a browser: %v", err)
		return
	}
	go cmd.Wait()
}

// urls lists the addresses the app can be reached at.
func urls(a *net.TCPAddr) []string {
	if a.IP != nil && !a.IP.IsUnspecified() {
		return []string{fmt.Sprintf("http://%s", a)}
	}
	out := []string{fmt.Sprintf("http://localhost:%d", a.Port)}
	addrs, _ := net.InterfaceAddrs()
	for _, ia := range addrs {
		if n, ok := ia.(*net.IPNet); ok && !n.IP.IsLoopback() && n.IP.To4() != nil {
			out = append(out, fmt.Sprintf("http://%s:%d", n.IP, a.Port))
		}
	}
	return out
}

// diagnoseYouTube looks one video up as each YouTube player, over IPv4 and
// IPv6 (and with a linked Google account, if there is one), tries a little
// of each kind of stream, and prints what YouTube serves this network.
func diagnoseYouTube(ytc *yt.Client, id, dataDir string) {
	if id == "" {
		id = "60ItHLz5WEA"
	}
	ctx := context.Background()
	if data, err := ytc.Call(ctx, "ping", nil); err == nil {
		fmt.Printf("Gundil Music %s, %s\n", version, data)
	}
	cookies, _ := filepath.Glob(filepath.Join(dataDir, "google-cookies.txt"))
	more, _ := filepath.Glob(filepath.Join(dataDir, "users", "*", "google-cookies.txt"))
	cookies = append(cookies, more...)
	fmt.Printf("Trying video %s; this takes a minute or two.\n\n", id)
	type way struct{ family, client, cookies string }
	var ways []way
	for _, fam := range []string{"IPv4", "IPv6"} {
		for _, c := range []string{"", "tv_samsung", "tv", "tv_downgraded", "visionos", "web_safari", "web", "web_embedded", "mweb", "android_vr", "ios"} {
			ways = append(ways, way{fam, c, ""})
		}
		if len(cookies) > 0 {
			for _, c := range []string{"", "tv", "web_embedded", "web_safari", "web"} {
				ways = append(ways, way{fam, c, cookies[0]})
			}
		}
	}
	var working []string
	for _, w := range ways {
		name := w.client
		if name == "" {
			name = "(default)"
		}
		if w.cookies != "" {
			name += " +account"
		}
		args := map[string]string{"videoId": id, "client": w.client, "family": w.family}
		if w.cookies != "" {
			args["cookies"] = w.cookies
		}
		label := fmt.Sprintf("%s %-22s", w.family, name)
		data, err := ytc.Call(ctx, "diagnose", args)
		if err != nil {
			fmt.Printf("%s %v\n", label, err)
			continue
		}
		var r struct {
			Line  string   `json:"line"`
			Works []string `json:"works"`
		}
		json.Unmarshal(data, &r)
		fmt.Printf("%s %s\n", label, r.Line)
		for _, k := range r.Works {
			working = append(working, fmt.Sprintf("%s %s (%s)", w.family, name, k))
		}
	}
	fmt.Println()
	if len(working) == 0 {
		fmt.Println("YouTube served no stream on this network in any of these ways.")
	} else {
		fmt.Println("Works: " + strings.Join(working, ", "))
	}
	fmt.Println("Copy everything above and send it to whoever helps you with Gundil Music.")
}

// webBuild fingerprints the web app's files, so open pages can tell when
// the server they talk to now has a different build of them.
func webBuild(web fs.FS) string {
	h := sha256.New()
	fs.WalkDir(web, ".", func(p string, d fs.DirEntry, err error) error {
		if err != nil || d.IsDir() {
			return nil
		}
		b, _ := fs.ReadFile(web, p)
		h.Write([]byte(p))
		h.Write(b)
		return nil
	})
	return hex.EncodeToString(h.Sum(nil))[:12]
}

// withCommit adds the git commit the server was built from, e.g.
// "v1.0 (0249478)": every release is v1.0, so the commit tells builds apart.
func withCommit(v string) string {
	info, ok := debug.ReadBuildInfo()
	if !ok {
		return v
	}
	for _, s := range info.Settings {
		if s.Key == "vcs.revision" && len(s.Value) >= 7 {
			return v + " (" + s.Value[:7] + ")"
		}
	}
	return v
}

// keepUpdated installs each new release of Gundil Music and restarts into it.
// It checks shortly after start and then every 6 hours, and waits to
// restart until nothing plays (busy) so no song is cut off.
func keepUpdated(busy func() bool, stop func()) {
	own := selfupdate.Commit()
	if own == "" {
		log.Printf("self-update: off (a development build)")
		return
	}
	time.Sleep(5 * time.Minute)
	for ; ; time.Sleep(6 * time.Hour) {
		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Minute)
		rel, err := selfupdate.Latest(ctx)
		if err != nil || !rel.Newer(own) {
			cancel()
			if err != nil {
				log.Printf("self-update: %v", err)
			}
			continue
		}
		t, err := selfupdate.FindTarget(rel)
		if err != nil {
			cancel()
			log.Printf("self-update: a new release is out, but %v", err)
			continue
		}
		log.Printf("self-update: installing release %.7s in %s", rel.Commit, t.Path)
		err = selfupdate.Install(ctx, rel, t)
		cancel()
		if err != nil {
			log.Printf("self-update: %v", err)
			continue
		}
		for busy() {
			time.Sleep(time.Minute)
		}
		log.Printf("self-update: installed; restarting")
		stop()
		if err := selfupdate.Restart(t); err != nil {
			log.Fatalf("self-update: cannot restart: %v", err) // a service manager starts the new one
		}
		os.Exit(0) // Windows: the new program has started
	}
}
