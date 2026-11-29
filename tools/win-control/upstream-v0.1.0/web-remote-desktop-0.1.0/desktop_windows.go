//go:build windows

package main

// Windows side of PocketBridge Desktop: the tray icon, the control window
// (WebView2 in a child process, an Edge app window when WebView2 is missing or
// fails), Edge app windows, the HKCU Run autostart value, the AppUserModelID
// (process and Start menu shortcut) and the optional firewall rule.

import (
	"context"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"fyne.io/systray"
	webview2 "github.com/jchv/go-webview2"
	"github.com/jchv/go-webview2/webviewloader"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

var (
	deskShell32  = windows.NewLazySystemDLL("shell32.dll")
	deskUser32   = windows.NewLazySystemDLL("user32.dll")
	deskOle32    = windows.NewLazySystemDLL("ole32.dll")
	procSetAUMID = deskShell32.NewProc("SetCurrentProcessExplicitAppUserModelID")
	procEnumWin  = deskUser32.NewProc("EnumWindows")
	procWinPID   = deskUser32.NewProc("GetWindowThreadProcessId")
	procVisible  = deskUser32.NewProc("IsWindowVisible")
	procShowWin  = deskUser32.NewProc("ShowWindow")
	procSetFG    = deskUser32.NewProc("SetForegroundWindow")
	procIsIconic = deskUser32.NewProc("IsIconic")
	procCoCreate = deskOle32.NewProc("CoCreateInstance")
)

const (
	runKeyPath   = `Software\Microsoft\Windows\CurrentVersion\Run`
	runValueName = "PocketBridge Desktop"
	firewallRule = "PocketBridge Desktop (helper)"
	exitNoWV2    = 3 // the --window child: WebView2 runtime missing or failed
)

type winPlatform struct {
	mu       sync.Mutex
	app      *desktopApp
	child    *os.Process
	edgeOnly bool
	ready    bool
	autoItem *systray.MenuItem
}

func newDesktopPlatform() *winPlatform { return &winPlatform{} }

func (p *winPlatform) attach(a *desktopApp) { p.app = a }

func setAppUserModelID(id string) {
	if procSetAUMID.Find() != nil {
		return
	}
	s, _ := windows.UTF16PtrFromString(id)
	procSetAUMID.Call(uintptr(unsafe.Pointer(s)))
}

func desktopFail(msg string) {
	log.Print(msg)
	t, _ := windows.UTF16PtrFromString(desktopAppName)
	m, _ := windows.UTF16PtrFromString(msg)
	_, _ = windows.MessageBox(0, m, t, windows.MB_OK|windows.MB_ICONERROR)
}

func controlURL() string {
	return fmt.Sprintf("http://127.0.0.1:%d%s", desktopPort, desktopPagePrefix)
}

// OpenControlWindow shows the PocketBridge Desktop window: a WebView2 window
// in a child process (so a WebView2 failure can never take the helper down),
// or an Edge app window when WebView2 is not available.
func (p *winPlatform) OpenControlWindow() error {
	p.mu.Lock()
	if p.child != nil {
		pid := uint32(p.child.Pid)
		p.mu.Unlock()
		focusProcessWindow(pid)
		return nil
	}
	if p.edgeOnly {
		p.mu.Unlock()
		return p.OpenAppWindow(controlURL())
	}
	exe, err := os.Executable()
	if err != nil {
		p.edgeOnly = true
		p.mu.Unlock()
		return p.OpenAppWindow(controlURL())
	}
	args := []string{"--window"}
	if appMode != "desktop" {
		args = append([]string{"--desktop"}, args...)
	}
	cmd := exec.Command(exe, args...)
	if err := cmd.Start(); err != nil {
		p.edgeOnly = true
		p.mu.Unlock()
		log.Printf("[desktop] WebView2 window did not start (%v); using Edge", err)
		return p.OpenAppWindow(controlURL())
	}
	p.child = cmd.Process
	started := time.Now()
	p.mu.Unlock()
	go func() {
		_ = cmd.Wait()
		code := cmd.ProcessState.ExitCode()
		p.mu.Lock()
		p.child = nil
		failed := code == exitNoWV2 || (code != 0 && time.Since(started) < 20*time.Second)
		if failed {
			p.edgeOnly = true
		}
		p.mu.Unlock()
		if failed {
			log.Printf("[desktop] WebView2 window exited with %d; using an Edge app window", code)
			_ = p.OpenAppWindow(controlURL())
		}
	}()
	return nil
}

// focusProcessWindow restores and raises the visible top-level window of pid.
func focusProcessWindow(pid uint32) bool {
	var found uintptr
	cb := windows.NewCallback(func(hwnd, _ uintptr) uintptr {
		var owner uint32
		procWinPID.Call(hwnd, uintptr(unsafe.Pointer(&owner)))
		if owner == pid {
			if v, _, _ := procVisible.Call(hwnd); v != 0 {
				found = hwnd
				return 0
			}
		}
		return 1
	})
	procEnumWin.Call(cb, 0)
	if found == 0 {
		return false
	}
	if iconic, _, _ := procIsIconic.Call(found); iconic != 0 {
		procShowWin.Call(found, 9) // SW_RESTORE
	}
	procSetFG.Call(found)
	return true
}

// runControlWindow is the --window child: one WebView2 window on the control
// page. Exit code 3 tells the parent to use Edge instead.
func runControlWindow(url string) int {
	runtime.LockOSThread()
	if v, err := webviewloader.GetInstalledVersion(); err != nil || v == "" {
		log.Printf("[desktop] WebView2 runtime not available (%q, %v)", v, err)
		return exitNoWV2
	}
	w := webview2.NewWithOptions(webview2.WebViewOptions{
		DataPath:  filepath.Join(desktopDataDir(), "WebView2"),
		AutoFocus: true,
		WindowOptions: webview2.WindowOptions{
			Title:  desktopAppName,
			Width:  600,
			Height: 900,
			IconId: 1, // the exe's icon group #1 (tools/desktop/winres.json)
			Center: true,
		},
	})
	if w == nil {
		return exitNoWV2
	}
	w.SetSize(420, 560, webview2.HintMin)
	w.Navigate(url)
	w.Run()
	return 0
}

// edgePath finds msedge.exe (machine or per-user install).
func edgePath() string {
	var c []string
	for _, env := range []string{"ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA"} {
		if d := os.Getenv(env); d != "" {
			c = append(c, filepath.Join(d, `Microsoft\Edge\Application\msedge.exe`))
		}
	}
	for _, root := range []registry.Key{registry.CURRENT_USER, registry.LOCAL_MACHINE} {
		if k, err := registry.OpenKey(root, `SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\msedge.exe`, registry.QUERY_VALUE); err == nil {
			if v, _, err := k.GetStringValue(""); err == nil && v != "" {
				c = append(c, v)
			}
			k.Close()
		}
	}
	for _, p := range c {
		if st, err := os.Stat(p); err == nil && !st.IsDir() {
			return p
		}
	}
	return ""
}

// OpenAppWindow opens url in an Edge app window (no tabs or address bar), or
// the default browser when Edge is missing.
func (p *winPlatform) OpenAppWindow(url string) error {
	if edge := edgePath(); edge != "" {
		cmd := exec.Command(edge, "--app="+url, "--new-window")
		if err := cmd.Start(); err == nil {
			go func() { _ = cmd.Wait() }()
			return nil
		}
	}
	return shellOpen(url)
}

func shellOpen(target string) error {
	verb, _ := windows.UTF16PtrFromString("open")
	file, _ := windows.UTF16PtrFromString(target)
	if err := windows.ShellExecute(0, verb, file, nil, nil, windows.SW_SHOWNORMAL); err != nil {
		return fmt.Errorf("Windows could not open %s: %v", target, err)
	}
	return nil
}

func (p *winPlatform) OpenFolder(dir string) error {
	if st, err := os.Stat(dir); err != nil || !st.IsDir() {
		return fmt.Errorf("the shared folder %s does not exist", dir)
	}
	return shellOpen(dir)
}

func autostartCommand() (string, error) {
	exe, err := os.Executable()
	if err != nil {
		return "", err
	}
	if appMode == "desktop" {
		return `"` + exe + `" --hidden`, nil
	}
	return `"` + exe + `" --desktop --hidden`, nil
}

// Autostart is true when the HKCU Run value exists (the installer's checkbox
// writes the same value).
func (p *winPlatform) Autostart() bool {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKeyPath, registry.QUERY_VALUE)
	if err != nil {
		return false
	}
	defer k.Close()
	v, _, err := k.GetStringValue(runValueName)
	return err == nil && strings.TrimSpace(v) != ""
}

