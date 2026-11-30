package main

// PocketBridge Desktop: the installable Windows app built from this helper
// package (-ldflags "-X main.appMode=desktop", or --desktop).
//
// One process runs:
//   - the helper on :7070 (unchanged: the phone reaches the laptop through it),
//   - a control server on 127.0.0.1:7071 that only this laptop can reach:
//     /_desktop/          the control page, its manifest, service worker, icons
//     /_desktop/api/*     state, pairing, phone search, laptop power and radios,
//                         phone airplane, windows, autostart, keep awake, quit
//     everything else     reverse-proxied to the paired phone (port 43117) with
//                         its code added, so the phone's page, files, chat,
//                         sends and camera work from http://127.0.0.1:7071/
//                         and Edge can install it as an app,
//   - a tray icon and the control window (WebView2, or an Edge app window).
//
// The control server is the single-instance lock: a second start finds 7071
// taken, asks the running copy to show its window and exits.
//
// Windows-only pieces (tray, WebView2, registry, shortcuts) are in
// desktop_windows.go; desktop_other.go has stand-ins so this file builds and
// is tested on any OS.

import (
	"bytes"
	"context"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/netip"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	qrcode "github.com/skip2/go-qrcode"
)

//go:embed desktopweb/*
var desktopWebFS embed.FS

const (
	desktopPort       = 7071
	desktopAppName    = "PocketBridge Desktop"
	desktopAUMID      = "PocketBridge.Desktop"
	desktopHeader     = "X-PB-Desktop"
	phoneServerPort   = 43117
	phoneCodeKey      = "pocketbridge_code" // the phone page's localStorage key (www/index.html CODE_KEY)
	desktopPrefsFile  = "desktop.json"
	desktopAPIPrefix  = "/_desktop/api/"
	desktopPagePrefix = "/_desktop/"
)

var desktopFlag bool

func desktopMode() bool { return appMode == "desktop" || desktopFlag }

// desktopOptions are the command-line switches of the desktop app.
type desktopOptions struct {
	Hidden bool   // --hidden: start in the tray (autostart uses it)
	Quit   bool   // --quit: ask a running copy to quit (the installer uses it)
	Window bool   // --window: host the WebView2 control window (started by the app itself)
	Stamp  string // --stamp-shortcut <file.lnk>: write the AppUserModelID into a shortcut
}

// desktopRequested is true for the desktop build or any desktop-only switch.
func desktopRequested(args []string) bool {
	if appMode == "desktop" {
		return true
	}
	for _, a := range args {
		switch strings.ToLower(strings.SplitN(a, "=", 2)[0]) {
		case "--desktop", "-desktop", "--quit", "--window", "--stamp-shortcut", "--hidden":
			return true
		}
	}
	return false
}

func parseDesktopArgs(args []string) (desktopOptions, error) {
	var o desktopOptions
	for i := 0; i < len(args); i++ {
		name, value, hasValue := strings.Cut(args[i], "=")
		switch strings.ToLower(name) {
		case "--desktop", "-desktop":
		case "--hidden", "--minimized", "--tray":
			o.Hidden = true
		case "--quit":
			o.Quit = true
		case "--window":
			o.Window = true
		case "--stamp-shortcut":
			if !hasValue {
				if i+1 >= len(args) {
					return o, errors.New("--stamp-shortcut needs the path of a .lnk file")
				}
				i++
				value = args[i]
			}
			if !strings.EqualFold(filepath.Ext(value), ".lnk") {
				return o, fmt.Errorf("--stamp-shortcut: %q is not a .lnk file", value)
			}
			o.Stamp = value
		default:
			// Unknown switches are ignored so an older shortcut never stops the app.
		}
	}
	return o, nil
}

// desktopDataDir is %LOCALAPPDATA%\PocketBridgeDesktop (created on demand).
func desktopDataDir() string {
	base := os.Getenv("LOCALAPPDATA")
	if base == "" {
		if d, err := os.UserConfigDir(); err == nil {
			base = d
		} else {
			base = os.TempDir()
		}
	}
	dir := filepath.Join(base, "PocketBridgeDesktop")
	_ = os.MkdirAll(dir, 0o700)
	return dir
}

// ---- platform hooks ----

// desktopPlatform is what the control server needs from Windows. Tests use a fake.
type desktopPlatform interface {
	OpenControlWindow() error       // the PocketBridge Desktop window (WebView2 or Edge)
	OpenAppWindow(url string) error // an Edge app window (phone page, screen, camera)
	OpenFolder(dir string) error    // Explorer
	Autostart() bool
	SetAutostart(on bool) error
	AllowFirewall() error // one UAC prompt: inbound rule for the helper port
	Quit()                // end the tray loop; the process then exits
}

// ---- preferences ----

type desktopPrefs struct {
	Phone    string `json:"phone,omitempty"` // phone IPv4
	Code     string `json:"code,omitempty"`  // phone six-digit code
	KeepWifi bool   `json:"keep_wifi"`
}

// ---- the app ----

type desktopApp struct {
	mu          sync.Mutex
	prefs       desktopPrefs
	prefsPath   string
	discovering bool
	findMessage string
	helperErr   string
	helperUp    bool
	platform    desktopPlatform
	quitOnce    sync.Once
	quit        chan struct{}

	// Overridable in tests.
	port         int                                     // control port (7071)
	phonePort    int                                     // phone server port (43117)
	allowLoop    bool                                    // accept 127.0.0.1 as a phone address
	client       *http.Client                            // to the phone, never through a proxy
	candidates   func() []string                         // hosts to probe for the phone
	onPaired     func(host, code string)                 // starts the command relay
	laptopRadios func(on, keepWifi bool) (string, error) // laptop airplane
	reconnect    func(time.Duration) (string, error)     // rejoin the hotspot
	helperLinks  func() []string                         // LAN links to the helper (with token)
	runPower     func(powerRequest) (int, map[string]any, string)
	schedule     func(action string)
}

