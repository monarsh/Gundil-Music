# Handover: Gundil Music

## Project
- Repo: `monarsh/Gundil-Music`. Branch: `main` only (default). Last code commit: see `git log`.
- Parts: Go server, Python helper (ytmusicapi/yt-dlp), web UI (`web/`), Android WebView APK (`android/`).
- Release: Semantic Versioning `vMAJOR.MINOR.PATCH[-beta.N]`. Each version needs `docs/release-notes/<version>.md`.
- Latest production: `v1.1.1` (2026-12-10). Latest pre-release: `v1.2.0-beta.6` (2026-12-12).
- Release rules (user rule, 2026-12-10, restated 2026-12-11):
  - Every fix or change: publish a pre-release with a tag, without asking. Example: `v1.1.2-beta.1`, then `-beta.2`.
  - Bug fix: next PATCH. New feature: next MINOR. Breaking change: next MAJOR. Then `-beta.N`.
  - Production release only when the user asks. It concludes the pre-releases before it (e.g. `v1.2.0`).
  - On a production release: add its concluded notes at the top of `releases.md`.
  - Every publish: write `docs/release-notes/<version>.md` and add the version at the top of README.md "What's new".
  - After every fix or change: update HANDOVER.md, commit, push to `main` (and the session branch).
  - Use GitHub runners when a build is needed. Public repo: GitHub-hosted. Private repo: self-hosted.
  - A change to HANDOVER.md alone needs no pre-release.
  - Then cancel the push build and dispatch `build.yml` (ref `main`, input `version`). Wait for it; on failure read the job log, fix, publish again.
- Update channel (v1.2.0-beta.1): server setting `updateChannel` = `prerelease` (default) or `production`. Settings → Server → Gundil Music updates (admin only).
  - Server: `selfupdate.Latest(ctx, pre)`. pre reads `/releases?per_page=30` and takes the newest published non-draft; else `/releases/latest`.
  - `/api/info` gives `updateChannel`. The page calls `GundilAndroid.setUpdateChannel(ch)`; the app keeps it in prefs `updateChannel` for `Updater.java`.
  - Devices on v1.1.1 follow production only. They get the channel feature with the next production release.
- Car layout (v1.2.0-beta.2, user photo of YouTube Music on an Android car head unit): `landLayout()` in `app.js` sets `#app.land` for landscape, width >= 761, height <= 800, and a touch screen or the Android app. CSS block `#app.land` at the end of `style.css`: bottom nav, Back button (`#land-back`), two fixed columns on album and playlist pages (`--land-h`, `--land-text`), extra Shuffle button (`.land-only`). Test it with Playwright by forcing `any-pointer: coarse` (scratchpad `car.js`).
- Deploy scripts (v1.2.0-beta.3; moved into `scripts/` with a `deploy-` prefix in v1.2.0-beta.4 at user request, no `scripts/deploy/` folder): `scripts/deploy-{install,reset,uninstall}.sh user@host`, shared `deploy-common.sh`. They run on the user's computer and use ssh/scp (`GUNDIL_SSH_OPTS` for options). install copies `scripts/install.sh` + the program (release download checked against SHA256SUMS, `--build`, or `--binary`) and runs it. reset and uninstall copy themselves and run with `--remote`. Data: `~/.config/gundil-music`; program: `~/.local/share/gundil-music`. Tested here with stub ssh/scp/systemctl/sudo (no sshd in the container), not on a real server.
- Power (v1.2.0-beta.5):
  - Web: `awake()` = `S.visible && !document.hidden`. `#app.asleep` pauses CSS animations; `renderProgress`, sleep-timer redraw and the offline ping skip work while not awake; `awakeChanged()` redraws.
  - Web Battery saver: local setting `saver` = auto | on | off. `saverOn()` uses `power.phone` (Android `GundilAndroid.powerSave()` + `window.gundilPowerSave(on)` from `ACTION_POWER_SAVE_MODE_CHANGED`) and `power.low` (`navigator.getBattery`, <20% not charging). `#app.saver` stops decorations; `videoActive()` is false.
  - Android `PlaybackService`: wake and Wi-Fi locks only while playing. While interrupted, `AudioPlaybackCallback` (API 26+) takes a 10 s wake lock and checks; the poll runs every 5 s, 2 s after a first quiet check.
  - Android `Updater.goodTime()`: hourly download only on an unmetered network, Battery Saver off, battery >= 20% or charging. Manual check ignores it.
  - v1.2.0-beta.6 (user: "not battery saver, reduce battery usage"): `eventsAwake()` closes the EventSource 60 s after the page is not awake, unless the server's speaker plays; reopens on return and reloads `state`. Called from `awakeChanged()` and `renderPlayer()`. `let events` is declared at the top of app.js (TDZ).
  - `streamingNow()` goes to Android in each report (`streaming`); `PlaybackService` holds the Wi-Fi lock only while playing and streaming. The page sends a report on audio `progress` (deduplicated).
  - The Battery saver setting from beta.5 stays. Ask the user before removing it.
  - Not tested on a real phone here (no Android SDK in the container); the CI emulator test runs playback.