func (p *winPlatform) SetAutostart(on bool) error {
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKeyPath, registry.SET_VALUE|registry.QUERY_VALUE)
	if err != nil {
		return fmt.Errorf("could not open the Windows startup list: %v", err)
	}
	defer k.Close()
	if !on {
		if err := k.DeleteValue(runValueName); err != nil && !errors.Is(err, registry.ErrNotExist) {
			return fmt.Errorf("could not remove PocketBridge Desktop from startup: %v", err)
		}
		p.syncAutostartItem()
		return nil
	}
	cmd, err := autostartCommand()
	if err != nil {
		return err
	}
	if err := k.SetStringValue(runValueName, cmd); err != nil {
		return fmt.Errorf("could not add PocketBridge Desktop to startup: %v", err)
	}
	p.syncAutostartItem()
	return nil
}

// AllowFirewall adds one inbound rule for this exe on the helper port, on
// every network profile (a phone hotspot is often classed Public). It needs
// an administrator, so Windows shows one UAC prompt.
func (p *winPlatform) AllowFirewall() error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	port := listenPort(liveCfg())
	netsh := filepath.Join(os.Getenv("SystemRoot"), `System32\netsh.exe`)
	cmdline := fmt.Sprintf(`/c ""%s" advfirewall firewall delete rule name="%s" & "%s" advfirewall firewall add rule name="%s" dir=in action=allow program="%s" protocol=TCP localport=%d profile=any enable=yes"`,
		netsh, firewallRule, netsh, firewallRule, exe, port)
	verb, _ := windows.UTF16PtrFromString("runas")
	file, _ := windows.UTF16PtrFromString(filepath.Join(os.Getenv("SystemRoot"), `System32\cmd.exe`))
	args, _ := windows.UTF16PtrFromString(cmdline)
	if err := windows.ShellExecute(0, verb, file, args, nil, windows.SW_HIDE); err != nil {
		if errors.Is(err, windows.ERROR_CANCELLED) {
			return errors.New("The administrator prompt was declined; nothing changed.")
		}
		return fmt.Errorf("could not ask Windows for the firewall rule: %v", err)
	}
	return nil
}