func newDesktopApp(dir string, platform desktopPlatform) *desktopApp {
	a := &desktopApp{
		prefsPath: filepath.Join(dir, desktopPrefsFile),
		platform:  platform,
		quit:      make(chan struct{}),
		port:      desktopPort,
		phonePort: phoneServerPort,
		client: &http.Client{Transport: &http.Transport{Proxy: nil,
			DialContext:         (&net.Dialer{Timeout: 3 * time.Second}).DialContext,
			MaxIdleConnsPerHost: 16, IdleConnTimeout: 60 * time.Second},
			CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }},
		candidates:   defaultPhoneCandidates,
		onPaired:     rememberPhone,
		laptopRadios: setWindowsRadiosKeep,
		reconnect:    startHotspotReconnect,
		helperLinks:  func() []string { return lanURLs(listenPort(liveCfg()), liveCfg().Token) },
		runPower:     decidePower,
		schedule:     func(action string) { schedulePowerAction(action) },
	}
	a.loadPrefs()
	return a
}

func (a *desktopApp) loadPrefs() {
	b, err := os.ReadFile(a.prefsPath)
	if err != nil {
		return
	}
	var p desktopPrefs
	if json.Unmarshal(b, &p) == nil {
		if _, err := a.validPhoneHost(p.Phone); err != nil {
			p.Phone = ""
		}
		if !pairingDigits.MatchString(p.Code) {
			p.Code = ""
		}
		a.prefs = p
	}
}

// savePrefs writes desktop.json atomically. Call with a.mu held.
func (a *desktopApp) savePrefsLocked() {
	b, _ := json.MarshalIndent(a.prefs, "", "  ")
	tmp := a.prefsPath + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		log.Printf("[desktop] could not save %s: %v", a.prefsPath, err)
		return
	}
	if err := os.Rename(tmp, a.prefsPath); err != nil {
		log.Printf("[desktop] could not save %s: %v", a.prefsPath, err)
	}
}

func (a *desktopApp) paired() (host, code string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.prefs.Phone, a.prefs.Code
}

func (a *desktopApp) phoneBase(host string) string {
	return "http://" + net.JoinHostPort(host, strconv.Itoa(a.phonePort))
}

func (a *desktopApp) phoneEndpoint(host, code, p string) string {
	u := url.URL{Scheme: "http", Host: net.JoinHostPort(host, strconv.Itoa(a.phonePort)), Path: p}
	if code != "" {
		u.RawQuery = "code=" + url.QueryEscape(code)
	}
	return u.String()
}

// validPhoneHost accepts a phone address typed as an IPv4, host:port or the
// hotspot link (http://192.168.43.1:43117/). Only local addresses.
func (a *desktopApp) validPhoneHost(raw string) (string, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return "", errors.New("Enter the phone's address, for example 192.168.43.1.")
	}
	if strings.Contains(s, "://") {
		u, err := url.Parse(s)
		if err != nil || u.Scheme != "http" || u.User != nil {
			return "", errors.New("Use the phone's hotspot link, for example http://192.168.43.1:43117/.")
		}
		s = u.Host
	}
	if h, p, err := net.SplitHostPort(s); err == nil {
		if p != strconv.Itoa(phoneServerPort) && p != strconv.Itoa(a.phonePort) {
			return "", fmt.Errorf("PocketBridge on the phone listens on port %d.", phoneServerPort)
		}
		s = h
	}
	ip, err := netip.ParseAddr(s)
	if err != nil || !ip.Is4() {
		return "", errors.New("Use the phone's IPv4 address, for example 192.168.43.1.")
	}
	if a.allowLoop && ip.IsLoopback() {
		return ip.String(), nil
	}
	if !(ip.IsPrivate() || ip.IsLinkLocalUnicast() || netip.MustParsePrefix("192.0.0.0/24").Contains(ip)) {
		return "", errors.New("Use the phone's local hotspot address (192.168.x.x, 10.x.x.x or 172.16-31.x.x).")
	}
	return ip.String(), nil
}

// ---- talking to the phone ----

// probePhone is true when a PocketBridge phone server answers /health at host.
func (a *desktopApp) probePhone(ctx context.Context, host string, timeout time.Duration) bool {
	ctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, a.phoneEndpoint(host, "", "/health"), nil)
	if err != nil {
		return false
	}
	res, err := a.client.Do(req)
	if err != nil {
		return false
	}
	defer res.Body.Close()
	var body struct {
		OK bool `json:"ok"`
	}
	return res.StatusCode == http.StatusOK && json.NewDecoder(io.LimitReader(res.Body, 4096)).Decode(&body) == nil && body.OK
}

// checkCode asks the phone whether code is its current code: 200 yes, 403 no,
// 429 locked out after wrong codes.
func (a *desktopApp) checkCode(ctx context.Context, host, code string) (int, error) {
	ctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, a.phoneEndpoint(host, code, "/api/session"), nil)
	if err != nil {
		return 0, err
	}
	res, err := a.client.Do(req)
	if err != nil {
		return 0, err
	}
	res.Body.Close()
	return res.StatusCode, nil
}

// defaultPhoneCandidates lists every address in this laptop's private /24s,
// the likely gateway (.1, where Android puts the hotspot) first.
func defaultPhoneCandidates() []string {
	return phoneCandidates(lanIPs())
}

