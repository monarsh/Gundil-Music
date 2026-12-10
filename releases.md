# Gundil Music production releases

Each production release concludes the pre-releases before it. Newest first.
Full notes of every release, pre-releases included:
[docs/release-notes](docs/release-notes).

## v1.1.1 (2026-12-10)

- **Fix:** on landscape screens (Android car head units, phones turned
  sideways), album and playlist pages hid the Play, Edit, Download and ⋮
  buttons behind the player bar. The cover now shrinks to fit the screen.
- **Fix:** song titles and artists disappeared in a narrow song list. The list
  now hides the album column and the like buttons first.

## v1.1.0 (2026-12-06)

- **New: self-update.** The server, the AppImage, the Windows program and the
  Android app check for a new release every hour and install it.
  **About → Check for updates** installs at once.
- **New: Sign in with Google in the Android app.** Link your YouTube Music
  account without exporting a cookies.txt file.
- **New: About shows the build commit** of the server and the Android app.
- **Fix:** `install.sh` now restarts the server, so an update runs the new
  program. It keeps the program in `~/.local/share/gundil-music/bin`, so the
  server can update itself.
- **Fix:** self-update never goes back to an older release.

## v1.0 (2026-12-03)

- The first release. See [docs/release-notes/v1.0.md](docs/release-notes/v1.0.md).