func (p *winPlatform) Quit() {
	p.mu.Lock()
	child := p.child
	p.mu.Unlock()
	if child != nil {
		_ = child.Kill()
	}
	systray.Quit()
}

// ---- tray ----

func (p *winPlatform) runTray(a *desktopApp) {
	systray.Run(func() { p.trayReady(a) }, func() {})
}

func (p *winPlatform) syncAutostartItem() {
	p.mu.Lock()
	item := p.autoItem
	p.mu.Unlock()
	if item == nil {
		return
	}
	if p.Autostart() {
		item.Check()
	} else {
		item.Uncheck()
	}
}

func (p *winPlatform) trayNote(msg string, err error) {
	if err != nil {
		msg = err.Error()
	}
	if msg == "" {
		return
	}
	log.Printf("[desktop] tray: %s", msg)
	if len(msg) > 120 {
		msg = msg[:117] + "..."
	}
	systray.SetTooltip(desktopAppName + "\n" + msg)
}

func (p *winPlatform) trayReady(a *desktopApp) {
	if icon, err := desktopWebFS.ReadFile("desktopweb/favicon.ico"); err == nil {
		systray.SetIcon(icon)
	}
	systray.SetTitle(desktopAppName)
	systray.SetTooltip(desktopAppName)
	systray.SetOnTapped(func() { p.trayNote("", p.OpenControlWindow()) })

	open := systray.AddMenuItem("Open PocketBridge Desktop", "Show the PocketBridge Desktop window")
	phone := systray.AddMenuItem("Open phone page", "The phone's PocketBridge page in its own window")
	systray.AddSeparator()
	phoneAir := systray.AddMenuItem("Phone airplane cycle", "Turn the phone's airplane mode on and off")
	laptopAir := systray.AddMenuItem("Laptop airplane cycle", "Turn this laptop's radios off and on")
	screen := systray.AddMenuItem("Share screen to phone", "Open the screen-share window")
	camera := systray.AddMenuItem("Camera to phone", "Open the camera window")
	lock := systray.AddMenuItem("Lock laptop", "Lock Windows now")
	systray.AddSeparator()
	auto := systray.AddMenuItemCheckbox("Start with Windows", "Start PocketBridge Desktop in the tray when you sign in", p.Autostart())
	systray.AddSeparator()
	quit := systray.AddMenuItem("Quit PocketBridge Desktop", "Stop the app; the phone loses laptop files, screen and power controls")
	p.mu.Lock()
	p.autoItem, p.ready = auto, true
	p.mu.Unlock()

	go func() {
		for {
			select {
			case <-open.ClickedCh:
				p.trayNote("", p.OpenControlWindow())
			case <-phone.ClickedCh:
				p.trayNote(a.open("phone"))
			case <-phoneAir.ClickedCh:
				go func() {
					_, body := a.phoneAirplane(context.Background(), "cycle")
					msg, _ := body["message"].(string)
					p.trayNote("Phone: "+msg, nil)
				}()
			case <-laptopAir.ClickedCh:
				go func() { p.trayNote(a.laptopAirplane("cycle", a.keepWifi())) }()
			case <-screen.ClickedCh:
				p.trayNote(a.open("screen"))
			case <-camera.ClickedCh:
				p.trayNote(a.open("camera"))
			case <-lock.ClickedCh:
				_, body, _ := a.runPower(powerRequest{Action: "lock"})
				if e, ok := body["error"].(string); ok {
					p.trayNote(e, nil)
				}
			case <-auto.ClickedCh:
				p.trayNote("", p.SetAutostart(!p.Autostart()))
				p.syncAutostartItem()
			case <-quit.ClickedCh:
				a.stop()
				return
			case <-a.quit:
				return
			}
		}
	}()
}