func phoneCandidates(ips []string) []string {
	seen := map[string]bool{}
	var first, rest []string
	for _, s := range ips {
		ip, err := netip.ParseAddr(s)
		if err != nil || !ip.Is4() {
			continue
		}
		b := ip.As4()
		for i := 1; i < 255; i++ {
			c := netip.AddrFrom4([4]byte{b[0], b[1], b[2], byte(i)})
			if c == ip || seen[c.String()] {
				continue
			}
			seen[c.String()] = true
			if i == 1 || i == 254 {
				first = append(first, c.String())
			} else {
				rest = append(rest, c.String())
			}
		}
	}
	return append(first, rest...)
}

// findPhone probes the saved phone, then every candidate (48 at a time), and
// returns the first PocketBridge phone that answers.
func (a *desktopApp) findPhone(ctx context.Context) (string, bool) {
	if host, _ := a.paired(); host != "" && a.probePhone(ctx, host, 1500*time.Millisecond) {
		return host, true
	}
	hosts := a.candidates()
	if len(hosts) == 0 {
		return "", false
	}
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	jobs := make(chan string)
	found := make(chan string, 1)
	var wg sync.WaitGroup
	workers := 48
	if len(hosts) < workers {
		workers = len(hosts)
	}
	for i := 0; i < workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for h := range jobs {
				if a.probePhone(ctx, h, 900*time.Millisecond) {
					select {
					case found <- h:
						cancel()
					default:
					}
				}
			}
		}()
	}
feed:
	for _, h := range hosts {
		select {
		case jobs <- h:
		case <-ctx.Done():
			break feed
		}
	}
	close(jobs)
	wg.Wait()
	select {
	case h := <-found:
		return h, true
	default:
		return "", false
	}
}

// discover runs findPhone in the background and saves what it finds.
func (a *desktopApp) discover() {
	a.mu.Lock()
	if a.discovering {
		a.mu.Unlock()
		return
	}
	a.discovering = true
	a.mu.Unlock()
	go func() {
		host, ok := a.findPhone(context.Background())
		a.mu.Lock()
		a.discovering = false
		if ok {
			if host != a.prefs.Phone {
				a.prefs.Phone, a.prefs.Code = host, ""
				a.savePrefsLocked()
			}
			a.findMessage = "Found the phone at " + host + "."
		} else {
			a.findMessage = "No phone found on this Wi-Fi."
		}
		code := a.prefs.Code
		a.mu.Unlock()
		if ok && code != "" {
			a.onPaired(host, code)
		}
	}()
}

// ---- HTTP ----

// handler is the whole 127.0.0.1:7071 server.
func (a *desktopApp) handler() http.Handler {
	pages, _ := fs.Sub(desktopWebFS, "desktopweb")
	api := http.NewServeMux()
	api.HandleFunc(desktopAPIPrefix+"state", a.apiState)
	api.HandleFunc(desktopAPIPrefix+"pair", a.apiPair)
	api.HandleFunc(desktopAPIPrefix+"find", a.apiFind)
	api.HandleFunc(desktopAPIPrefix+"ping", a.apiPing)
	api.HandleFunc(desktopAPIPrefix+"prefs", a.apiPrefs)
	api.HandleFunc(desktopAPIPrefix+"laptop-power", a.apiLaptopPower)
	api.HandleFunc(desktopAPIPrefix+"laptop-airplane", a.apiLaptopAirplane)
	api.HandleFunc(desktopAPIPrefix+"phone-airplane", a.apiPhoneAirplane)
	api.HandleFunc(desktopAPIPrefix+"open", a.apiOpen)
	api.HandleFunc(desktopAPIPrefix+"autostart", a.apiAutostart)
	api.HandleFunc(desktopAPIPrefix+"keep-awake", a.apiKeepAwake)
	api.HandleFunc(desktopAPIPrefix+"firewall", a.apiFirewall)
	api.HandleFunc(desktopAPIPrefix+"helper-qr.png", a.apiHelperQR)
	api.HandleFunc(desktopAPIPrefix+"show", a.apiShow)
	api.HandleFunc(desktopAPIPrefix+"quit", a.apiQuit)
	api.HandleFunc(desktopAPIPrefix, func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusNotFound, map[string]any{"ok": false, "message": "Unknown desktop API."})
	})
	proxy := a.phoneProxy()
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !a.allowedHost(r) {
			http.Error(w, "PocketBridge Desktop answers only http://127.0.0.1:"+strconv.Itoa(a.port)+"/ on this laptop.", http.StatusForbidden)
			return
		}
		switch {
		case strings.HasPrefix(r.URL.Path, desktopAPIPrefix):
			if !safeMethod(r.Method) && r.Header.Get(desktopHeader) != "1" {
				writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "message": "Missing " + desktopHeader + " header."})
				return
			}
			if r.Method == http.MethodPost && !jsonOrEmpty(r) {
				writeJSON(w, http.StatusUnsupportedMediaType, map[string]any{"ok": false, "message": "Send JSON."})
				return
			}
			api.ServeHTTP(w, r)
		case r.URL.Path == "/_desktop":
			http.Redirect(w, r, desktopPagePrefix, http.StatusFound)
		case strings.HasPrefix(r.URL.Path, desktopPagePrefix):
			a.servePage(w, r, pages)
		default:
			proxy.ServeHTTP(w, r)
		}
	})
}

func safeMethod(m string) bool {
	return m == http.MethodGet || m == http.MethodHead || m == http.MethodOptions
}

func jsonOrEmpty(r *http.Request) bool {
	ct := r.Header.Get("Content-Type")
	return r.ContentLength == 0 || strings.HasPrefix(strings.ToLower(ct), "application/json")
}

// allowedHost: loopback peers only, and a Host header naming this server
// exactly (a DNS-rebinding page has its own host name there).
func (a *desktopApp) allowedHost(r *http.Request) bool {
	peer, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return false
	}
	if ip := net.ParseIP(peer); ip == nil || !ip.IsLoopback() {
		return false
	}
	port := strconv.Itoa(a.port)
	switch strings.ToLower(r.Host) {
	case "127.0.0.1:" + port, "localhost:" + port, "[::1]:" + port:
		return true
	}
	return false
}

