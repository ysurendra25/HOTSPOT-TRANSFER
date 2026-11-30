package main

// Tests for the PocketBridge Desktop control server: Host and header checks,
// the reverse proxy to the phone (code injection, page rewrite, CORS strip,
// cross-site refusal, streaming) and the API. No Windows APIs are touched:
// the platform, radios, power and relay are fakes, and the "phone" is a local
// test server, so these run with plain `go test` on any OS.

import (
	"bufio"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

type fakePlatform struct {
	mu        sync.Mutex
	opened    []string
	controls  int
	folders   []string
	autostart bool
	quits     int
	firewall  int
}

func (f *fakePlatform) OpenControlWindow() error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.controls++
	return nil
}
func (f *fakePlatform) OpenAppWindow(u string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.opened = append(f.opened, u)
	return nil
}
func (f *fakePlatform) OpenFolder(d string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.folders = append(f.folders, d)
	return nil
}
func (f *fakePlatform) Autostart() bool { f.mu.Lock(); defer f.mu.Unlock(); return f.autostart }
func (f *fakePlatform) SetAutostart(on bool) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.autostart = on
	return nil
}
func (f *fakePlatform) AllowFirewall() error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.firewall++
	return nil
}
func (f *fakePlatform) Quit()          { f.mu.Lock(); defer f.mu.Unlock(); f.quits++ }
func (f *fakePlatform) quitCount() int { f.mu.Lock(); defer f.mu.Unlock(); return f.quits }

// fakePhone is a minimal PocketBridge phone server.
type fakePhone struct {
	code string
	mu   sync.Mutex
	seen []*http.Request
	body []string
}