// ---- shortcut AppUserModelID ----

// stampShortcut writes System.AppUserModel.ID into an existing .lnk, so
// Windows groups the window and its taskbar button with the Start menu entry.
// IShellLink + IPersistFile + IPropertyStore through raw COM vtables.
func stampShortcut(lnk, aumid string) error {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := windows.CoInitializeEx(0, windows.COINIT_APARTMENTTHREADED); err != nil && !errors.Is(err, syscall.Errno(1)) {
		// S_FALSE (already initialised) comes back as errno 1.
		return fmt.Errorf("CoInitializeEx: %v", err)
	}
	defer windows.CoUninitialize()

	clsidShellLink := windows.GUID{Data1: 0x00021401, Data4: [8]byte{0xC0, 0, 0, 0, 0, 0, 0, 0x46}}
	iidShellLinkW := windows.GUID{Data1: 0x000214F9, Data4: [8]byte{0xC0, 0, 0, 0, 0, 0, 0, 0x46}}
	iidPersistFile := windows.GUID{Data1: 0x0000010B, Data4: [8]byte{0xC0, 0, 0, 0, 0, 0, 0, 0x46}}
	iidPropertyStore := windows.GUID{Data1: 0x886D8EEB, Data2: 0x8CF2, Data3: 0x4446, Data4: [8]byte{0x8D, 0x02, 0xCD, 0xBA, 0x1D, 0xBD, 0xCF, 0x99}}
	pkeyAUMID := struct {
		fmtid windows.GUID
		pid   uint32
	}{windows.GUID{Data1: 0x9F4C2855, Data2: 0x9F79, Data3: 0x4B39, Data4: [8]byte{0xA8, 0xD0, 0xE1, 0xD4, 0x2D, 0xE1, 0xD5, 0xF3}}, 5}

	var link unsafe.Pointer
	if hr, _, _ := procCoCreate.Call(uintptr(unsafe.Pointer(&clsidShellLink)), 0, 1 /* CLSCTX_INPROC_SERVER */, uintptr(unsafe.Pointer(&iidShellLinkW)), uintptr(unsafe.Pointer(&link))); hr != 0 || link == nil {
		return fmt.Errorf("CoCreateInstance(ShellLink) HRESULT 0x%08X", uint32(hr))
	}
	defer comCall(link, 2) // Release

	var pf unsafe.Pointer
	if hr := comCall(link, 0, uintptr(unsafe.Pointer(&iidPersistFile)), uintptr(unsafe.Pointer(&pf))); hr != 0 || pf == nil {
		return fmt.Errorf("IPersistFile HRESULT 0x%08X", uint32(hr))
	}
	defer comCall(pf, 2)
	path, err := windows.UTF16PtrFromString(lnk)
	if err != nil {
		return err
	}
	if hr := comCall(pf, 5, uintptr(unsafe.Pointer(path)), 2 /* STGM_READWRITE */); hr != 0 { // IPersistFile::Load
		return fmt.Errorf("could not open %s (HRESULT 0x%08X)", lnk, uint32(hr))
	}

	var ps unsafe.Pointer
	if hr := comCall(link, 0, uintptr(unsafe.Pointer(&iidPropertyStore)), uintptr(unsafe.Pointer(&ps))); hr != 0 || ps == nil {
		return fmt.Errorf("IPropertyStore HRESULT 0x%08X", uint32(hr))
	}
	defer comCall(ps, 2)
	value, err := windows.UTF16PtrFromString(aumid)
	if err != nil {
		return err
	}
	// PROPVARIANT: vt (VT_LPWSTR = 31), three reserved WORDs, then the pointer.
	pv := struct {
		vt         uint16
		r1, r2, r3 uint16
		val        uintptr
		pad        uintptr
	}{vt: 31, val: uintptr(unsafe.Pointer(value))}
	if hr := comCall(ps, 6, uintptr(unsafe.Pointer(&pkeyAUMID)), uintptr(unsafe.Pointer(&pv))); hr != 0 { // SetValue
		return fmt.Errorf("SetValue(AppUserModel.ID) HRESULT 0x%08X", uint32(hr))
	}
	runtime.KeepAlive(value)
	if hr := comCall(ps, 7); hr != 0 { // Commit
		return fmt.Errorf("Commit HRESULT 0x%08X", uint32(hr))
	}
	if hr := comCall(pf, 6, 0, 1); hr != 0 { // IPersistFile::Save(NULL, TRUE)
		return fmt.Errorf("could not save %s (HRESULT 0x%08X)", lnk, uint32(hr))
	}
	return nil
}

// comCall calls method idx of a COM interface pointer and returns the HRESULT.
func comCall(obj unsafe.Pointer, idx int, args ...uintptr) uintptr {
	vtbl := *(*unsafe.Pointer)(obj)
	fn := *(*uintptr)(unsafe.Add(vtbl, idx*int(unsafe.Sizeof(uintptr(0)))))
	all := append([]uintptr{uintptr(obj)}, args...)
	r, _, _ := syscall.SyscallN(fn, all...)
	return r
}
