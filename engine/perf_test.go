package engine

import (
	"bytes"
	"crypto/tls"
	"crypto/x509"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// A browser fetching several things from one HTTPS site should reuse ONE tunnel to
// the proxy, speak HTTP/2 over it, and never wait for a streamed reply to "finish".
func TestTunnelsReuseConnectionAndSpeakH2(t *testing.T) {
	up := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, "part1-")
		w.(http.Flusher).Flush() // streamed: no Content-Length, like most dynamic pages
		io.WriteString(w, "part2")
	}))
	up.EnableHTTP2 = true
	up.StartTLS()
	defer up.Close()

	ca, err := LoadOrCreateCA(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	p := newProxy(ca, newStore(100))
	p.tr.TLSClientConfig = &tls.Config{InsecureSkipVerify: true}

	var conns atomic.Int32
	ps := httptest.NewUnstartedServer(p)
	ps.Config.ConnState = func(_ net.Conn, s http.ConnState) {
		if s == http.StateNew {
			conns.Add(1)
		}
	}
	ps.Start()
	defer ps.Close()

	pool := x509.NewCertPool()
	pool.AddCert(ca.cert)
	purl, _ := url.Parse(ps.URL)
	client := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{
		Proxy:             http.ProxyURL(purl),
		TLSClientConfig:   &tls.Config{RootCAs: pool},
		ForceAttemptHTTP2: true,
	}}

	start := time.Now()
	for i := 0; i < 3; i++ {
		resp, err := client.Get(up.URL + "/x")
		if err != nil {
			t.Fatal(err)
		}
		b, err := io.ReadAll(resp.Body)
		resp.Body.Close()
		if err != nil || string(b) != "part1-part2" {
			t.Fatalf("body = %q, err = %v", b, err)
		}
		if i == 0 && resp.Proto != "HTTP/2.0" {
			t.Errorf("browser-side protocol = %s, want HTTP/2.0", resp.Proto)
		}
	}
	if d := time.Since(start); d > 2*time.Second {
		t.Errorf("3 small requests took %s: something is waiting on a timeout", d)
	}
	if n := conns.Load(); n != 1 {
		t.Errorf("client had to open %d tunnels to the proxy for 3 requests, want 1", n)
	}
}

// Plain HTTP/1.1 clients (most apps) must keep working, including big streamed bodies.
func TestHTTP1ClientStreamedBody(t *testing.T) {
	big := strings.Repeat("0123456789abcdef", 64<<10) // 1 MiB
	up := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		for i := 0; i < 16; i++ {
			io.WriteString(w, big[i*(64<<10):(i+1)*(64<<10)])
			w.(http.Flusher).Flush()
		}
	}))
	defer up.Close()

	ca, _ := LoadOrCreateCA(t.TempDir())
	p := newProxy(ca, newStore(100))
	p.tr.TLSClientConfig = &tls.Config{InsecureSkipVerify: true}
	ps := httptest.NewServer(p)
	defer ps.Close()

	pool := x509.NewCertPool()
	pool.AddCert(ca.cert)
	purl, _ := url.Parse(ps.URL)
	client := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{
		Proxy: http.ProxyURL(purl), TLSClientConfig: &tls.Config{RootCAs: pool},
	}}
	for i := 0; i < 2; i++ {
		resp, err := client.Get(up.URL)
		if err != nil {
			t.Fatal(err)
		}
		b, err := io.ReadAll(resp.Body)
		resp.Body.Close()
		if err != nil || string(b) != big {
			t.Fatalf("round %d: got %d bytes (want %d), err = %v", i, len(b), len(big), err)
		}
	}
}