- Maven Central answered 429 (Too Many Requests) twice on GitHub-hosted runners. Fix (2026-12-11): `android/settings.gradle` reads Google's copy of Maven Central first, setup-java caches Gradle, and each gradle build tries 3 times.
- Publish order: a pre-release must be published after the one before it. The prerelease channel takes the newest `published_at`; a late older build would be installed over a newer one. Wait for each release build before dispatching the next.
- `build.yml`: a version with `-` is published as a pre-release and not marked latest. A version without `-` becomes latest.
- Android versionCode = MAJOR*1000000 + MINOR*10000 + PATCH*100 + n. n = pre-release number (max 98), or 99 for production.
- Runners: `build.yml` picks by visibility. Public repo: GitHub-hosted (`ubuntu-24.04`, `windows-2025`). Private repo: self-hosted (`self-hosted, Linux, X64` and `self-hosted, Windows, X64`). Repo is public now.
- Broken drafts: 3 draft releases `v1.1.2` (0 assets) were left by a GitHub 500 error. This session can't delete releases (403). The user deletes them on GitHub. No tag `v1.1.2` exists.
- GitHub: use `gh api` REST only. GraphQL and the GitHub MCP tools are not available.
- New cloud session: first check `gh auth status`. The token needs the `workflow` scope to push workflow files.

## Answer style (user rule, restated 2026-12-11; the user writes it in Malay)
Simplified Technical English. Reply in English always.
1. Answer first. Then reason. Then steps.
2. Fit in one screen. Max 15 lines.
3. One idea per sentence. Max 20 words.
4. Active voice. Steps as commands.
5. One word per meaning. No synonyms.
6. No preamble, proverbs or empty sentences.
7. Do not repeat the user's question.

## Rules
- No PR unless the user asks.
- Push to `main` without asking (user rule, 2026-12-04).
- Commit messages end with `Co-Authored-By` and `Claude-Session` lines.
- No model IDs in commits.
- No iOS, macOS or ARM server builds (Pi, Orange Pi, Termux). Android APKs stay.

## Old self-hosted runners (2026-12-04, not used by build.yml since 2026-12-07)
- Linux X64: `Gundil-PVE Runner 1`, `Gundil-PVE Runner 2`. Windows X64: `RnD-PC Runner 1`, `RnD-PC Runner 2`.
- All 4 pass a full build (push build of `2f441c2`). Nothing is missing.
- List: `gh api repos/monarsh/Gundil-Music/actions/runners`.
- Check tools on Windows runners: `gh workflow run runner-check.yml` (`.github/workflows/runner-check.yml`).
- Job ports: AppImage 8341, Windows 8342, emulator 8338/8339.
- Both Linux runners: one Proxmox LXC (24 GB RAM, 30 cores), same home `/home/user`. `/dev/kvm` is passed in.
- services.gradle.org (Cloudflare) times out from the runners. The workflow gets Gradle from GitHub (`gradle/gradle-distributions`).
- Windows runners (RnD-PC): Git Bash, git, curl, Python 3.14 + pip, gh, tar.exe, 7-Zip; PowerShell policy RemoteSigned; `core.longpaths` true; 764 GB free on D:.
- The workflow still copes with the old PC's limits: `shell: cmd` steps, `tar.exe` when 7z is missing, Git Bash first in PATH (plain `bash` can be WSL).
- Git Bash's own curl prints a "Debug-enabled" warning. Harmless.
- Emulator test prints the crash buffer, System.err and tombstones at the end. Read these first when it fails.

