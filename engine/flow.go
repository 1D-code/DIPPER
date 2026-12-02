package engine

import (
	"encoding/json"
	"net/http"
	"sort"
	"sync"
)

// bodyLimit caps how much of each body is kept in memory (Step 4+: spill to disk).
const bodyLimit = 1 << 20 // 1 MiB

// Flow is one request/response pair. Bodies are stored exactly as on the wire
// (still gzip/br-encoded if the server compressed them) and appear as base64 in JSON.
type Flow struct {
	ID         int64  `json:"id"`
	Seq        int64  `json:"seq"`        // bumped on every change; used for polling
	StartedAt  int64  `json:"started_at"` // unix ms
	DurationMs int64  `json:"duration_ms"`
	Method     string `json:"method"`
	Scheme     string `json:"scheme"`
	Host       string `json:"host"`
	Path       string `json:"path"`
	Status     int    `json:"status"`
	Done       bool   `json:"done"`
	Error      string `json:"error,omitempty"`
	// Tunnel: the app rejected our certificate earlier, so this connection was passed
	// straight through to the real server without being inspected.
	Tunnel bool `json:"tunnel,omitempty"`
	// BodyEvicted: bodies were dropped to keep memory bounded.
	BodyEvicted bool `json:"body_evicted,omitempty"`

	accounted int64 // body bytes currently counted against the store budget

	ReqHeaders   http.Header `json:"req_headers,omitempty"`
	ReqBody      []byte      `json:"req_body,omitempty"`
	ReqSize      int64       `json:"req_size"`
	ReqTruncated bool        `json:"req_truncated,omitempty"`

	RespHeaders   http.Header `json:"resp_headers,omitempty"`
	RespBody      []byte      `json:"resp_body,omitempty"`
	RespSize      int64       `json:"resp_size"`
	RespTruncated bool        `json:"resp_truncated,omitempty"`
}

// summary is the light version sent in list polling (no headers/bodies).
type summary struct {
	ID         int64  `json:"id"`
	Seq        int64  `json:"seq"`
	StartedAt  int64  `json:"started_at"`
	DurationMs int64  `json:"duration_ms"`
	Method     string `json:"method"`
	Scheme     string `json:"scheme"`
	Host       string `json:"host"`
	Path       string `json:"path"`
	Status     int    `json:"status"`
	RespSize   int64  `json:"resp_size"`
	Done       bool   `json:"done"`
	Error      string `json:"error,omitempty"`
	Tunnel     bool   `json:"tunnel,omitempty"`
	ReqSize    int64  `json:"req_size"`
}

func (f *Flow) summary() summary {
	return summary{f.ID, f.Seq, f.StartedAt, f.DurationMs, f.Method, f.Scheme,
		f.Host, f.Path, f.Status, f.RespSize, f.Done, f.Error, f.Tunnel, f.ReqSize}
}

// Listener is optional: Kotlin/Swift can implement it to be told when a flow
// changes, then call ChangesJSON/GetFlowJSON. Polling alone is enough.
type Listener interface {
	OnFlowChanged(id int64)
}

type store struct {
	mu       sync.Mutex
	flows    []*Flow // ascending by ID
	nextID   int64
	seq      int64
	max      int
	listener Listener

	// Memory guard: bodies of the OLDEST flows are dropped once the total passes
	// budget, so browsing heavy sites can never balloon the phone's memory.
	bytes  int64
	budget int64
}

const defaultBudget = 64 << 20 // 64 MiB of captured bodies

func newStore(max int) *store { return &store{max: max, budget: defaultBudget} }

func (s *store) setListener(l Listener) {
	s.mu.Lock()
	s.listener = l
	s.mu.Unlock()
}

func (s *store) begin(f *Flow) int64 {
	s.mu.Lock()
	s.nextID++
	f.ID = s.nextID
	s.seq++
	f.Seq = s.seq
	s.flows = append(s.flows, f)
	if len(s.flows) > s.max+256 { // trim in chunks, not on every insert
		cut := len(s.flows) - s.max
		for _, g := range s.flows[:cut] {
			s.bytes -= g.accounted
		}
		s.flows = append([]*Flow(nil), s.flows[cut:]...)
	}
	l := s.listener
	s.mu.Unlock()
	if l != nil {
		go l.OnFlowChanged(f.ID)
	}
	return f.ID
}

func (s *store) find(id int64) *Flow {
	i := sort.Search(len(s.flows), func(i int) bool { return s.flows[i].ID >= id })
	if i < len(s.flows) && s.flows[i].ID == id {
		return s.flows[i]
	}
	return nil
}

// update mutates a flow under the lock. No-op if it was cleared or trimmed.
func (s *store) update(id int64, fn func(*Flow)) {
	s.mu.Lock()
	f := s.find(id)
	if f == nil {
		s.mu.Unlock()
		return
	}
	fn(f)
	if sz := int64(len(f.ReqBody) + len(f.RespBody)); sz != f.accounted {
		s.bytes += sz - f.accounted
		f.accounted = sz
		s.evictLocked()
	}
	s.seq++
	f.Seq = s.seq
	l := s.listener
	s.mu.Unlock()
	if l != nil {
		go l.OnFlowChanged(id)
	}
}

// evictLocked drops bodies of the oldest flows until we are back under budget.
func (s *store) evictLocked() {
	for i := 0; i < len(s.flows) && s.bytes > s.budget; i++ {
		g := s.flows[i]
		if g.accounted == 0 {
			continue
		}
		s.bytes -= g.accounted
		g.accounted = 0
		g.ReqBody, g.RespBody = nil, nil
		g.BodyEvicted = true
	}
}

// changes returns summaries of flows whose Seq > since (oldest change first).
func (s *store) changes(since int64, limit int) ([]summary, int64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []summary{}
	for _, f := range s.flows {
		if f.Seq > since {
			out = append(out, f.summary())
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Seq < out[j].Seq })
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	next := since
	if len(out) > 0 {
		next = out[len(out)-1].Seq
	}
	return out, next
}

func (s *store) flowJSON(id int64) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	f := s.find(id)
	if f == nil {
		return ""
	}
	b, err := json.Marshal(f)
	if err != nil {
		return ""
	}
	return string(b)
}

func (s *store) clear() {
	s.mu.Lock()
	s.flows = nil
	s.bytes = 0
	s.mu.Unlock()
}
