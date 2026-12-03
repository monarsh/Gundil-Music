#!/usr/bin/env bash
# Builds every released server binary into ./dist (x86-64 only; no ARM builds).
# For a Pi or Termux, build your own, e.g. GOOS=linux GOARCH=arm64 go build .
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION="${VERSION:-$(git describe --tags --always 2>/dev/null || echo dev)}"
mkdir -p dist
build() { # name GOOS GOARCH [GOARM]
  echo "building $1"
  CGO_ENABLED=0 GOOS="$2" GOARCH="$3" GOARM="${4:-}" \
    go build -trimpath -ldflags "-s -w -X main.version=$VERSION" -o "dist/$1" .
}
build gundil-music-linux-amd64 linux amd64
build gundil-music-windows-amd64.exe windows amd64
ls -lh dist
