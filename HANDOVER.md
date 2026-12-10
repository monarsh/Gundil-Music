# Handover: Gundil Music

## Project
- Repo: `monarsh/Gundil-Music`. Branch: `main` only (default). Last code commit: `5cc4b94`.
- Parts: Go server, Python helper (ytmusicapi/yt-dlp), web UI (`web/`), Android WebView APK (`android/`).
- Release: Semantic Versioning `vMAJOR.MINOR.PATCH`. Latest: `v1.1.2` (2026-12-10). Each needs `docs/release-notes/<version>.md`.
- Rebuild: dispatch `build.yml` on ref `main`, input `{"version":"<version>"}`. Android versionCode = MAJOR*10000+MINOR*100+PATCH.
- After each fix or feature: publish a NEW release without asking (user rule, 2026-12-07). Self-update only installs a newly published release.
  - Bug fix: bump PATCH (v1.1.0 -> v1.1.1). New feature: bump MINOR (v1.1.x -> v1.2.0). Breaking change: bump MAJOR.
  - Write `docs/release-notes/<version>.md` and add the version's fixes and changes at the top of README.md "What's new" (user rule, 2026-12-07). Then push to `main`, cancel the push build, dispatch `build.yml` with the new version.
  - Wait for the build. If it fails, read the job log first, fix, and publish again. Then report.
- GitHub: use `gh api` REST only. GraphQL and the GitHub MCP tools are not available.
- New cloud session: first check `gh auth status`. The token needs the `workflow` scope to push workflow files.

## Answer style (user rule)
Simplified Technical English. Reply in English always.
1. Answer first. Then reason. Then steps.
2. Max 15 lines.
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
- Runners: GitHub-hosted (`ubuntu-24.04`, `windows-2025`) since 2026-12-07 (user rule). The self-hosted runners are no longer used by `build.yml`.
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
- CI on self-hosted runners only; no ARM server builds.

## Useful facts
- Release v1.0 files: linux-amd64, AppImage, windows zip, 3 Android APKs, install.sh, update-youtube.sh, SHA256SUMS.txt.
- Server log (install.sh): `journalctl --user -u gundil-music -f`.
- `web/sw.js`: bump the `gundil-shell-vN` cache name for each web change.
- CI emulator job: if it fails, read its crash output first. It was not flaky; it was the video poster crash.
- Artifact downloads are blocked by the proxy. Read job logs instead.
- `git fetch`/`git push` over SSH fail here (no key). Use HTTPS: run `gh auth setup-git`, then `git push https://github.com/monarsh/Gundil-Music.git main`.
- A push to `main` also starts `build.yml` (test only, no release). Cancel it before a release dispatch to free the runners.
