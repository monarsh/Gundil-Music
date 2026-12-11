#!/usr/bin/env bash
# Resets Gundil Music on a Linux server to a fresh start, from your computer over SSH.
#
#   scripts/deploy-reset.sh user@host [-y]
#
# Deletes the server's data: library, playlists, likes, history, accounts,
# settings and the linked YouTube account. The program and the YouTube
# libraries stay. A backup goes to ~/gundil-music-backup-<time>.tar.gz first.
#   -y   don't ask
set -euo pipefail

if [ "${1:-}" = --remote ]; then  # on the server
  export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"
  DATA="${XDG_CONFIG_HOME:-$HOME/.config}/gundil-music"
  systemctl --user stop gundil-music 2>/dev/null || true
  if [ -d "$DATA" ]; then
    backup="$HOME/gundil-music-backup-$(date +%Y%m%d-%H%M%S).tar.gz"
    tar -czf "$backup" -C "$(dirname "$DATA")" "$(basename "$DATA")"
    echo "Backup: $backup"
    rm -rf "$DATA"
  fi
  systemctl --user start gundil-music 2>/dev/null && echo "The server started with fresh data." \
    || echo "No gundil-music service here: install it with scripts/deploy-install.sh."
  exit 0
fi

SELF="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"
cd "$(dirname "$SELF")"
. ./deploy-common.sh
TARGET="" YES=0
for a in "$@"; do
  case "$a" in
    -y) YES=1 ;;
    -h | --help) sed -n '2,9p' "$SELF" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "unknown option $a" ;;
    *) TARGET="$a" ;;
  esac
done
need_target
confirm "This deletes all Gundil Music data on $TARGET (a backup is kept)."
say "Resetting $TARGET"
run_self