func (a *desktopApp) origins() []string {
	port := strconv.Itoa(a.port)
	return []string{"http://127.0.0.1:" + port, "http://localhost:" + port, "http://[::1]:" + port}
}

// sameOriginWrite refuses a state-changing request another site started
// (a form or fetch from a web page to 127.0.0.1:7071).
func (a *desktopApp) sameOriginWrite(r *http.Request) bool {
	if safeMethod(r.Method) {
		return true
	}
	switch r.Header.Get("Sec-Fetch-Site") {
	case "cross-site", "same-site":
		return false
	}
	o := r.Header.Get("Origin")
	if o == "" {
		return true // not a browser request (curl, the app itself)
	}
	for _, mine := range a.origins() {
		if strings.EqualFold(o, mine) {
			return true
		}
	}
	return false
}

func (a *desktopApp) servePage(w http.ResponseWriter, r *http.Request, pages fs.FS) {
	if !safeMethod(r.Method) {
		w.Header().Set("Allow", "GET, HEAD")
		http.Error(w, "GET only", http.StatusMethodNotAllowed)
		return
	}
	name := strings.TrimPrefix(r.URL.Path, desktopPagePrefix)
	if name == "" {
		name = "index.html"
	}
	if strings.Contains(name, "/") || strings.HasPrefix(name, ".") {
		http.NotFound(w, r)
		return
	}
	data, err := fs.ReadFile(pages, name)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	h := w.Header()
	switch path.Ext(name) {
	case ".html":
		h.Set("Content-Type", "text/html; charset=utf-8")
		h.Set("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'")
		h.Set("X-Frame-Options", "DENY")
	case ".js":
		h.Set("Content-Type", "text/javascript; charset=utf-8")
		if name == "sw.js" {
			// The worker lives under /_desktop/ but serves the proxied phone page at / too.
			h.Set("Service-Worker-Allowed", "/")
		}
	case ".webmanifest":
		h.Set("Content-Type", "application/manifest+json")
	case ".png":
		h.Set("Content-Type", "image/png")
	case ".ico":
		h.Set("Content-Type", "image/x-icon")
	case ".css":
		h.Set("Content-Type", "text/css; charset=utf-8")
	}
	h.Set("Cache-Control", "no-cache")
	h.Set("X-Content-Type-Options", "nosniff")
	h.Set("Referrer-Policy", "no-referrer")
	if r.Method == http.MethodGet {
		_, _ = w.Write(data)
	}
}

// ---- reverse proxy to the phone ----

func (a *desktopApp) phoneProxy() http.Handler {
	rp := &httputil.ReverseProxy{
		Transport:     a.client.Transport,
		FlushInterval: -1, // screen and camera streams must not be buffered
		Rewrite: func(pr *httputil.ProxyRequest) {
			host, code := a.paired()
			target, _ := url.Parse(a.phoneBase(host))
			pr.SetURL(target)
			out := pr.Out
			out.Host = target.Host
			q := out.URL.Query()
			if q.Get("token") == "" {
				// The paired code replaces whatever the page sent: a stale code from
				// localStorage would count towards the phone's wrong-code lockout.
				q.Set("code", code)
			}
			out.URL.RawQuery = q.Encode()
			out.Header.Del(desktopHeader)
			out.Header.Del("Cookie")
			out.Header.Del("Referer")
			if out.Header.Get("Origin") != "" {
				out.Header.Set("Origin", target.Scheme+"://"+target.Host)
			}
			if isPhonePage(out) {
				out.Header.Set("Accept-Encoding", "identity") // the page is rewritten below
			}
		},
		ModifyResponse: a.rewritePhoneResponse,
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			log.Printf("[desktop] phone proxy %s: %v", r.URL.Path, err)
			msg := "The phone did not answer. Keep PocketBridge sharing on the phone and this laptop on its hotspot."
			if wantsPage(r) {
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				w.WriteHeader(http.StatusBadGateway)
				_, _ = io.WriteString(w, offlinePage(msg))
				return
			}
			writeJSON(w, http.StatusBadGateway, map[string]any{"ok": false, "error": msg})
		},
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		host, code := a.paired()
		if host == "" || code == "" {
			if wantsPage(r) {
				http.Redirect(w, r, desktopPagePrefix+"?pair=1", http.StatusFound)
				return
			}
			writeJSON(w, http.StatusServiceUnavailable, map[string]any{"ok": false, "error": "Pair the phone in PocketBridge Desktop first."})
			return
		}
		if !a.sameOriginWrite(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "error": "Cross-site request refused."})
			return
		}
		rp.ServeHTTP(w, r)
	})
}

func isPhonePage(r *http.Request) bool {
	return r.Method == http.MethodGet && (r.URL.Path == "/" || r.URL.Path == "/index.html")
}

func wantsPage(r *http.Request) bool {
	return r.Method == http.MethodGet && strings.Contains(r.Header.Get("Accept"), "text/html")
}

// rewritePhoneResponse keeps the phone's CORS grants from reaching other
// sites and adds the manifest, service worker and saved code to the phone page.
func (a *desktopApp) rewritePhoneResponse(res *http.Response) error {
	h := res.Header
	if acao := h.Get("Access-Control-Allow-Origin"); acao != "" {
		h.Del("Access-Control-Allow-Origin")
		h.Del("Access-Control-Allow-Credentials")
	}
	h.Del("Set-Cookie")
	if !isPhonePage(res.Request) || res.StatusCode != http.StatusOK ||
		!strings.HasPrefix(strings.ToLower(h.Get("Content-Type")), "text/html") || h.Get("Content-Encoding") != "" {
		return nil
	}
	body, err := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	res.Body.Close()
	if err != nil {
		return err
	}
	host, code := a.paired()
	body = injectPhonePage(body, code, a.phoneBase(host))
	res.Body = io.NopCloser(bytes.NewReader(body))
	res.ContentLength = int64(len(body))
	h.Set("Content-Length", strconv.Itoa(len(body)))
	return nil
}

