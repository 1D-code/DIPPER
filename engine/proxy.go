package engine

import (
	"crypto/tls"
	"io"
	"log"
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

var hopHeaders = []string{
	"Connection", "Proxy-Connection", "Keep-Alive", "Proxy-Authenticate",
	"Proxy-Authorization", "Te", "Trailer", "Upgrade",
}

func stripHop(h http.Header) {
	for _, k := range hopHeaders {
		h.Del(k)
	}
}

// capture keeps the first `max` bytes that flow through it and counts the total.
type capture struct {
	mu  sync.Mutex
	buf []byte
	n   int64
	max int
}

func (c *capture) Write(p []byte) (int, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	l := len(p)
	c.n += int64(l)
	if room := c.max - len(c.buf); room > 0 {
		if len(p) > room {
			p = p[:room]
		}
		c.buf = append(c.buf, p...)
	}
	return l, nil
}

func (c *capture) fill(body *[]byte, size *int64, trunc *bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	*body = append([]byte(nil), c.buf...)
	*size = c.n
	*trunc = c.n > int64(len(c.buf))
}

type teeBody struct {
	io.Reader
	io.Closer
}

func tee(rc io.ReadCloser, c *capture) io.ReadCloser {
	return teeBody{io.TeeReader(rc, c), rc}
}

func displayHost(h, scheme string) string {
	def := ":80"
	if scheme == "https" {
		def = ":443"
	}
	return strings.TrimSuffix(h, def)
}

func ms(start time.Time) int64 { return time.Since(start).Milliseconds() }

type Proxy struct {
	ca    *CA
	tr    *http.Transport
	flows *store
	pass  *passSet // hosts whose clients rejected our certificate

	cmu   sync.Mutex
	conns map[net.Conn]struct{} // hijacked tunnels, closed on Stop
}

func newProxy(ca *CA, flows *store) *Proxy {
	return &Proxy{
		ca:    ca,
		flows: flows,
		pass:  newPassSet(),
		conns: map[net.Conn]struct{}{},
		tr: &http.Transport{
			Proxy: nil, // never chain through env proxies (avoids loops)
			DialContext: (&net.Dialer{
				Timeout:   15 * time.Second,
				KeepAlive: 30 * time.Second,
			}).DialContext,
			// Remember TLS sessions so reconnecting to a site skips the expensive full handshake.
			TLSClientConfig:       &tls.Config{ClientSessionCache: tls.NewLRUClientSessionCache(512)},
			DisableCompression:    true,
			ForceAttemptHTTP2:     true,
			MaxIdleConns:          200,
			MaxIdleConnsPerHost:   16,
			IdleConnTimeout:       90 * time.Second,
			TLSHandshakeTimeout:   15 * time.Second,
			ExpectContinueTimeout: time.Second,
		},
	}
}

func (p *Proxy) track(c net.Conn) {
	p.cmu.Lock()
	p.conns[c] = struct{}{}
	p.cmu.Unlock()
}

func (p *Proxy) untrack(c net.Conn) {
	p.cmu.Lock()
	delete(p.conns, c)
	p.cmu.Unlock()
}

func (p *Proxy) closeAll() {
	p.cmu.Lock()
	for c := range p.conns {
		c.Close()
	}
	p.cmu.Unlock()
	p.tr.CloseIdleConnections()
}

func (p *Proxy) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodConnect {
		p.handleConnect(w, r)
		return
	}
	p.handlePlain(w, r)
}

// forward sends req upstream and records a Flow. On success the caller must
// write resp to the client, then call finish(err) with any write error.
func (p *Proxy) forward(req *http.Request, scheme string) (*http.Response, func(error), error) {
	start := time.Now()
	req.URL.Scheme = scheme
	req.RequestURI = ""

	id := p.flows.begin(&Flow{
		StartedAt:  start.UnixMilli(),
		Method:     req.Method,
		Scheme:     scheme,
		Host:       displayHost(req.URL.Host, scheme),
		Path:       req.URL.RequestURI(),
		ReqHeaders: req.Header.Clone(), // as the client sent them
	})

	reqCap := &capture{max: bodyLimit}
	if req.Body != nil && req.Body != http.NoBody {
		req.Body = tee(req.Body, reqCap)
	}
	stripHop(req.Header)

	resp, err := p.tr.RoundTrip(req)
	if err != nil {
		p.flows.update(id, func(f *Flow) {
			f.Error = err.Error()
			f.Done = true
			f.DurationMs = ms(start)
			reqCap.fill(&f.ReqBody, &f.ReqSize, &f.ReqTruncated)
		})
		return nil, nil, err
	}
	p.flows.update(id, func(f *Flow) {
		f.Status = resp.StatusCode
		f.RespHeaders = resp.Header.Clone()
		reqCap.fill(&f.ReqBody, &f.ReqSize, &f.ReqTruncated)
	})
	stripHop(resp.Header)
	resp.Header.Del("Alt-Svc") // HTTP/3 (QUIC) would bypass the proxy

	respCap := &capture{max: bodyLimit}
	resp.Body = tee(resp.Body, respCap)
	finish := func(werr error) {
		p.flows.update(id, func(f *Flow) {
			if werr != nil {
				f.Error = "transfer interrupted: " + werr.Error()
			}
			f.Done = true
			f.DurationMs = ms(start)
			reqCap.fill(&f.ReqBody, &f.ReqSize, &f.ReqTruncated)
			respCap.fill(&f.RespBody, &f.RespSize, &f.RespTruncated)
		})
	}
	return resp, finish, nil
}