## Open issue: Android notification title
- Symptom: on HyperOS, the media card picture and audio change, the title does not.
- Done so far:
  - 300ms debounce on updates;
  - one shared static MediaSession, no `navigator.mediaSession` inside the app;
  - metadata has MEDIA_ID, DISPLAY_TITLE, DISPLAY_SUBTITLE, ALBUM, DURATION (`564c7a2`).
- Status: v1.0 holds `4b89965` (2026-12-03), which includes the `564c7a2` card fix. Wait for the user's test.
- No test result yet (2026-12-04). The user was told how to test: install the v1.0 arm64 APK, skip a song, check the card title.
- If it still fails: ask for a screenshot and this output:
  `journalctl --user -u gundil-music --since today | grep "Android notification"`
- Code: `PlaybackService.java` (`refreshNow`, `describe`), `MainActivity.java` (`Bridge.update`, `playbackInfo`), `web/app.js` (`reportToAndroid`, `checkNotification`).

## Done: in-app Google sign-in (`0249478`, 2026-12-06)
- Android Link dialog: "Sign in with Google" opens `GoogleSignInActivity`, reads YouTube cookies, page sends them to `PUT /api/google`.
- v1.0 holds `5cc4b94`; all jobs passed. The user confirmed it works (2026-12-06).
- About shows "v1.0 (commit)". Use it to check which server build runs.
- install.sh now restarts the service. Before, an update kept the old server running.
- Risk: Google may block sign-in in a WebView. The UA drops "; wv". Fallback: cookies.txt.

## Self-update (2026-12-06)
- Server: `internal/selfupdate`, `keepUpdated` in `main.go`. Compares the release `target_commitish` with its own build commit. Checks 2 min after start, then every hour (`selfupdate.Updater`). About → Check for updates: `POST /api/selfupdate` (admin) installs and restarts at once.
- Linux restart uses `syscall.Exec`, so the PID stays the same. Windows starts a new process and exits. The new process retries the port for 30 s (`GUNDIL_RESTARTED`).
- `install.sh` now puts the binary in `~/.local/share/gundil-music/bin`, with a symlink in `/usr/local/bin`. The old root-owned binary cannot update itself: rerun `install.sh` once.
- Client mode: the desktop program also updates itself; the button calls `POST /_gundil/update` (local only).
- Never downgrades: updates only when the release `published_at` is after the build's commit time (Go `vcs.time`; Android `gundil.built` meta-data from `-Pbuilt`).
- CI test server runs with `-self-update=false`. Without it, it once replaced itself with the older release mid-test, and the emulator test failed.
- Android: `Updater.java`. Checks hourly while running; `GundilAndroid.checkUpdate()` from About installs at once. The APK commit comes from the `gundil.commit` meta-data (`-Pcommit` in CI). Debug builds never update.
- Both follow GitHub's latest release (`releases/latest`), not the `v1.0` tag (`c042679` still followed `v1.0`; fixed after it).
- Android installs with PackageInstaller. The first update prompts; on Android 12+ later updates are silent in the background.

## Done this phase
- Tap cover or video to play or pause.
- Desktop full screen like YouTube Music (`body.desk-fs`, bar at bottom, idle hide, double-click).
- Android: resume after another app takes the audio (30 min), stay foreground 15 min when paused.
- Android: reload page with `?resume=1` when the WebView renderer dies.
- Android: one-time battery optimisation prompt.
- Android: `getDefaultVideoPoster()` returns a 1x1 bitmap. A null poster crashed the app in the WebView (`4b89965`).
- No ARM server builds.

## Useful facts
- Release v1.0 files: linux-amd64, AppImage, windows zip, 3 Android APKs, install.sh, update-youtube.sh, SHA256SUMS.txt.
- Server log (install.sh): `journalctl --user -u gundil-music -f`.
- `web/sw.js`: bump the `gundil-shell-vN` cache name for each web change.
- CI emulator job: if it fails, read its crash output first. Known flake (2026-12-12): "Killing com.gundil.music ... depends on provider com.google.android.gms ... in dying proc": the emulator's Play services died, not our code. Re-run the failed jobs.
- (older note) CI emulator job: It was not flaky; it was the video poster crash.
- Artifact downloads are blocked by the proxy. Read job logs instead.
- `git fetch`/`git push` over SSH fail here (no key). Use HTTPS: run `gh auth setup-git`, then `git push https://github.com/monarsh/Gundil-Music.git main`.
- A push to `main` also starts `build.yml` (test only, no release). Cancel it before a release dispatch to free the runners.