var headClose = regexp.MustCompile(`(?i)</head>`)

// phoneOwnManifest is the phone page's own manifest link (www/index.html),
// used when the page is opened at the phone's address. Through Desktop the
// desktop manifest replaces it, so the browser sees exactly one.
var phoneOwnManifest = regexp.MustCompile(`<link rel="manifest" href="/manifest\.webmanifest"[^>]*>`)

// injectPhonePage adds, before </head>: the install manifest, the service
// worker, the paired code in the page's own localStorage key (so the phone
// page opens unlocked on this laptop), and window.PB_DESKTOP plus
// window.PB_PHONE_ORIGIN, the phone's real address: links the page builds for
// other windows (the offline workspaces) must point at the phone, not at
// 127.0.0.1:7071. The page skips its own service worker when PB_DESKTOP is set.
func injectPhonePage(page []byte, code, phoneOrigin string) []byte {
	codeJSON, _ := json.Marshal(code)
	keyJSON, _ := json.Marshal(phoneCodeKey)
	originJSON, _ := json.Marshal(phoneOrigin)
	page = phoneOwnManifest.ReplaceAll(page, nil)
	snippet := `<link rel="manifest" href="/_desktop/phone.webmanifest">` +
		`<meta name="theme-color" content="#0E8469">` +
		`<link rel="icon" href="/_desktop/favicon.ico">` +
		`<script>window.PB_DESKTOP=1;window.PB_PHONE_ORIGIN=` + string(originJSON) + `;` +
		`try{localStorage.setItem(` + string(keyJSON) + `,` + string(codeJSON) + `)}catch(e){}` +
		`if('serviceWorker' in navigator)navigator.serviceWorker.register('/_desktop/sw.js',{scope:'/'}).catch(function(){});</script>`
	loc := headClose.FindIndex(page)
	if loc == nil {
		return append([]byte(snippet), page...)
	}
	out := make([]byte, 0, len(page)+len(snippet))
	out = append(out, page[:loc[0]]...)
	out = append(out, snippet...)
	return append(out, page[loc[0]:]...)
}

func offlinePage(msg string) string {
	return `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">` +
		`<title>PocketBridge</title><body style="background:#0b1418;color:#e7f4f2;font:16px Segoe UI,system-ui;padding:32px">` +
		`<h1 style="font-size:20px">PocketBridge</h1><p>` + htmlEscape(msg) + `</p>` +
		`<p><a style="color:#22c3a6" href="/_desktop/">Open PocketBridge Desktop</a> · <a style="color:#22c3a6" href="/">Try again</a></p></body>`
}

func htmlEscape(s string) string {
	r := strings.NewReplacer("&", "&amp;", "<", "&lt;", ">", "&gt;", `"`, "&quot;", "'", "&#39;")
	return r.Replace(s)
}

// ---- API ----

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	if r.ContentLength == 0 {
		return true
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(v); err != nil && !errors.Is(err, io.EOF) {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "message": "Send JSON."})
		return false
	}
	return true
}

func postOnly(w http.ResponseWriter, r *http.Request) bool {
	if r.Method != http.MethodPost {
		w.Header().Set("Allow", "POST")
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"ok": false, "message": "Use POST."})
		return false
	}
	return true
}

func (a *desktopApp) apiState(w http.ResponseWriter, r *http.Request) {
	a.mu.Lock()
	host, code := a.prefs.Phone, a.prefs.Code
	state := map[string]any{
		"ok":          true,
		"app":         desktopAppName,
		"version":     helperVersion,
		"phone":       host,
		"paired":      host != "" && code != "",
		"discovering": a.discovering,
		"findMessage": a.findMessage,
		"keepWifi":    a.prefs.KeepWifi,
		"helper":      a.helperUp,
		"helperError": a.helperErr,
	}
	a.mu.Unlock()
	if host != "" {
		state["phoneUrl"] = a.phoneBase(host) + "/"
	}
	relayHost, relay := relayStatus()
	if relayHost != "" {
		state["relay"] = relay
	}
	state["helperLinks"] = a.helperLinks()
	state["keepAwake"] = liveCfg().KeepAwake
	state["autostart"] = a.platform.Autostart()
	state["radios"] = windowsRadiosSupported()
	state["power"] = powerActions()
	writeJSON(w, http.StatusOK, state)
}

