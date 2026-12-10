package selfupdate

import (
	"context"
	"log"
	"os"
	"sync"
	"time"
)

// Every is how often Run looks for a new release.
const Every = time.Hour

// Status is what the updater last did, for the app's About screen.
type Status struct {
	Enabled bool      `json:"enabled"`
	Commit  string    `json:"commit,omitempty"` // this program's
	Latest  string    `json:"latest,omitempty"` // the release's
	Checked time.Time `json:"checked,omitempty"`
	Busy    bool      `json:"busy"` // checking or installing now
	Message string    `json:"message,omitempty"`
}

// Updater installs new releases: every hour (Run) and when asked (CheckNow).
type Updater struct {
	// Playing: something plays, so an hourly update waits to restart.
	Playing func() bool
	// Stop closes the player and helpers before the restart.
	Stop func()
	// Auto: hourly checks are on (CheckNow works either way).
	Auto bool
	// Production: follow production releases only, not pre-releases.
	Production func() bool

	mu    sync.Mutex
	st    Status
	built time.Time
	busy  sync.Mutex
}

// New returns an updater for this program.
func New() *Updater {
	u := &Updater{}
	u.st.Commit = Commit()
	u.built = Built()
	u.st.Enabled = u.st.Commit != ""
	return u
}

// Status says what the updater last did.
func (u *Updater) Status() Status {
	u.mu.Lock()
	defer u.mu.Unlock()
	return u.st
}

func (u *Updater) set(f func(*Status)) {
	u.mu.Lock()
	f(&u.st)
	u.mu.Unlock()
}

// Run checks shortly after start and then every hour.
func (u *Updater) Run() {
	if !u.st.Enabled {
		log.Printf("self-update: off (a development build)")
		return
	}
	if !u.Auto {
		log.Printf("self-update: hourly checks off (-self-update=false)")
		return
	}
	time.Sleep(2 * time.Minute)
	for ; ; time.Sleep(Every) {
		u.check()
	}
}

// CheckNow checks at once, without waiting for the hour; if there is a new
// release it installs it and restarts right away (the person asked for it).
// It returns once it knows the outcome; a restart then follows in a moment.
func (u *Updater) CheckNow() Status {
	if !u.st.Enabled {
		return Status{Message: "This is a development build: it doesn't update itself."}
	}
	if !u.busy.TryLock() {
		return u.Status() // already checking
	}
	done := make(chan struct{})
	go func() {
		defer u.busy.Unlock()
		u.run(false, done)
	}()
	<-done
	return u.Status()
}

func (u *Updater) check() {
	u.busy.Lock()
	defer u.busy.Unlock()
	u.run(true, nil)
}

// run checks and installs. hourly: wait for the music to stop before
// restarting. done (if not nil) is closed once the outcome is known.
func (u *Updater) run(hourly bool, done chan struct{}) {
	tell := func(msg string) {
		u.set(func(s *Status) { s.Message, s.Busy = msg, false })
		if done != nil {
			close(done)
			done = nil
		}
	}
	defer func() { // whatever happens, answer CheckNow
		if done != nil {
			close(done)
		}
	}()
	u.set(func(s *Status) { s.Busy = true })

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Minute)
	defer cancel()
	rel, err := Latest(ctx, u.Production == nil || !u.Production())
	if err != nil {
		log.Printf("self-update: %v", err)
		tell("The server couldn't check for updates: " + err.Error())
		return
	}
	u.set(func(s *Status) { s.Latest, s.Checked = rel.Commit, time.Now() })
	if !rel.Newer(u.st.Commit, u.built) {
		tell("The server is up to date.")
		return
	}
	t, err := FindTarget(rel)
	if err != nil {
		log.Printf("self-update: a new release is out, but %v", err)
		tell("A new release is out, but " + err.Error() + ".")
		return
	}
	log.Printf("self-update: installing release %s (%.7s) in %s", rel.Tag, rel.Commit, t.Path)
	u.set(func(s *Status) { s.Message = "Downloading the new release…" })
	if err := Install(ctx, rel, t); err != nil {
		log.Printf("self-update: %v", err)
		tell("Couldn't update the server: " + err.Error())
		return
	}
	if hourly {
		tell("The new release is installed; it starts when nothing plays.")
		for u.Playing != nil && u.Playing() {
			time.Sleep(time.Minute)
		}
	} else {
		tell("The server is updated and restarts now…")
		time.Sleep(2 * time.Second) // let the answer reach the app
	}
	log.Printf("self-update: installed; restarting")
	if u.Stop != nil {
		u.Stop()
	}
	if err := Restart(t); err != nil {
		log.Fatalf("self-update: cannot restart: %v", err) // a service manager starts the new one
	}
	os.Exit(0) // Windows: the new program has started
}