// Plain http:// requests sent to the proxy with an absolute URL.
func (p *Proxy) handlePlain(w http.ResponseWriter, r *http.Request) {
	if r.URL.Host == "" {
		http.Error(w, "this is a proxy; configure it as your HTTP proxy", http.StatusBadRequest)
		return
	}
	resp, finish, err := p.forward(r, "http")
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	writeResponse(w, resp, finish)
}

// HTTPS: CONNECT host:port -> hijack -> TLS-terminate with a minted cert.
func (p *Proxy) handleConnect(w http.ResponseWriter, r *http.Request) {
	authority := r.Host
	host, _, err := net.SplitHostPort(authority)
	if err != nil {
		host = authority
		authority = net.JoinHostPort(host, "443")
	}

	hj, ok := w.(http.Hijacker)
	if !ok {
		http.Error(w, "hijack unsupported", http.StatusInternalServerError)
		return
	}
	conn, _, err := hj.Hijack()
	if err != nil {
		return
	}
	p.track(conn)
	defer p.untrack(conn)
	defer conn.Close()

	// This host's app already rejected our certificate once: let it through untouched.
	if passthroughOn.Load() && p.pass.has(authority) {
		p.tunnel(conn, authority)
		return
	}
	conn.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n"))

	tc := tls.Server(conn, &tls.Config{
		NextProtos: []string{"h2", "http/1.1"}, // browsers get HTTP/2 like they would without us
		GetCertificate: func(h *tls.ClientHelloInfo) (*tls.Certificate, error) {
			name := h.ServerName // SNI
			if name == "" {
				name = host
			}
			return p.ca.CertFor(name)
		},
	})
	if err := tc.Handshake(); err != nil {
		// Usually: CA not trusted by this app, or the app pins certificates.
		msg := "TLS handshake failed (CA not trusted or cert pinning): " + err.Error() + handshakeHint(err)
		if passthroughOn.Load() && !strings.Contains(err.Error(), "closed network connection") {
			p.pass.add(authority)
			msg += " | Dipper will let this host through uninspected from now on."
		}
		p.flows.begin(&Flow{
			StartedAt: time.Now().UnixMilli(),
			Method:    "CONNECT",
			Scheme:    "https",
			Host:      displayHost(authority, "https"),
			Done:      true,
			Error:     msg,
		})
		return
	}
	p.serveTunnel(tc, authority)
	tc.Close() // sends TLS close_notify first; the deferred conn.Close() alone would hang up rudely
}

// handshakeHint turns the most common handshake failures into a plain-language tip.
func handshakeHint(err error) string {
	m := err.Error()
	switch {
	case strings.Contains(m, "unknown certificate authority"):
		return " | Tip: this device/app does not trust the Dipper CA. Re-export and install the CA from this install of Dipper."
	case strings.Contains(m, "bad certificate"), strings.Contains(m, "certificate unknown"):
		return " | Tip: the app rejected Dipper's certificate (likely certificate pinning)."
	case strings.Contains(m, "EOF"), strings.Contains(m, "reset by peer"):
		return " | Tip: the app closed the connection during the handshake (usually it does not trust the CA)."
	}
	return ""
}

// ---------------------------------------------------------------------------
// Serving the decrypted connection. Go's own HTTP server does the framing, so
// HTTP/2, chunked streaming and keep-alive all behave exactly like a real server.
// ---------------------------------------------------------------------------

// oneShot is a listener that hands out a single, already-accepted connection.
type oneShot struct {
	conn net.Conn
	used atomic.Bool
	done chan struct{}
}

func (l *oneShot) Accept() (net.Conn, error) {
	if l.used.CompareAndSwap(false, true) {
		return l.conn, nil
	}
	<-l.done // block until the connection is finished, then let Serve return
	return nil, net.ErrClosed
}
func (l *oneShot) Close() error   { return nil }
func (l *oneShot) Addr() net.Addr { return l.conn.LocalAddr() }

func (p *Proxy) serveTunnel(tc *tls.Conn, authority string) {
	done := make(chan struct{})
	var once sync.Once
	srv := &http.Server{
		Handler:           p.tunnelHandler(authority),
		ReadHeaderTimeout: 30 * time.Second,
		IdleTimeout:       2 * time.Minute,
		ErrorLog:          log.New(io.Discard, "", 0),
		ConnState: func(_ net.Conn, st http.ConnState) {
			if st == http.StateClosed || st == http.StateHijacked {
				once.Do(func() { close(done) })
			}
		},
	}
	srv.Serve(&oneShot{conn: tc, done: done})
}

func (p *Proxy) tunnelHandler(authority string) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.URL.Host = authority
		resp, finish, err := p.forward(r, "https")
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadGateway)
			return
		}
		writeResponse(w, resp, finish)
	})
}

// writeResponse streams resp to the client and records the result.
func writeResponse(w http.ResponseWriter, resp *http.Response, finish func(error)) {
	defer resp.Body.Close()
	h := w.Header()
	for k, vs := range resp.Header {
		for _, v := range vs {
			h.Add(k, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	finish(copyFlush(w, resp.Body))
}

// copyFlush copies and flushes after every chunk, so streamed replies reach the app immediately.
func copyFlush(w http.ResponseWriter, src io.Reader) error {
	fl, _ := w.(http.Flusher)
	buf := make([]byte, 32<<10)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			if _, werr := w.Write(buf[:n]); werr != nil {
				return werr
			}
			if fl != nil {
				fl.Flush()
			}
		}
		if err == io.EOF {
			return nil
		}
		if err != nil {
			return err
		}
	}
}