func (a *desktopApp) apiPair(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		Address string `json:"address"`
		Code    string `json:"code"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	host, _ := a.paired()
	if strings.TrimSpace(in.Address) != "" {
		h, err := a.validPhoneHost(in.Address)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "message": err.Error()})
			return
		}
		host = h
	}
	if host == "" {
		writeJSON(w, http.StatusConflict, map[string]any{"ok": false, "message": "Find the phone first, or type its address."})
		return
	}
	code := strings.TrimSpace(in.Code)
	if !pairingDigits.MatchString(code) {
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "message": "Enter the 6-digit code shown in PocketBridge on the phone."})
		return
	}
	status, err := a.checkCode(r.Context(), host, code)
	switch {
	case err != nil:
		writeJSON(w, http.StatusBadGateway, map[string]any{"ok": false, "message": "The phone at " + host + " did not answer. Keep PocketBridge sharing on the phone and this laptop on its hotspot."})
		return
	case status == http.StatusTooManyRequests:
		writeJSON(w, http.StatusTooManyRequests, map[string]any{"ok": false, "message": "The phone refuses codes for a minute after too many wrong ones. Wait, then enter the code shown on the phone."})
		return
	case status != http.StatusOK:
		writeJSON(w, http.StatusForbidden, map[string]any{"ok": false, "message": "That code did not work. Check the code on the phone and try again."})
		return
	}
	a.mu.Lock()
	a.prefs.Phone, a.prefs.Code = host, code
	a.savePrefsLocked()
	a.mu.Unlock()
	a.onPaired(host, code)
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "phone": host, "message": "Paired with the phone at " + host + "."})
}

func (a *desktopApp) apiFind(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		Address string `json:"address"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if strings.TrimSpace(in.Address) != "" {
		host, err := a.validPhoneHost(in.Address)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "message": err.Error()})
			return
		}
		if !a.probePhone(r.Context(), host, 3*time.Second) {
			writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": "No PocketBridge phone answers at " + host + ". Start Local share on the phone."})
			return
		}
		a.mu.Lock()
		if a.prefs.Phone != host {
			a.prefs.Phone, a.prefs.Code = host, ""
			a.savePrefsLocked()
		}
		paired := a.prefs.Code != ""
		a.mu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "phone": host, "paired": paired, "message": "Found the phone at " + host + "."})
		return
	}
	host, ok := a.findPhone(r.Context())
	if !ok {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": "No phone found. Connect this laptop to the phone's hotspot, start Local share on the phone, or type the phone's address."})
		return
	}
	a.mu.Lock()
	if a.prefs.Phone != host {
		a.prefs.Phone, a.prefs.Code = host, ""
		a.savePrefsLocked()
	}
	code := a.prefs.Code
	a.findMessage = "Found the phone at " + host + "."
	a.mu.Unlock()
	if code != "" {
		a.onPaired(host, code)
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "phone": host, "paired": code != "", "message": "Found the phone at " + host + "."})
}

func (a *desktopApp) apiPing(w http.ResponseWriter, r *http.Request) {
	host, code := a.paired()
	if host == "" {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "reachable": false, "authorized": false})
		return
	}
	reachable := a.probePhone(r.Context(), host, 1500*time.Millisecond)
	authorized := false
	if reachable && code != "" {
		status, err := a.checkCode(r.Context(), host, code)
		authorized = err == nil && status == http.StatusOK
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "phone": host, "reachable": reachable, "authorized": authorized})
}

func (a *desktopApp) apiPrefs(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		KeepWifi *bool `json:"keepWifi"`
		Forget   bool  `json:"forget"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	a.mu.Lock()
	if in.KeepWifi != nil {
		a.prefs.KeepWifi = *in.KeepWifi
	}
	if in.Forget {
		a.prefs.Phone, a.prefs.Code = "", ""
	}
	a.savePrefsLocked()
	a.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (a *desktopApp) apiLaptopPower(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var req powerRequest
	if !readJSON(w, r, &req) {
		return
	}
	// The page asks first (confirm()); the click is the confirmation.
	req.Confirm = true
	status, body, deferred := a.runPower(req)
	if _, ok := body["message"]; !ok {
		if e, ok := body["error"].(string); ok {
			body["message"] = e
		}
	}
	writeJSON(w, status, body)
	if deferred != "" {
		if f, ok := w.(http.Flusher); ok {
			f.Flush()
		}
		a.schedule(deferred)
	}
}

// laptopAirplane: "on" turns the radios off (Wi-Fi kept with keepWifi), "off"
// turns them all on, "cycle" does both about a second apart.
func (a *desktopApp) laptopAirplane(action string, keepWifi bool) (string, error) {
	switch action {
	case "on":
		state, err := a.laptopRadios(false, keepWifi)
		if err != nil {
			return "", err
		}
		if keepWifi {
			return "Laptop airplane mode on; Wi-Fi kept on. (" + state + ")", nil
		}
		return "Laptop airplane mode on. Wi-Fi is off, so the phone link is down until you turn it off. (" + state + ")", nil
	case "off":
		state, err := a.laptopRadios(true, false)
		if err != nil {
			return "", err
		}
		if !keepWifi {
			_, _ = a.reconnect(2 * time.Minute)
		}
		return "Laptop airplane mode off. (" + state + ")", nil
	case "cycle":
		if !keepWifi {
			// Remember the hotspot before Wi-Fi goes off, then keep rejoining it.
			_, _ = a.reconnect(2 * time.Minute)
		}
		if _, err := a.laptopRadios(false, keepWifi); err != nil {
			return "", err
		}
		time.Sleep(900 * time.Millisecond)
		state, err := a.laptopRadios(true, false)
		if err != nil {
			return "", fmt.Errorf("the radios went off but did not come back on: %v. Turn them on in Windows quick settings", err)
		}
		return "Laptop radios switched off and back on. (" + state + ")", nil
	}
	return "", fmt.Errorf("unknown action %q (on, off or cycle)", action)
}

func (a *desktopApp) apiLaptopAirplane(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		Action   string `json:"action"`
		KeepWifi *bool  `json:"keepWifi"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	keep := a.keepWifi()
	if in.KeepWifi != nil {
		keep = *in.KeepWifi
	}
	msg, err := a.laptopAirplane(in.Action, keep)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "message": msg, "keepWifi": keep})
}

func (a *desktopApp) keepWifi() bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	return a.prefs.KeepWifi
}

