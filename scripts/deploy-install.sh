#!/usr/bin/env bash
# Installs or updates Gundil Music on a Linux server, from your computer over SSH.
#
#   scripts/deploy-install.sh user@host [options]
#
#   --version vX.Y.Z   install this release, e.g. v1.2.0-beta.2 or v1.2.0
#   --production       install the newest production release
#                      (default: the newest release, pre-releases included)
#   --binary FILE      install this program file instead of a release
#   --build            build the program here with Go, for the server's CPU
#   --port N           port of the web app (default 8338)
#
# It runs scripts/install.sh on the server: mpv, PipeWire, Bluetooth, the
# YouTube libraries, the program in ~/.local/share/gundil-music, and a user
# service. Running it again updates the program and keeps your data.
set -euo pipefail
SELF="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"
cd "$(dirname "$SELF")"
. ./deploy-common.sh

TARGET="" VERSION="" PRODUCTION=0 BINARY="" BUILD=0 PORT=8338
while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="${2:?}"; shift ;;
    --production) PRODUCTION=1 ;;
    --binary) BINARY="${2:?}"; shift ;;
    --build) BUILD=1 ;;
    --port) PORT="${2:?}"; shift ;;
    -h | --help) sed -n '2,15p' "$SELF" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "unknown option $1" ;;
    *) TARGET="$1" ;;
  esac
  shift
done
need_target
case "$PORT" in *[!0-9]* | "") die "--port needs a number" ;; esac

say "Checking $TARGET"
ARCH="$(rsh_quiet uname -m)" || die "can't reach $TARGET over SSH"
case "$ARCH" in
  x86_64) GOARCH=amd64 ;;
  aarch64 | arm64) GOARCH=arm64 ;;
  armv7l | armv8l) GOARCH=arm GOARM=7 ;;
  *) die "unsupported server CPU: $ARCH" ;;
esac

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
PROG="$WORK/gundil-music-linux-$GOARCH"

sha256() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | awk '{print $1}'; }

if [ -n "$BINARY" ]; then
  [ -f "$BINARY" ] || die "no file $BINARY"
  cp "$BINARY" "$PROG"
elif [ "$BUILD" = 1 ]; then
  command -v go >/dev/null || die "--build needs Go installed here"
  say "Building for linux/$GOARCH"
  (cd .. && CGO_ENABLED=0 GOOS=linux GOARCH=$GOARCH GOARM=${GOARM:-} go build -trimpath -o "$PROG" .)
else
  [ "$GOARCH" = amd64 ] || die "releases have x86-64 programs only; use --build for $ARCH"
  if [ -z "$VERSION" ]; then
    api="https://api.github.com/repos/$REPO/releases?per_page=20"
    [ "$PRODUCTION" = 1 ] && api="https://api.github.com/repos/$REPO/releases/latest"
    # The first release that is not a draft (the list is newest first).
    VERSION="$(curl -fsSL "$api" | tr -d ' \n\r' | grep -o '"tag_name":"[^"]*"\|"draft":[a-z]*' |
      awk -F'"' '/tag_name/ {t = $4} /"draft":false/ && t != "" {print t; exit}')"
    [ -n "$VERSION" ] || die "GitHub gave no release"
  fi
  say "Downloading release $VERSION"
  base="https://github.com/$REPO/releases/download/$VERSION"
  curl -fL --progress-bar "$base/gundil-music-linux-amd64" -o "$PROG" || die "release $VERSION has no gundil-music-linux-amd64"
  curl -fsSL "$base/SHA256SUMS.txt" -o "$WORK/SHA256SUMS.txt"
  want="$(awk '$2 ~ /gundil-music-linux-amd64$/ {print $1}' "$WORK/SHA256SUMS.txt")"
  [ "$(sha256 "$PROG")" = "$want" ] || die "the download does not match SHA256SUMS.txt"
fi
chmod +x "$PROG"

say "Installing on $TARGET (sudo may ask for the server password)"
dir="/tmp/gundil-deploy-$$"
put "$dir" ./install.sh "$PROG"
rsh "cd '$dir' && GUNDIL_PORT=$PORT bash install.sh './$(basename "$PROG")'; s=\$?; rm -rf '$dir'; exit \$s"

say "Checking the server"
for _ in $(seq 20); do
  if info="$(rsh_quiet "curl -fsS http://127.0.0.1:$PORT/api/info" 2>/dev/null)"; then
    echo "Running: $(echo "$info" | grep -o '"version":"[^"]*"' | cut -d'"' -f4)"
    exit 0
  fi
  sleep 2
done
die "the server does not answer on port $PORT. Look at the log: ssh $TARGET journalctl --user -u gundil-music -n 50"
