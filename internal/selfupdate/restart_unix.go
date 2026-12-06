//go:build !windows

package selfupdate

import (
	"os"
	"syscall"
)

// Restart runs the updated program in place of this one, with the same
// arguments: same process, so a service manager sees no stop. It returns
// only on failure. Close the listener and helpers first.
func Restart(t *Target) error {
	args := restartArgs()
	return syscall.Exec(t.Path, append([]string{t.Path}, args...), append(os.Environ(), "GUNDIL_RESTARTED=1"))
}