// phoneAirplane asks the paired phone to switch airplane mode (cycle, on or
// off) and keeps this laptop rejoining the hotspot meanwhile.
func (a *desktopApp) phoneAirplane(ctx context.Context, action string) (int, map[string]any) {
	switch action {
	case "cycle", "on", "off":
	default:
		return http.StatusBadRequest, map[string]any{"ok": false, "message": "Use cycle, on or off."}
	}
	host, code := a.paired()
	if host == "" || code == "" {
		return http.StatusConflict, map[string]any{"ok": false, "message": "Pair the phone first: find it and enter its code."}
	}
	if action != "off" {
		_, _ = a.reconnect(10 * time.Minute)
	}
	body, _ := json.Marshal(map[string]string{"action": action, "from": "desktop"})
	ctx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.phoneEndpoint(host, code, "/api/airplane"), bytes.NewReader(body))
	if err != nil {
		return http.StatusInternalServerError, map[string]any{"ok": false, "message": err.Error()}
	}
	req.Header.Set("Content-Type", "application/json")
	res, err := a.client.Do(req)
	if err != nil {
		return http.StatusOK, map[string]any{"ok": false, "message": "The phone did not answer. Check that PocketBridge is sharing on the phone."}
	}
	defer res.Body.Close()
	var phone map[string]any
	_ = json.NewDecoder(io.LimitReader(res.Body, 64*1024)).Decode(&phone)
	if phone == nil {
		phone = map[string]any{}
	}
	if res.StatusCode == http.StatusForbidden {
		return http.StatusOK, map[string]any{"ok": false, "message": "The phone code changed. Enter the new code and press Save code."}
	}
	if res.StatusCode == http.StatusNotFound {
		return http.StatusOK, map[string]any{"ok": false, "message": "This phone's PocketBridge is too old for airplane mode from the laptop. Update it to 0.7."}
	}
	msg := firstString(phone, "message", "result", "error")
	ok := res.StatusCode < 300
	if v, has := phone["ok"].(bool); has && !v {
		ok = false
	}
	manual, _ := phone["manual"].(bool)
	started, _ := phone["started"].(bool)
	if msg == "" {
		if ok {
			msg = "The phone is switching airplane mode."
		} else {
			msg = fmt.Sprintf("The phone answered HTTP %d.", res.StatusCode)
		}
	}
	return http.StatusOK, map[string]any{"ok": ok, "message": msg, "setupNeeded": manual,
		"reconnecting": ok && (started || action == "on") && action != "off", "phone": phone}
}

func firstString(m map[string]any, keys ...string) string {
	for _, k := range keys {
		if s, ok := m[k].(string); ok && strings.TrimSpace(s) != "" {
			return s
		}
	}
	return ""
}

func (a *desktopApp) apiPhoneAirplane(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		Action string `json:"action"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Action == "" {
		in.Action = "cycle"
	}
	status, body := a.phoneAirplane(r.Context(), in.Action)
	writeJSON(w, status, body)
}

// windowURL is where each "open" button goes.
func (a *desktopApp) windowURL(what string) (string, error) {
	host, code := a.paired()
	helper := "http://127.0.0.1:" + strconv.Itoa(listenPort(liveCfg()))
	switch what {
	case "phone":
		if host == "" || code == "" {
			return "", errors.New("Pair the phone first: find it and enter its code.")
		}
		return "http://127.0.0.1:" + strconv.Itoa(a.port) + "/", nil
	case "screen", "camera":
		frag := url.Values{}
		if host != "" {
			frag.Set("phone", a.phoneBase(host))
		}
		if code != "" {
			frag.Set("code", code)
		}
		page := "/offline-screen"
		if what == "camera" {
			page = "/offline-camera"
		}
		u := helper + page
		if enc := frag.Encode(); enc != "" {
			u += "#" + enc
		}
		return u, nil
	case "desktop":
		return "http://127.0.0.1:" + strconv.Itoa(a.port) + desktopPagePrefix, nil
	}
	return "", fmt.Errorf("unknown window %q", what)
}

func (a *desktopApp) open(what string) (string, error) {
	switch what {
	case "desktop":
		return "", a.platform.OpenControlWindow()
	case "files":
		dir := liveCfg().ShareDir
		if dir == "" {
			return "", errors.New("No shared folder is set.")
		}
		if err := a.platform.OpenFolder(dir); err != nil {
			return "", err
		}
		return "Opened the shared folder " + dir + ". The phone sees it under Library → Laptop once the laptop link is saved on the phone.", nil
	}
	u, err := a.windowURL(what)
	if err != nil {
		return "", err
	}
	if err := a.platform.OpenAppWindow(u); err != nil {
		return "", err
	}
	switch what {
	case "screen":
		return "In the new window press Choose screen or window. On the phone: Screen → Watch Edge screen.", nil
	case "camera":
		return "Allow the camera in the new window. On the phone: Camera → the laptop tile.", nil
	}
	return "Opened the phone's PocketBridge page. Use Edge's ⋯ menu → Apps → Install this site as an app to keep it in the Start menu.", nil
}

func (a *desktopApp) apiOpen(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		What string `json:"what"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	msg, err := a.open(in.What)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "message": msg})
}

func (a *desktopApp) apiAutostart(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "on": a.platform.Autostart()})
		return
	}
	if !postOnly(w, r) {
		return
	}
	var in struct {
		On bool `json:"on"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if err := a.platform.SetAutostart(in.On); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": err.Error(), "on": a.platform.Autostart()})
		return
	}
	msg := "PocketBridge Desktop no longer starts with Windows."
	if in.On {
		msg = "PocketBridge Desktop starts with Windows (in the tray)."
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "on": a.platform.Autostart(), "message": msg})
}

func (a *desktopApp) apiKeepAwake(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	var in struct {
		Mode string `json:"mode"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	switch in.Mode {
	case "ac", "always", "never":
	default:
		writeJSON(w, http.StatusBadRequest, map[string]any{"ok": false, "message": "Use ac, always or never."})
		return
	}
	cfgMu.Lock()
	cfg.KeepAwake = in.Mode
	snapshot := cfg
	cfgMu.Unlock()
	if data, err := json.MarshalIndent(snapshot, "", "  "); err == nil {
		if err := os.WriteFile(configPath(), data, 0o600); err != nil {
			log.Printf("[desktop] could not save keep-awake: %v", err)
		}
	}
	msgs := map[string]string{"ac": "Keeps the laptop awake while it is plugged in.", "always": "Keeps the laptop awake, also on battery.", "never": "Windows sleeps on its usual schedule."}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "mode": in.Mode, "message": msgs[in.Mode]})
}