func waitFlows(t *testing.T, st *store, n int) {
	t.Helper()
	for i := 0; i < 150; i++ {
		list, _ := st.changes(0, 0)
		done := 0
		for _, s := range list {
			if s.Done {
				done++
			}
		}
		if done >= n {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %d finished flows", n)
}

func waitPass(t *testing.T, p *Proxy, authority string, want bool) {
	t.Helper()
	for i := 0; i < 150; i++ {
		if p.pass.has(authority) == want {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("pass-through state for %s never became %v", authority, want)
}

// An app that rejects our certificate must not stay broken: after the first failure
// the host is tunnelled straight through and works (uninspected).
func TestPassthroughAfterRejectedCert(t *testing.T) {
	up := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprint(w, "direct")
	}))
	defer up.Close()

	ca, _ := LoadOrCreateCA(t.TempDir())
	st := newStore(100)
	p := newProxy(ca, st)
	ps := httptest.NewServer(p)
	defer ps.Close()

	// This client trusts ONLY the real server's cert, like an app that ignores user CAs.
	pool := x509.NewCertPool()
	pool.AddCert(up.Certificate())
	purl, _ := url.Parse(ps.URL)
	client := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{
		Proxy:             http.ProxyURL(purl),
		TLSClientConfig:   &tls.Config{RootCAs: pool},
		DisableKeepAlives: true,
	}}
	authority := up.Listener.Addr().String()

	if _, err := client.Get(up.URL); err == nil {
		t.Fatal("first request should fail: the client does not trust our CA")
	}
	waitPass(t, p, authority, true)

	resp, err := client.Get(up.URL)
	if err != nil {
		t.Fatalf("second request should pass straight through: %v", err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if string(b) != "direct" {
		t.Fatalf("body = %q", b)
	}

	waitFlows(t, st, 2)
	st.mu.Lock()
	defer st.mu.Unlock()
	if len(st.flows) != 2 {
		t.Fatalf("want 2 flows, got %d", len(st.flows))
	}
	if f := st.flows[0]; f.Method != "CONNECT" || f.Error == "" || f.Tunnel {
		t.Errorf("first flow should be a failed handshake: %+v", f)
	}
	if f := st.flows[1]; !f.Tunnel || f.Error != "" || f.RespSize == 0 || f.ReqSize == 0 || !f.Done {
		t.Errorf("second flow should be a finished tunnel with byte counts: %+v", f)
	}
}

func TestPassthroughCanBeDisabled(t *testing.T) {
	SetPassthrough(false)
	defer SetPassthrough(true)

	up := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	defer up.Close()
	ca, _ := LoadOrCreateCA(t.TempDir())
	st := newStore(100)
	p := newProxy(ca, st)
	ps := httptest.NewServer(p)
	defer ps.Close()

	pool := x509.NewCertPool()
	pool.AddCert(up.Certificate())
	purl, _ := url.Parse(ps.URL)
	client := &http.Client{Timeout: 5 * time.Second, Transport: &http.Transport{
		Proxy: http.ProxyURL(purl), TLSClientConfig: &tls.Config{RootCAs: pool}, DisableKeepAlives: true,
	}}
	for i := 0; i < 2; i++ {
		if _, err := client.Get(up.URL); err == nil {
			t.Fatalf("request %d should fail with pass-through off", i)
		}
	}
	waitFlows(t, st, 2)
	if p.pass.has(up.Listener.Addr().String()) {
		t.Error("host must not be remembered while pass-through is off")
	}
}

// Captured bodies must never grow without limit: the OLDEST bodies are dropped first.
func TestBodyBudgetEvictsOldest(t *testing.T) {
	st := newStore(100)
	st.budget = 100
	for i := 0; i < 4; i++ {
		id := st.begin(&Flow{Method: "GET"})
		st.update(id, func(f *Flow) { f.RespBody = bytes.Repeat([]byte("x"), 60) })
	}
	st.mu.Lock()
	defer st.mu.Unlock()
	for i := 0; i < 3; i++ {
		if f := st.flows[i]; f.RespBody != nil || !f.BodyEvicted {
			t.Errorf("flow %d should have been evicted: %+v", i, f)
		}
	}
	if f := st.flows[3]; len(f.RespBody) != 60 || f.BodyEvicted {
		t.Errorf("newest flow must keep its body: %+v", f)
	}
	if st.bytes > st.budget {
		t.Errorf("store holds %d bytes, budget is %d", st.bytes, st.budget)
	}
}

// Many parallel requests over one HTTP/2 tunnel (what a browser does when loading a page).
func TestConcurrentRequestsOverOneTunnel(t *testing.T) {
	up := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, "echo:%s", r.URL.Query().Get("n"))
	}))
	up.EnableHTTP2 = true
	up.StartTLS()
	defer up.Close()

	ca, _ := LoadOrCreateCA(t.TempDir())
	st := newStore(1000)
	p := newProxy(ca, st)
	p.tr.TLSClientConfig = &tls.Config{InsecureSkipVerify: true}
	ps := httptest.NewServer(p)
	defer ps.Close()

	pool := x509.NewCertPool()
	pool.AddCert(ca.cert)
	purl, _ := url.Parse(ps.URL)
	client := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{
		Proxy: http.ProxyURL(purl), TLSClientConfig: &tls.Config{RootCAs: pool}, ForceAttemptHTTP2: true,
	}}

	const n = 60
	errs := make(chan error, n)
	for i := 0; i < n; i++ {
		go func(i int) {
			resp, err := client.Get(fmt.Sprintf("%s/?n=%d", up.URL, i))
			if err != nil {
				errs <- err
				return
			}
			b, err := io.ReadAll(resp.Body)
			resp.Body.Close()
			if err == nil && string(b) != fmt.Sprintf("echo:%d", i) {
				err = fmt.Errorf("request %d got %q", i, b)
			}
			errs <- err
		}(i)
	}
	for i := 0; i < n; i++ {
		if err := <-errs; err != nil {
			t.Fatal(err)
		}
	}
	waitFlows(t, st, n)
}
