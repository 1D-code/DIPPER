// Package engine is the gomobile-friendly surface of the proxy.
// Only plain types cross the boundary: string, []byte, bool, ints, error.
package engine

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"net"
	"net/http"
	"sync"
)

const Version = "0.4.0"

var (
	mu    sync.Mutex
	srv   *http.Server
	px    *Proxy
	theCA *CA
	flows = newStore(5000)
)

// InitCA loads or creates the root CA in caDir without starting the proxy.
// Call it first if the UI needs to show the CA install screen.
func InitCA(caDir string) error {
	mu.Lock()
	defer mu.Unlock()
	return initCALocked(caDir)
}

func initCALocked(caDir string) error {
	if theCA != nil {
		return nil
	}
	c, err := LoadOrCreateCA(caDir)
	if err != nil {
		return err
	}
	theCA = c
	return nil
}

// Start begins listening on addr (e.g. "127.0.0.1:8080").
func Start(addr string, caDir string) error {
	mu.Lock()
	defer mu.Unlock()
	if srv != nil {
		return errors.New("proxy already running")
	}
	if err := initCALocked(caDir); err != nil {
		return err
	}
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	p := newProxy(theCA, flows)
	s := &http.Server{Handler: p}
	go s.Serve(ln)
	srv, px = s, p
	return nil
}

// Stop shuts the listener and all open tunnels. Captured flows are kept.
func Stop() error {
	mu.Lock()
	defer mu.Unlock()
	if srv == nil {
		return nil
	}
	err := srv.Close()
	px.closeAll()
	srv, px = nil, nil
	return err
}

func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return srv != nil
}

// CACertPEM / CACertDER return the root cert to install on the device (nil before InitCA/Start).
func CACertPEM() []byte {
	mu.Lock()
	defer mu.Unlock()
	if theCA == nil {
		return nil
	}
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: theCA.cert.Raw})
}

func CACertDER() []byte {
	mu.Lock()
	defer mu.Unlock()
	if theCA == nil {
		return nil
	}
	return append([]byte(nil), theCA.cert.Raw...)
}

// CAFingerprint is the SHA-256 of the CA cert, so users can verify what they installed.
func CAFingerprint() string {
	mu.Lock()
	defer mu.Unlock()
	if theCA == nil {
		return ""
	}
	sum := sha256.Sum256(theCA.cert.Raw)
	return hex.EncodeToString(sum[:])
}

// ChangesJSON returns {"seq":N,"flows":[...summaries...]} for every flow added
// or updated after sinceSeq. Pass back the returned seq on the next poll.
func ChangesJSON(sinceSeq int64, limit int) string {
	list, next := flows.changes(sinceSeq, limit)
	b, _ := json.Marshal(struct {
		Seq   int64     `json:"seq"`
		Flows []summary `json:"flows"`
	}{next, list})
	return string(b)
}

// GetFlowJSON returns the full flow (headers + base64 bodies), or "" if unknown.
func GetFlowJSON(id int64) string { return flows.flowJSON(id) }

// ClearFlows drops all captured history.
func ClearFlows() { flows.clear() }

// SetListener registers an optional change callback (may be nil).
func SetListener(l Listener) { flows.setListener(l) }

// RepeaterDraft turns a captured flow into an editable raw request (one string).
// Returns JSON {"raw":"...","warning":"..."} or "" if the flow can't be repeated.
func RepeaterDraft(flowID int64) string {
	d, ok := flows.draft(flowID)
	if !ok {
		return ""
	}
	b, _ := json.Marshal(d)
	return string(b)
}

// RepeaterSend sends an (edited) raw request straight to the website, not through
// the proxy, and returns JSON: {"error","status","duration_ms","size","note","raw"}.
// Blocks up to 30 seconds, so call it from a background thread.
func RepeaterSend(raw string) string {
	b, _ := json.Marshal(repeat(raw))
	return string(b)
}

// SetPassthrough controls what happens when an app refuses Dipper's certificate.
// On (default): the next connection to that host is passed straight through, so the
// app keeps working (just not inspected) instead of being broken by the proxy.
func SetPassthrough(on bool) { passthroughOn.Store(on) }
