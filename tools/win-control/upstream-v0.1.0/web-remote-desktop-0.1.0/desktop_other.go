//go:build !windows

package main

import (
	"errors"
	"fmt"
	"os"
	"sync"
)

// Stand-ins so the desktop code builds and its server is tested off Windows.
// The desktop app itself is Windows-only.

var errDesktopWindowsOnly = errors.New("PocketBridge Desktop windows, tray and autostart are available only on Windows")

type otherPlatform struct {
	mu   sync.Mutex
	done chan struct{}
	once sync.Once
}

func newDesktopPlatform() *otherPlatform { return &otherPlatform{done: make(chan struct{})} }

func (p *otherPlatform) attach(*desktopApp)              {}
func (p *otherPlatform) OpenControlWindow() error        { return errDesktopWindowsOnly }
func (p *otherPlatform) OpenAppWindow(string) error      { return errDesktopWindowsOnly }
func (p *otherPlatform) OpenFolder(string) error         { return errDesktopWindowsOnly }
func (p *otherPlatform) Autostart() bool                 { return false }
func (p *otherPlatform) SetAutostart(bool) error         { return errDesktopWindowsOnly }
func (p *otherPlatform) AllowFirewall() error            { return errDesktopWindowsOnly }
func (p *otherPlatform) Quit()                           { p.once.Do(func() { close(p.done) }) }
func (p *otherPlatform) runTray(*desktopApp)             { <-p.done }
func setAppUserModelID(string)                           {}
func stampShortcut(string, string) error                 { return errDesktopWindowsOnly }
func runControlWindow(string) int                        { return 3 }
func desktopFail(msg string)                             { fmt.Fprintln(os.Stderr, msg) }
