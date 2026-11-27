// Package hub keeps one WebSocket per online device, relays commands down (waiting for the ack),
// and fans device frames out to the owner's browser/app subscribers.
package hub

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

// Frame is the shared envelope from docs/protocol.md §3.
type Frame struct {
	T string          `json:"t"`
	D json.RawMessage `json:"d"`
}

var ErrOffline = errors.New("device offline")

type deviceConn struct {
	conn    *websocket.Conn
	ownerID int64
	mu      sync.Mutex
	pending map[string]chan json.RawMessage
}

type Hub struct {
	mu      sync.RWMutex
	devices map[string]*deviceConn
	subs    map[int64]map[chan []byte]struct{} // userID -> subscriber channels
	seq     atomic.Uint64
}

func New() *Hub {
	return &Hub{devices: map[string]*deviceConn{}, subs: map[int64]map[chan []byte]struct{}{}}
}

// Attach registers a device connection; returns a detach func.
func (h *Hub) Attach(deviceID string, ownerID int64, c *websocket.Conn) func() {
	dc := &deviceConn{conn: c, ownerID: ownerID, pending: map[string]chan json.RawMessage{}}
	h.mu.Lock()
	if old, ok := h.devices[deviceID]; ok {
		old.conn.Close(websocket.StatusPolicyViolation, "replaced by a new connection")
	}
	h.devices[deviceID] = dc
	h.mu.Unlock()
	return func() {
		h.mu.Lock()
		if h.devices[deviceID] == dc {
			delete(h.devices, deviceID)
		}
		h.mu.Unlock()
	}
}

func (h *Hub) Online(deviceID string) bool {
	h.mu.RLock()
	defer h.mu.RUnlock()
	_, ok := h.devices[deviceID]
	return ok
}

// Command sends {"t":"cmd","d":cmd} and waits for the matching {"t":"ack"} (by id).
func (h *Hub) Command(ctx context.Context, deviceID string, cmd map[string]any) (json.RawMessage, error) {
	h.mu.RLock()
	dc, ok := h.devices[deviceID]
	h.mu.RUnlock()
	if !ok {
		return nil, ErrOffline
	}
	id := fmt.Sprintf("s-%d", h.seq.Add(1))
	cmd["id"] = id
	payload, _ := json.Marshal(cmd)
	frame, _ := json.Marshal(Frame{T: "cmd", D: payload})

	ch := make(chan json.RawMessage, 1)
	dc.mu.Lock()
	dc.pending[id] = ch
	dc.mu.Unlock()
	defer func() {
		dc.mu.Lock()
		delete(dc.pending, id)
		dc.mu.Unlock()
	}()

	if err := dc.conn.Write(ctx, websocket.MessageText, frame); err != nil {
		return nil, err
	}
	select {
	case ack := <-ch:
		return ack, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

// ResolveAck delivers an ack frame from the device to the waiting Command call.
func (h *Hub) ResolveAck(deviceID string, ack json.RawMessage) {
	var a struct {
		ID string `json:"id"`
	}
	if json.Unmarshal(ack, &a) != nil {
		return
	}
	h.mu.RLock()
	dc, ok := h.devices[deviceID]
	h.mu.RUnlock()
	if !ok {
		return
	}
	dc.mu.Lock()
	ch := dc.pending[a.ID]
	dc.mu.Unlock()
	if ch != nil {
		ch <- ack
	}
}

// SendHeartbeat replies to device heartbeats with server time (devices sync their clock from it).
func (h *Hub) SendHeartbeat(ctx context.Context, c *websocket.Conn) error {
	d, _ := json.Marshal(map[string]int64{"ts": time.Now().Unix()})
	f, _ := json.Marshal(Frame{T: "hb", D: d})
	return c.Write(ctx, websocket.MessageText, f)
}

// ------------------------------------------------------------ subscribers

func (h *Hub) Subscribe(userID int64) (chan []byte, func()) {
	ch := make(chan []byte, 32)
	h.mu.Lock()
	if h.subs[userID] == nil {
		h.subs[userID] = map[chan []byte]struct{}{}
	}
	h.subs[userID][ch] = struct{}{}
	h.mu.Unlock()
	return ch, func() {
		h.mu.Lock()
		delete(h.subs[userID], ch)
		h.mu.Unlock()
	}
}

// Publish sends a device frame (tagged with the device id) to every subscriber of the owner.
func (h *Hub) Publish(ownerID int64, deviceID string, f Frame) {
	msg, _ := json.Marshal(map[string]any{"t": f.T, "d": f.D, "device": deviceID})
	h.mu.RLock()
	defer h.mu.RUnlock()
	for ch := range h.subs[ownerID] {
		select {
		case ch <- msg:
		default: // slow subscriber: drop rather than block the device
		}
	}
}