func (a *desktopApp) apiFirewall(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	if err := a.platform.AllowFirewall(); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "message": "Windows asks for administrator permission once; after Yes the phone can reach this laptop on port 7070 on any network."})
}

func (a *desktopApp) apiHelperQR(w http.ResponseWriter, r *http.Request) {
	links := a.helperLinks()
	if len(links) == 0 {
		http.Error(w, "no hotspot address yet", http.StatusNotFound)
		return
	}
	png, err := qrcode.Encode(links[0], qrcode.Medium, 360)
	if err != nil {
		http.Error(w, "could not draw the QR code", http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(png)
}

func (a *desktopApp) apiShow(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	if err := a.platform.OpenControlWindow(); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "message": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (a *desktopApp) apiQuit(w http.ResponseWriter, r *http.Request) {
	if !postOnly(w, r) {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "message": "PocketBridge Desktop is closing. Start it again from the Start menu."})
	if f, ok := w.(http.Flusher); ok {
		f.Flush()
	}
	go func() {
		time.Sleep(300 * time.Millisecond)
		a.stop()
	}()
}

// stop ends the app once: the tray loop returns and runDesktop exits.
func (a *desktopApp) stop() {
	a.quitOnce.Do(func() {
		// Platform first: whoever waits on a.quit may read the platform's state next.
		a.platform.Quit()
		close(a.quit)
	})
}

// ---- process ----

// askRunning sends one desktop API call to a copy already on 7071.
func askRunning(api string) error {
	c := &http.Client{Timeout: 4 * time.Second, Transport: &http.Transport{Proxy: nil}}
	req, _ := http.NewRequest(http.MethodPost, "http://127.0.0.1:"+strconv.Itoa(desktopPort)+desktopAPIPrefix+api, strings.NewReader("{}"))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set(desktopHeader, "1")
	res, err := c.Do(req)
	if err != nil {
		return err
	}
	res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("HTTP %d", res.StatusCode)
	}
	return nil
}

// runDesktop is main() for the desktop app. It returns the exit code.
func runDesktop(args []string) int {
	desktopFlag = true
	opts, err := parseDesktopArgs(args)
	if err != nil {
		desktopFail(err.Error())
		return 2
	}
	setAppUserModelID(desktopAUMID)
	switch {
	case opts.Stamp != "":
		if err := stampShortcut(opts.Stamp, desktopAUMID); err != nil {
			log.Printf("[desktop] stamp %s: %v", opts.Stamp, err)
			return 1
		}
		return 0
	case opts.Quit:
		if err := askRunning("quit"); err != nil {
			return 5 // nothing was running (the installer reads 0 as "it was running")
		}
		// Wait for the port to free so an installer can replace the exe.
		for i := 0; i < 40; i++ {
			if c, err := net.DialTimeout("tcp", "127.0.0.1:"+strconv.Itoa(desktopPort), 200*time.Millisecond); err == nil {
				c.Close()
				time.Sleep(150 * time.Millisecond)
				continue
			}
			break
		}
		return 0
	case opts.Window:
		return runControlWindow("http://127.0.0.1:" + strconv.Itoa(desktopPort) + desktopPagePrefix)
	}

	// Single instance: whoever holds 127.0.0.1:7071 is the app.
	control, err := net.Listen("tcp", "127.0.0.1:"+strconv.Itoa(desktopPort))
	if err != nil {
		if !opts.Hidden {
			if askRunning("show") == nil {
				return 0
			}
		} else if askRunning("state") == nil || isAddrInUse(err) {
			return 0
		}
		desktopFail(fmt.Sprintf("PocketBridge Desktop could not start: port %d on this laptop is used by another program (%v).", desktopPort, err))
		return 1
	}
	dir := desktopDataDir()
	platform := newDesktopPlatform()
	app := newDesktopApp(dir, platform)
	platform.attach(app)

	helper, herr := openHelper()
	app.mu.Lock()
	if herr != nil {
		app.helperErr = herr.Error()
		log.Printf("[desktop] helper not started: %v", herr)
	} else {
		app.helperUp = true
	}
	app.mu.Unlock()
	if herr != nil {
		// openHelper failed before it set up the log file: still keep one.
		setupLogFile()
	}
	log.Printf("[desktop] %s %s, data in %s", desktopAppName, helperVersion, dir)
	if helper != nil {
		go func() {
			if err := serveHelper(helper); err != nil {
				log.Printf("[desktop] helper stopped: %v", err)
				app.mu.Lock()
				app.helperUp, app.helperErr = false, err.Error()
				app.mu.Unlock()
			}
		}()
	}
	server := &http.Server{Handler: app.handler(), ReadHeaderTimeout: 10 * time.Second}
	go func() {
		if err := server.Serve(control); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Printf("[desktop] control server: %v", err)
		}
	}()

	if host, code := app.paired(); host != "" && code != "" {
		rememberPhone(host, code)
	}
	app.discover()
	if !opts.Hidden {
		go func() {
			if err := platform.OpenControlWindow(); err != nil {
				log.Printf("[desktop] window: %v", err)
			}
		}()
	}
	platform.runTray(app) // blocks until Quit
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	_ = server.Shutdown(ctx)
	cancel()
	log.Printf("[desktop] quit")
	return 0
}
