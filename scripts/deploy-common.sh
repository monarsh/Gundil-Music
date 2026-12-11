# Shared by the deploy scripts. They run on your computer and work on a
# Linux server over SSH. Extra ssh/scp options: GUNDIL_SSH_OPTS, for example
#   GUNDIL_SSH_OPTS="-o Port=2222 -i ~/.ssh/pi_key" scripts/deploy-install.sh pi@192.168.1.20
# Log in as the user that runs Gundil Music on the server, not as root.

REPO="monarsh/Gundil-Music"
read -r -a SSH_OPTS <<<"${GUNDIL_SSH_OPTS:-}"

die() { echo "error: $*" >&2; exit 1; }
say() { echo "==> $*"; }

need_target() {
  [ -n "${TARGET:-}" ] || die "give the server as user@host (see --help)"
  case "$TARGET" in root@*) die "log in as the normal user that runs Gundil Music, not root" ;; esac
  command -v ssh >/dev/null && command -v scp >/dev/null || die "ssh and scp are needed"
}

# rsh CMD: run a command on the server, with a terminal so sudo can ask for a password.
rsh() { ssh -t ${SSH_OPTS[@]+"${SSH_OPTS[@]}"} "$TARGET" "$@"; }
# rsh_quiet CMD: run a command on the server and capture its output.
rsh_quiet() { ssh ${SSH_OPTS[@]+"${SSH_OPTS[@]}"} "$TARGET" "$@"; }

# put DIR FILE...: copy files into a new folder DIR on the server.
put() {
  local dir="$1"; shift
  rsh_quiet "mkdir -p '$dir'" || die "can't reach $TARGET over SSH"
  scp -q ${SSH_OPTS[@]+"${SSH_OPTS[@]}"} "$@" "$TARGET:$dir/" || die "copying files to $TARGET failed"
}

# run_self ARGS...: copy this script to the server and run it there with --remote.
run_self() {
  local dir="/tmp/gundil-deploy-$$"
  put "$dir" "$SELF"
  rsh "bash '$dir/$(basename "$SELF")' --remote $(printf '%q ' "$@"); s=\$?; rm -rf '$dir'; exit \$s"
}

confirm() {
  [ "${YES:-}" = 1 ] && return 0
  local a
  read -r -p "$1 Type yes to go on: " a
  [ "$a" = yes ] || die "stopped, nothing changed"
}
