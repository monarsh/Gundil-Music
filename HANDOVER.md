# Handover: Gundil Music

## Project
- Repo: `monarsh/Gundil-Music`. Branch: `main` only (default). Last code commit: `564c7a2`.
- Parts: Go server, Python helper (ytmusicapi/yt-dlp), web UI (`web/`), Android WebView APK (`android/`).
- Release: always `v1.0`. Rebuild: dispatch `build.yml` on ref `main`, input `{"version":"v1.0"}`.
- After each fix: rebuild v1.0, then check build status and report.
- GitHub: use `gh api` REST only. GraphQL and the GitHub MCP tools are not available.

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
- Get the user's OK before pushing to `main`.
- Commit messages end with `Co-Authored-By` and `Claude-Session` lines.
- No model IDs in commits.
- Runners: self-hosted only. Ask the user before using a GitHub-hosted runner.
- No iOS, macOS or ARM server builds (Pi, Orange Pi, Termux). Android APKs stay.

## Self-hosted runners (2026-12-03)
- Linux X64: `Gundil-PVE Runner 1`, `Gundil-PVE Runner 2`. Windows X64: `Gundil-PC Runner 1`, `Gundil-PC Runner 2`.
- Check: `gh api repos/monarsh/Gundil-Music/actions/runners`.
- Job ports: AppImage 8341, Windows 8342, emulator 8338/8339.

## Open issue: Android notification title
- Symptom: on HyperOS, the media card picture and audio change, the title does not.
- Done so far:
  - 300ms debounce on updates;
  - one shared static MediaSession, no `navigator.mediaSession` inside the app;
  - metadata has MEDIA_ID, DISPLAY_TITLE, DISPLAY_SUBTITLE, ALBUM, DURATION (`564c7a2`).
- Status: `564c7a2` is published in v1.0 (build success, 2026-11-30). Wait for the user's test.
- No user test result yet (checked 2026-12-02).
- If it still fails: ask for a screenshot and this output:
  `journalctl --user -u gundil-music --since today | grep "Android notification"`
- Code: `PlaybackService.java` (`refreshNow`, `describe`), `MainActivity.java` (`Bridge.update`, `playbackInfo`), `web/app.js` (`reportToAndroid`, `checkNotification`).

## Done this phase
- Tap cover or video to play or pause.
- Desktop full screen like YouTube Music (`body.desk-fs`, bar at bottom, idle hide, double-click).
- Android: resume after another app takes the audio (30 min), stay foreground 15 min when paused.
- Android: reload page with `?resume=1` when the WebView renderer dies.
- Android: one-time battery optimisation prompt.

## Useful facts
- Server log (install.sh): `journalctl --user -u gundil-music -f`.
- `web/sw.js`: bump the `gundil-shell-vN` cache name for each web change.
- CI emulator job is flaky. Fix: cancel the run, then rerun failed jobs.
- Artifact downloads are blocked by the proxy. Read job logs instead.
- `git fetch`/`git push` over SSH fail here (no key). Use HTTPS: run `gh auth setup-git`, then `git push https://github.com/monarsh/Gundil-Music.git main`.
- A push to `main` also starts `build.yml`. Push build of `73e426f` failed only in the emulator job; release skipped. Ignore it.
