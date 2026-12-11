#!/usr/bin/env bash
# Removes Gundil Music from a Linux server, from your computer over SSH.
#
#   scripts/deploy-uninstall.sh user@host [-y] [--purge]
#
# Removes the service, the program, the YouTube libraries
# (~/.local/share/gundil-music) and the headless Bluetooth settings.
# Your data (~/.config/gundil-music) stays, so a new install keeps it.
#   --purge   also delete the data (a backup goes to ~/gundil-music-backup-<time>.tar.gz)
#   -y        don't ask
# Shared packages (mpv, PipeWire, BlueZ, Python) stay installed.
set -euo pipefail

if [ "${1:-}" = --remote ]; then  # on the server
  PURGE="${2:-0}"
  export XDG_RUNTIME_DIR="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}"
  APP="$HOME/.local/share/gundil-music"
  DATA="${XDG_CONFIG_HOME:-$HOME/.config}/gundil-music"
  UNIT="$HOME/.config/systemd/user/gundil-music.service"
  systemctl --user disable --now gundil-music 2>/dev/null || true
  rm -f "$UNIT"
  systemctl --user daemon-reload 2>/dev/null || true
  if [ "$(readlink /usr/local/bin/gundil-music 2>/dev/null)" = "$APP/bin/gundil-music" ]; then
    sudo rm -f /usr/local/bin/gundil-music
  fi
  rm -rf "$APP"
  rm -f "$HOME/.config/wireplumber/wireplumber.conf.d/80-gundil-headless-bluetooth.conf" \
        "$HOME/.config/wireplumber/bluetooth.lua.d/80-gundil-headless-bluetooth.lua"
  echo "Removed the service, the program and the YouTube libraries."
  if [ "$PURGE" = 1 ] && [ -d "$DATA" ]; then
    backup="$HOME/gundil-music-backup-$(date +%Y%m%d-%H%M%S).tar.gz"
    tar -czf "$backup" -C "$(dirname "$DATA")" "$(basename "$DATA")"
    rm -rf "$DATA"
    echo "Deleted the data. Backup: $backup"
  elif [ -d "$DATA" ]; then
    echo "Kept the data in $DATA."
  fi
  exit 0
fi

SELF="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"
cd "$(dirname "$SELF")"
. ./deploy-common.sh
TARGET="" YES=0 PURGE=0
for a in "$@"; do
  case "$a" in
    -y) YES=1 ;;
    --purge) PURGE=1 ;;
    -h | --help) sed -n '2,11p' "$SELF" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "unknown option $a" ;;
    *) TARGET="$a" ;;
  esac
done
need_target
if [ "$PURGE" = 1 ]; then confirm "This removes Gundil Music and deletes its data on $TARGET (a backup is kept)."
else confirm "This removes Gundil Music from $TARGET. The data stays."; fi
say "Uninstalling from $TARGET"
run_self "$PURGE"
