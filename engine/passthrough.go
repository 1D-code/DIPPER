package engine

import (
	"io"
	"net"
	"sync"
	"sync/atomic"
	"time"
)

var passthroughOn atomic.Bool

func init() { passthroughOn.Store(true) }

// passSet remembers hosts whose clients rejected our certificate.
type passSet struct {
	mu sync.Mutex
	m  map[string]time.Time
}

const passTTL = time.Hour

func newPassSet() *passSet { return &passSet{m: map[string]time.Time{}} }

func (s *passSet) add(key string) {
	s.mu.Lock()
	s.m[key] = time.Now().Add(passTTL)
	s.mu.Unlock()
}

func (s *passSet) has(key string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	exp, ok := s.m[key]
	if !ok {
		return false
	}
	if time.Now().After(exp) {
		delete(s.m, key)
		return false
	}
	return true
}

// tunnel blindly pipes bytes between the app and the real server (no inspection).
func (p *Proxy) tunnel(client net.Conn, authority string) {
	start := time.Now()
	id := p.flows.begin(&Flow{
		StartedAt: start.UnixMilli(),
		Method:    "CONNECT",
		Scheme:    "https",
		Host:      displayHost(authority, "https"),
		Tunnel:    true,
	})

	up, err := net.DialTimeout("tcp", authority, 15*time.Second)
	if err != nil {
		client.Write([]byte("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"))
		p.flows.update(id, func(f *Flow) {
			f.Error = "pass-through failed: " + err.Error()
			f.Done = true
			f.DurationMs = ms(start)
		})
		return
	}
	p.track(up)
	defer p.untrack(up)
	defer up.Close()

	if _, err := client.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n")); err != nil {
		p.flows.update(id, func(f *Flow) { f.Done = true; f.DurationMs = ms(start) })
		return
	}

	var toServer, toClient atomic.Int64
	done := make(chan struct{}, 2)
	pipe := func(dst, src net.Conn, n *atomic.Int64) {
		c, _ := io.Copy(dst, src)
		n.Store(c)
		if cw, ok := dst.(interface{ CloseWrite() error }); ok {
			cw.CloseWrite()
		}
		done <- struct{}{}
	}
	go pipe(up, client, &toServer)
	go pipe(client, up, &toClient)

	<-done // one direction finished; give the other a little while, then close both
	t := time.AfterFunc(30*time.Second, func() { client.Close(); up.Close() })
	<-done
	t.Stop()

	p.flows.update(id, func(f *Flow) {
		f.Done = true
		f.DurationMs = ms(start)
		f.ReqSize = toServer.Load()
		f.RespSize = toClient.Load()
	})
}