func (p *fakePhone) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	b, _ := io.ReadAll(r.Body)
	p.mu.Lock()
	p.seen = append(p.seen, r.Clone(r.Context()))
	p.body = append(p.body, string(b))
	p.mu.Unlock()
	switch r.URL.Path {
	case "/health":
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"ok":true}`)
		return
	case "/", "/index.html":
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		io.WriteString(w, `<!doctype html><html><head><title>PocketBridge</title></head><body>phone page</body></html>`)
		return
	}
	if r.URL.Query().Get("code") != p.code {
		w.WriteHeader(http.StatusForbidden)
		io.WriteString(w, `{"error":"Enter the code"}`)
		return
	}
	switch r.URL.Path {
	case "/api/session":
		io.WriteString(w, `{"ok":true}`)
	case "/api/files":
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"items":[]}`)
	case "/api/airplane":
		var in map[string]string
		_ = json.Unmarshal(b, &in)
		w.Header().Set("Content-Type", "application/json")
		if in["action"] == "on" {
			io.WriteString(w, `{"ok":true,"manual":true,"result":"shown on the phone"}`)
			return
		}
		io.WriteString(w, `{"ok":true,"started":true,"message":"Airplane mode cycling"}`)
	case "/api/upload":
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"ok":true,"bytes":%d}`, len(b))
	case "/api/stream":
		fl := w.(http.Flusher)
		w.Header().Set("Content-Type", "text/plain")
		io.WriteString(w, "first\n")
		fl.Flush()
		time.Sleep(400 * time.Millisecond)
		io.WriteString(w, "second\n")
	default:
		http.NotFound(w, r)
	}
}

func (p *fakePhone) last() *http.Request {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.seen[len(p.seen)-1]
}

type desktopRig struct {
	app      *desktopApp
	plat     *fakePlatform
	phone    *fakePhone
	server   *httptest.Server
	base     string
	paired   []string
	radios   []string
	power    []string
	schedule []string
}

func newDesktopRig(t *testing.T) *desktopRig {
	t.Helper()
	r := &desktopRig{plat: &fakePlatform{}, phone: &fakePhone{code: "123456"}}
	phoneSrv := httptest.NewServer(r.phone)
	t.Cleanup(phoneSrv.Close)
	pu, _ := url.Parse(phoneSrv.URL)
	phonePort, _ := strconv.Atoi(pu.Port())

	a := newDesktopApp(t.TempDir(), r.plat)
	a.phonePort = phonePort
	a.allowLoop = true
	a.candidates = func() []string { return []string{"127.0.0.2", "127.0.0.1"} }
	a.onPaired = func(host, code string) { r.paired = append(r.paired, host+"/"+code) }
	a.laptopRadios = func(on, keep bool) (string, error) {
		r.radios = append(r.radios, fmt.Sprintf("on=%v keep=%v", on, keep))
		return "WiFi=On", nil
	}
	a.reconnect = func(time.Duration) (string, error) { return "PhoneHotspot", nil }
	a.helperLinks = func() []string { return []string{"http://192.168.43.20:7070/?t=abc"} }
	a.runPower = func(req powerRequest) (int, map[string]any, string) {
		r.power = append(r.power, fmt.Sprintf("%s confirm=%v", req.Action, req.Confirm))
		if req.Action == "sleep" {
			return http.StatusAccepted, map[string]any{"ok": true, "message": "sleeping"}, "sleep"
		}
		return http.StatusOK, map[string]any{"ok": true, "message": "Laptop locked."}, ""
	}
	a.schedule = func(action string) { r.schedule = append(r.schedule, action) }
	r.app = a

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	a.port = ln.Addr().(*net.TCPAddr).Port
	srv := httptest.NewUnstartedServer(a.handler())
	srv.Listener.Close()
	srv.Listener = ln
	srv.Start()
	t.Cleanup(srv.Close)
	r.server = srv
	r.base = "http://127.0.0.1:" + strconv.Itoa(a.port)
	return r
}

func (r *desktopRig) do(t *testing.T, method, path string, body string, hdr map[string]string) (*http.Response, string) {
	t.Helper()
	req, err := http.NewRequest(method, r.base+path, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	if body != "" {
		req.Header.Set("Content-Type", "application/json")
	}
	for k, v := range hdr {
		if k == "Host" {
			req.Host = v
			continue
		}
		req.Header.Set(k, v)
	}
	c := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := c.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(res.Body)
	res.Body.Close()
	return res, string(b)
}

var desk = map[string]string{desktopHeader: "1"}

func (r *desktopRig) pair(t *testing.T) {
	t.Helper()
	res, body := r.do(t, "POST", "/_desktop/api/pair", `{"address":"127.0.0.1","code":"123456"}`, desk)
	if res.StatusCode != 200 || !strings.Contains(body, `"ok":true`) {
		t.Fatalf("pair: %d %s", res.StatusCode, body)
	}
}

func TestDesktopHostCheck(t *testing.T) {
	r := newDesktopRig(t)
	port := strconv.Itoa(r.app.port)
	for host, want := range map[string]int{
		"127.0.0.1:" + port:     200,
		"localhost:" + port:     200,
		"LOCALHOST:" + port:     200,
		"evil.example:" + port:  403,
		"127.0.0.1":             403,
		"192.168.43.20:" + port: 403,
	} {
		res, _ := r.do(t, "GET", "/_desktop/api/state", "", map[string]string{"Host": host})
		if res.StatusCode != want {
			t.Errorf("Host %q: got %d, want %d", host, res.StatusCode, want)
		}
	}
	// A request from another machine is refused even with the right Host.
	req := httptest.NewRequest("GET", "/_desktop/api/state", nil)
	req.Host = "127.0.0.1:" + port
	req.RemoteAddr = "192.168.43.1:5555"
	rec := httptest.NewRecorder()
	r.app.handler().ServeHTTP(rec, req)
	if rec.Code != 403 {
		t.Fatalf("remote peer: got %d, want 403", rec.Code)
	}
}

func TestDesktopAPIRequiresHeaderOnWrites(t *testing.T) {
	r := newDesktopRig(t)
	res, _ := r.do(t, "POST", "/_desktop/api/quit", `{}`, nil)
	if res.StatusCode != 403 {
		t.Fatalf("POST without %s: got %d, want 403", desktopHeader, res.StatusCode)
	}
	res, _ = r.do(t, "POST", "/_desktop/api/quit", `{}`, map[string]string{desktopHeader: "yes"})
	if res.StatusCode != 403 {
		t.Fatalf("POST with a wrong header value: got %d", res.StatusCode)
	}
	// A form post (text/plain) is refused even with the header.
	req, _ := http.NewRequest("POST", r.base+"/_desktop/api/prefs", strings.NewReader("keepWifi=1"))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set(desktopHeader, "1")
	res2, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	res2.Body.Close()
	if res2.StatusCode != http.StatusUnsupportedMediaType {
		t.Fatalf("form post: got %d, want 415", res2.StatusCode)
	}
	if r.plat.quitCount() != 0 {
		t.Fatal("quit ran without the header")
	}
	res, body := r.do(t, "GET", "/_desktop/api/state", "", nil)
	if res.StatusCode != 200 || !strings.Contains(body, `"app":"PocketBridge Desktop"`) {
		t.Fatalf("state: %d %s", res.StatusCode, body)
	}
	res, _ = r.do(t, "POST", "/_desktop/api/quit", `{}`, desk)
	if res.StatusCode != 200 {
		t.Fatalf("quit: %d", res.StatusCode)
	}
	select {
	case <-r.app.quit:
	case <-time.After(3 * time.Second):
		t.Fatal("quit did not stop the app")
	}
	if n := r.plat.quitCount(); n != 1 {
		t.Fatalf("platform quit %d times", n)
	}
	res, _ = r.do(t, "GET", "/_desktop/api/nope", "", nil)
	if res.StatusCode != 404 {
		t.Fatalf("unknown API: %d", res.StatusCode)
	}
}

func TestDesktopPagesAndHeaders(t *testing.T) {
	r := newDesktopRig(t)
	res, body := r.do(t, "GET", "/_desktop/", "", nil)
	if res.StatusCode != 200 || !strings.Contains(body, "PocketBridge Desktop") || !strings.Contains(body, `/_desktop/manifest.webmanifest`) {
		t.Fatalf("page: %d", res.StatusCode)
	}
	if csp := res.Header.Get("Content-Security-Policy"); !strings.Contains(csp, "frame-ancestors 'none'") {
		t.Fatalf("CSP %q", csp)
	}
	if strings.Contains(body, "<script>") {
		t.Fatal("inline script would be blocked by the CSP")
	}
	res, _ = r.do(t, "GET", "/_desktop/sw.js", "", nil)
	if res.Header.Get("Service-Worker-Allowed") != "/" {
		t.Fatal("service worker must be allowed to control /")
	}
	for _, m := range []string{"manifest.webmanifest", "phone.webmanifest"} {
		res, body = r.do(t, "GET", "/_desktop/"+m, "", nil)
		var mf struct {
			Name, StartURL, Scope, Display string
			Icons                          []map[string]string
		}
		if res.StatusCode != 200 || json.Unmarshal([]byte(body), &mf) != nil || len(mf.Icons) < 2 {
			t.Fatalf("%s: %d %s", m, res.StatusCode, body)
		}
		for _, ic := range mf.Icons {
			if res, _ := r.do(t, "GET", ic["src"], "", nil); res.StatusCode != 200 || res.Header.Get("Content-Type") != "image/png" {
				t.Fatalf("icon %s: %d", ic["src"], res.StatusCode)
			}
		}
	}
	for _, p := range []string{"/_desktop/../main.go", "/_desktop/.hidden", "/_desktop/x/y"} {
		if res, _ := r.do(t, "GET", p, "", nil); res.StatusCode != 404 {
			t.Errorf("%s: %d", p, res.StatusCode)
		}
	}
	if res, _ := r.do(t, "POST", "/_desktop/", "", nil); res.StatusCode != 405 {
		t.Fatalf("POST page: %d", res.StatusCode)
	}
}

func TestDesktopProxyBeforePairing(t *testing.T) {
	r := newDesktopRig(t)
	res, _ := r.do(t, "GET", "/", "", map[string]string{"Accept": "text/html"})
	if res.StatusCode != http.StatusFound || !strings.HasPrefix(res.Header.Get("Location"), "/_desktop/") {
		t.Fatalf("unpaired page: %d %s", res.StatusCode, res.Header.Get("Location"))
	}
	res, _ = r.do(t, "GET", "/api/files", "", nil)
	if res.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("unpaired API: %d", res.StatusCode)
	}
}

func TestDesktopPairing(t *testing.T) {
	r := newDesktopRig(t)
	res, body := r.do(t, "POST", "/_desktop/api/pair", `{"address":"127.0.0.1","code":"654321"}`, desk)
	if res.StatusCode != 403 || !strings.Contains(body, "did not work") {
		t.Fatalf("wrong code: %d %s", res.StatusCode, body)
	}
	res, _ = r.do(t, "POST", "/_desktop/api/pair", `{"address":"8.8.8.8","code":"123456"}`, desk)
	if res.StatusCode != 400 {
		t.Fatalf("public address: %d", res.StatusCode)
	}
	res, _ = r.do(t, "POST", "/_desktop/api/pair", `{"address":"127.0.0.1","code":"12a456"}`, desk)
	if res.StatusCode != 400 {
		t.Fatalf("bad code: %d", res.StatusCode)
	}
	r.pair(t)
	if len(r.paired) != 1 || r.paired[0] != "127.0.0.1/123456" {
		t.Fatalf("relay not started: %v", r.paired)
	}
	// Saved: a new app on the same folder starts paired.
	b := newDesktopApp(strings.TrimSuffix(r.app.prefsPath, desktopPrefsFile), &fakePlatform{})
	b.allowLoop = true
	b.loadPrefs()
	if h, c := b.paired(); h != "127.0.0.1" || c != "123456" {
		t.Fatalf("prefs not saved: %q %q", h, c)
	}
	_, body = r.do(t, "GET", "/_desktop/api/state", "", nil)
	if !strings.Contains(body, `"paired":true`) || strings.Contains(body, "123456") {
		t.Fatalf("state must say paired and never show the code: %s", body)
	}
	_, body = r.do(t, "GET", "/_desktop/api/ping", "", nil)
	if !strings.Contains(body, `"reachable":true`) || !strings.Contains(body, `"authorized":true`) {
		t.Fatalf("ping: %s", body)
	}
}

func TestDesktopFindPhone(t *testing.T) {
	r := newDesktopRig(t)
	res, body := r.do(t, "POST", "/_desktop/api/find", `{}`, desk)
	if res.StatusCode != 200 || !strings.Contains(body, `"phone":"127.0.0.1"`) {
		t.Fatalf("find: %d %s", res.StatusCode, body)
	}
	res, body = r.do(t, "POST", "/_desktop/api/find", `{"address":"http://127.0.0.1:`+strconv.Itoa(r.app.phonePort)+`/"}`, desk)
	if res.StatusCode != 200 || !strings.Contains(body, `"ok":true`) {
		t.Fatalf("find typed link: %d %s", res.StatusCode, body)
	}
}

func TestDesktopProxyInjectsCode(t *testing.T) {
	r := newDesktopRig(t)
	r.pair(t)
	// The page's stale code is replaced by the paired one.
	res, body := r.do(t, "GET", "/api/files?kind=all&code=999999", "", map[string]string{"Cookie": "pcr=secret", "Referer": "http://127.0.0.1/x"})
	if res.StatusCode != 200 || body != `{"items":[]}` {
		t.Fatalf("files: %d %s", res.StatusCode, body)
	}
	got := r.phone.last()
	if got.URL.Query().Get("code") != "123456" || got.URL.Query().Get("kind") != "all" {
		t.Fatalf("phone saw %s", got.URL.RawQuery)
	}
	if got.Header.Get("Cookie") != "" || got.Header.Get("Referer") != "" || got.Header.Get(desktopHeader) != "" {
		t.Fatal("cookie, referer or desktop header leaked to the phone")
	}
	if res.Header.Get("Access-Control-Allow-Origin") != "" {
		t.Fatal("the phone's CORS grant must not reach other sites through 127.0.0.1")
	}
	// A token request keeps its own credential.
	r.do(t, "GET", "/api/files?token=T", "", nil)
	if q := r.phone.last().URL.Query(); q.Get("code") != "" || q.Get("token") != "T" {
		t.Fatalf("token request rewritten: %v", q)
	}
}

func TestDesktopProxyRewritesPhonePage(t *testing.T) {
	r := newDesktopRig(t)
	r.pair(t)
	res, body := r.do(t, "GET", "/", "", map[string]string{"Accept": "text/html"})
	if res.StatusCode != 200 {
		t.Fatalf("page: %d", res.StatusCode)
	}
	for _, want := range []string{`<link rel="manifest" href="/_desktop/phone.webmanifest">`, `localStorage.setItem("pocketbridge_code","123456")`, `serviceWorker.register('/_desktop/sw.js',{scope:'/'})`,
		`window.PB_DESKTOP=1;`, `window.PB_PHONE_ORIGIN="` + r.app.phoneBase(r.app.prefs.Phone) + `"`} {
		if !strings.Contains(body, want) {
			t.Fatalf("page lacks %s:\n%s", want, body)
		}
	}
	if strings.Index(body, "phone.webmanifest") > strings.Index(body, "</head>") {
		t.Fatal("snippet must be inside <head>")
	}
	if res.ContentLength != int64(len(body)) {
		t.Fatalf("Content-Length %d for %d bytes", res.ContentLength, len(body))
	}
	if ae := r.phone.last().Header.Get("Accept-Encoding"); ae != "identity" {
		t.Fatalf("page fetched with Accept-Encoding %q", ae)
	}
}

func TestDesktopProxyRefusesCrossSiteWrites(t *testing.T) {
	r := newDesktopRig(t)
	r.pair(t)
	res, _ := r.do(t, "POST", "/api/upload", "evil", map[string]string{"Origin": "http://evil.example"})
	if res.StatusCode != 403 {
		t.Fatalf("cross-origin POST: %d", res.StatusCode)
	}
	res, _ = r.do(t, "POST", "/api/upload", "evil", map[string]string{"Sec-Fetch-Site": "cross-site"})
	if res.StatusCode != 403 {
		t.Fatalf("cross-site POST: %d", res.StatusCode)
	}
	res, body := r.do(t, "POST", "/api/upload", "hello", map[string]string{"Origin": r.base, "Sec-Fetch-Site": "same-origin"})
	if res.StatusCode != 200 || !strings.Contains(body, `"bytes":5`) {
		t.Fatalf("same-origin upload: %d %s", res.StatusCode, body)
	}
	if o := r.phone.last().Header.Get("Origin"); o != r.app.phoneBase("127.0.0.1") {
		t.Fatalf("Origin to phone %q", o)
	}
}

func TestDesktopProxyStreams(t *testing.T) {
	r := newDesktopRig(t)
	r.pair(t)
	res, err := http.Get(r.base + "/api/stream")
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	start := time.Now()
	line, err := bufio.NewReader(res.Body).ReadString('\n')
	if err != nil || line != "first\n" {
		t.Fatalf("first line %q %v", line, err)
	}
	if time.Since(start) > 300*time.Millisecond {
		t.Fatal("the proxy buffered a streaming response")
	}
}

func TestDesktopProxyPhoneDown(t *testing.T) {
	r := newDesktopRig(t)
	r.pair(t)
	r.app.mu.Lock()
	r.app.prefs.Phone = "127.0.0.1"
	r.app.phonePort = 1 // nothing listens there
	r.app.mu.Unlock()
	res, body := r.do(t, "GET", "/", "", map[string]string{"Accept": "text/html"})
	if res.StatusCode != http.StatusBadGateway || !strings.Contains(body, "did not answer") {
		t.Fatalf("phone down: %d %s", res.StatusCode, body)
	}
}

func TestDesktopPhoneAirplane(t *testing.T) {
	r := newDesktopRig(t)
	res, _ := r.do(t, "POST", "/_desktop/api/phone-airplane", `{"action":"cycle"}`, desk)
	if res.StatusCode != http.StatusConflict {
		t.Fatalf("unpaired: %d", res.StatusCode)
	}
	r.pair(t)
	_, body := r.do(t, "POST", "/_desktop/api/phone-airplane", `{"action":"cycle"}`, desk)
	if !strings.Contains(body, `"reconnecting":true`) || !strings.Contains(body, "Airplane mode cycling") {
		t.Fatalf("cycle: %s", body)
	}
	got := r.phone.last()
	if got.URL.Path != "/api/airplane" || got.URL.Query().Get("code") != "123456" || !strings.Contains(r.phone.body[len(r.phone.body)-1], `"action":"cycle"`) {
		t.Fatalf("phone saw %s %s", got.URL, r.phone.body[len(r.phone.body)-1])
	}
	_, body = r.do(t, "POST", "/_desktop/api/phone-airplane", `{"action":"on"}`, desk)
	if !strings.Contains(body, `"setupNeeded":true`) || !strings.Contains(body, "shown on the phone") {
		t.Fatalf("on: %s", body)
	}
	res, _ = r.do(t, "POST", "/_desktop/api/phone-airplane", `{"action":"reboot"}`, desk)
	if res.StatusCode != 400 {
		t.Fatalf("bad action: %d", res.StatusCode)
	}
}

func TestDesktopLaptopAirplane(t *testing.T) {
	r := newDesktopRig(t)
	_, body := r.do(t, "POST", "/_desktop/api/laptop-airplane", `{"action":"cycle","keepWifi":true}`, desk)
	if !strings.Contains(body, `"ok":true`) {
		t.Fatalf("cycle: %s", body)
	}
	if strings.Join(r.radios, ",") != "on=false keep=true,on=true keep=false" {
		t.Fatalf("radios: %v", r.radios)
	}
	r.radios = nil
	r.do(t, "POST", "/_desktop/api/prefs", `{"keepWifi":true}`, desk)
	r.do(t, "POST", "/_desktop/api/laptop-airplane", `{"action":"on"}`, desk)
	if strings.Join(r.radios, ",") != "on=false keep=true" {
		t.Fatalf("saved keep-Wi-Fi not used: %v", r.radios)
	}
	_, body = r.do(t, "POST", "/_desktop/api/laptop-airplane", `{"action":"sideways"}`, desk)
	if !strings.Contains(body, `"ok":false`) {
		t.Fatalf("bad action: %s", body)
	}
}

func TestDesktopLaptopPower(t *testing.T) {
	r := newDesktopRig(t)
	_, body := r.do(t, "POST", "/_desktop/api/laptop-power", `{"action":"lock"}`, desk)
	if !strings.Contains(body, "Laptop locked.") {
		t.Fatalf("lock: %s", body)
	}
	res, _ := r.do(t, "POST", "/_desktop/api/laptop-power", `{"action":"sleep"}`, desk)
	if res.StatusCode != http.StatusAccepted || len(r.schedule) != 1 || r.schedule[0] != "sleep" {
		t.Fatalf("sleep: %d %v", res.StatusCode, r.schedule)
	}
	if r.power[1] != "sleep confirm=true" {
		t.Fatalf("power: %v", r.power)
	}
	if res, _ := r.do(t, "GET", "/_desktop/api/laptop-power", "", nil); res.StatusCode != 405 {
		t.Fatalf("GET power: %d", res.StatusCode)
	}
}

func TestDesktopOpenWindows(t *testing.T) {
	r := newDesktopRig(t)
	_, body := r.do(t, "POST", "/_desktop/api/open", `{"what":"phone"}`, desk)
	if !strings.Contains(body, `"ok":false`) {
		t.Fatalf("phone before pairing: %s", body)
	}
	r.pair(t)
	r.do(t, "POST", "/_desktop/api/open", `{"what":"phone"}`, desk)
	r.do(t, "POST", "/_desktop/api/open", `{"what":"screen"}`, desk)
	r.do(t, "POST", "/_desktop/api/open", `{"what":"camera"}`, desk)
	r.do(t, "POST", "/_desktop/api/show", `{}`, desk)
	if len(r.plat.opened) != 3 || r.plat.controls != 1 {
		t.Fatalf("opened %v, control windows %d", r.plat.opened, r.plat.controls)
	}
	if r.plat.opened[0] != r.base+"/" {
		t.Fatalf("phone window %s", r.plat.opened[0])
	}
	for i, page := range []string{"/offline-screen#", "/offline-camera#"} {
		u := r.plat.opened[i+1]
		if !strings.Contains(u, ":7070"+page) || !strings.Contains(u, "code=123456") || !strings.Contains(u, "phone=http%3A%2F%2F127.0.0.1%3A") {
			t.Fatalf("capture window %s", u)
		}
	}
}

func TestDesktopSettingsAPI(t *testing.T) {
	r := newDesktopRig(t)
	_, body := r.do(t, "POST", "/_desktop/api/autostart", `{"on":true}`, desk)
	if !strings.Contains(body, `"on":true`) || !r.plat.autostart {
		t.Fatalf("autostart: %s", body)
	}
	r.do(t, "POST", "/_desktop/api/firewall", `{}`, desk)
	if r.plat.firewall != 1 {
		t.Fatal("firewall not asked")
	}
	res, _ := r.do(t, "POST", "/_desktop/api/keep-awake", `{"mode":"sometimes"}`, desk)
	if res.StatusCode != 400 {
		t.Fatalf("keep-awake bad mode: %d", res.StatusCode)
	}
	res, _ = r.do(t, "GET", "/_desktop/api/helper-qr.png", "", nil)
	if res.StatusCode != 200 || res.Header.Get("Content-Type") != "image/png" {
		t.Fatalf("qr: %d", res.StatusCode)
	}
}

func TestDesktopArgs(t *testing.T) {
	o, err := parseDesktopArgs([]string{"--desktop", "--hidden", "--stamp-shortcut", `C:\x\PocketBridge Desktop.lnk`})
	if err != nil || !o.Hidden || o.Stamp != `C:\x\PocketBridge Desktop.lnk` {
		t.Fatalf("%+v %v", o, err)
	}
	if _, err := parseDesktopArgs([]string{"--stamp-shortcut"}); err == nil {
		t.Fatal("missing shortcut path accepted")
	}
	if _, err := parseDesktopArgs([]string{"--stamp-shortcut=a.exe"}); err == nil {
		t.Fatal("non-.lnk accepted")
	}
	if o, _ := parseDesktopArgs([]string{"--quit", "--window", "--future-flag"}); !o.Quit || !o.Window {
		t.Fatalf("%+v", o)
	}
	if desktopRequested(nil) || desktopRequested([]string{"-v"}) || !desktopRequested([]string{"--desktop"}) || !desktopRequested([]string{"--quit"}) {
		t.Fatal("desktopRequested")
	}
}

func TestDesktopPhoneHostValidation(t *testing.T) {
	a := newDesktopApp(t.TempDir(), &fakePlatform{})
	for in, want := range map[string]string{
		"192.168.43.1":                "192.168.43.1",
		" 10.0.0.7 ":                  "10.0.0.7",
		"http://192.168.43.1:43117/":  "192.168.43.1",
		"172.20.10.1:43117":           "172.20.10.1",
		"192.0.0.4":                   "192.0.0.4",
		"8.8.8.8":                     "",
		"127.0.0.1":                   "",
		"192.168.43.1:8080":           "",
		"https://192.168.43.1:43117/": "",
		"phone.local":                 "",
		"":                            "",
	} {
		got, err := a.validPhoneHost(in)
		if (err == nil) != (want != "") || got != want {
			t.Errorf("%q: got %q %v, want %q", in, got, err, want)
		}
	}
}

func TestDesktopPhoneCandidates(t *testing.T) {
	c := phoneCandidates([]string{"192.168.43.20", "10.1.2.3", "bogus"})
	if len(c) != 2*253 {
		t.Fatalf("%d candidates", len(c))
	}
	if c[0] != "192.168.43.1" || c[2] != "10.1.2.1" {
		t.Fatalf("gateways first: %v", c[:4])
	}
	for _, h := range c {
		if h == "192.168.43.20" || h == "10.1.2.3" {
			t.Fatal("own address probed")
		}
	}
}

func TestInjectPhonePageReplacesOwnManifest(t *testing.T) {
	page := `<html><head><link rel="manifest" href="/manifest.webmanifest" data-pb-manifest></head><body></body></html>`
	out := string(injectPhonePage([]byte(page), "123456", "http://192.168.43.1:43117"))
	if strings.Contains(out, `href="/manifest.webmanifest"`) || strings.Count(out, `rel="manifest"`) != 1 {
		t.Fatalf("phone manifest not replaced: %s", out)
	}
	if !strings.Contains(out, `window.PB_PHONE_ORIGIN="http://192.168.43.1:43117"`) {
		t.Fatalf("phone origin missing: %s", out)
	}
	// A hostile value cannot close the script.
	out = string(injectPhonePage([]byte(page), "1", `http://x</script><script>alert(1)`))
	if strings.Contains(out, "</script><script>alert") {
		t.Fatalf("origin not escaped: %s", out)
	}
}

func TestInjectPhonePageWithoutHead(t *testing.T) {
	out := string(injectPhonePage([]byte("<p>x</p>"), `1"2`, "http://192.168.43.1:43117"))
	if !strings.HasPrefix(out, `<link rel="manifest"`) || !strings.Contains(out, `"1\"2"`) {
		t.Fatalf("%s", out)
	}
}
