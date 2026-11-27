// Package notify sends remote push notifications (plan.md Phase 14):
//
//	ntfy     works for self-hosters with no Firebase (UnifiedPush-compatible Android apps)
//	webhook  generic JSON POST (bridge to Telegram / Discord / Home Assistant)
//	fcm      Android app push via Firebase Cloud Messaging (default hosted instance)
//	webpush  browser push for the cloud website (VAPID)
package notify

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	"strings"
	"time"

	"github.com/OWNER/petfeeder/backend/internal/store"
)

type Message struct {
	DeviceID string `json:"device_id"`
	Title    string `json:"title"`
	Body     string `json:"body"`
	Priority string `json:"priority"` // low | default | high
}

type Notifier struct {
	store   *store.Store
	ntfyURL string
	client  *http.Client
}

func New(s *store.Store, ntfyURL string) *Notifier {
	return &Notifier{store: s, ntfyURL: strings.TrimRight(ntfyURL, "/"), client: &http.Client{Timeout: 10 * time.Second}}
}

// ForEvent maps a device event to a notification (nil = don't notify).
func ForEvent(deviceID, typ string, data map[string]any) *Message {
	m := &Message{DeviceID: deviceID, Title: "Pet feeder", Priority: "default"}
	switch typ {
	case "low_food":
		m.Body = fmt.Sprintf("Food is running low (%v%%)", data["hopper_pct"])
	case "feed_fault":
		m.Body, m.Priority = fmt.Sprintf("Feeding failed: %v", data["reason"]), "high"
	case "feed_missed", "feed_interrupted":
		m.Body, m.Priority = "A scheduled meal was not dispensed", "high"
	case "battery_low":
		m.Body = "Feeder battery is low"
	case "device_offline":
		m.Body = "Feeder has been offline for 10 minutes"
	case "ota_done":
		m.Body, m.Priority = "Firmware updated", "low"
	default:
		return nil
	}
	return m
}

// Send delivers to every push target the user registered. Errors are logged, not returned:
// a broken target must not affect the device link.
func (n *Notifier) Send(ctx context.Context, userID int64, m Message) {
	targets, err := n.store.PushTargets(ctx, userID)
	if err != nil {
		slog.Error("push targets", "err", err)
		return
	}
	for _, t := range targets {
		var err error
		switch t.Kind {
		case "ntfy":
			err = n.ntfy(ctx, t.Value, m)
		case "webhook":
			err = n.webhook(ctx, t.Value, m)
		case "fcm":
			err = fmt.Errorf("fcm: TODO(Phase 14) send via FCM HTTP v1 with FCM_CREDENTIALS_FILE")
		case "webpush":
			err = fmt.Errorf("webpush: TODO(Phase 14) VAPID web push")
		}
		if err != nil {
			slog.Warn("push failed", "kind", t.Kind, "err", err)
		}
	}
}

// ntfy: value is a topic name (on NTFY_URL) or a full https URL to a topic.
func (n *Notifier) ntfy(ctx context.Context, topic string, m Message) error {
	url := topic
	if !strings.HasPrefix(topic, "http") {
		url = n.ntfyURL + "/" + topic
	}
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, url, strings.NewReader(m.Body))
	req.Header.Set("Title", m.Title)
	req.Header.Set("Priority", m.Priority)
	req.Header.Set("Tags", "paw_prints")
	return n.do(req)
}

func (n *Notifier) webhook(ctx context.Context, url string, m Message) error {
	body, _ := json.Marshal(m)
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	return n.do(req)
}

func (n *Notifier) do(req *http.Request) error {
	res, err := n.client.Do(req)
	if err != nil {
		return err
	}
	res.Body.Close()
	if res.StatusCode >= 300 {
		return fmt.Errorf("HTTP %d", res.StatusCode)
	}
	return nil
}
