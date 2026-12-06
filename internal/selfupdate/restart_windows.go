//go:build windows

package selfupdate

import (
	"os"
	"os/exec"
	"syscall"
)

// Restart starts the updated program with the same arguments, in a console
// window of its own. The caller must then exit: the new program waits for
// this one to free the port.
func Restart(t *Target) error {
	cmd := exec.Command(t.Path, restartArgs()...)
	cmd.Env = append(os.Environ(), "GUNDIL_RESTARTED=1")
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: 0x00000010} // CREATE_NEW_CONSOLE
	return cmd.Start()
}
