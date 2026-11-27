package notify

// Web Push (VAPID, RFC 8030/8291) for the cloud website. The push target value is the browser's
// PushSubscription JSON ({"endpoint":..., "keys":{"p256dh":..., "auth":...}}).

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"

	webpush "github.com/SherClockHolmes/webpush-go"
)

type webPushSender struct {
	public, private, subject string
	client                   *http.Client
}

// GenerateVAPID returns a new key pair for VAPID_PUBLIC_KEY / VAPID_PRIVATE_KEY (`server -gen-vapid`).
func GenerateVAPID() (private, public string, err error) { return webpush.GenerateVAPIDKeys() }

func (w *webPushSender) send(ctx context.Context, subscription string, m Message) error {
	var sub webpush.Subscription
	if err := json.Unmarshal([]byte(subscription), &sub); err != nil || sub.Endpoint == "" {
		return errGone // unusable subscription: drop it
	}
	payload, _ := json.Marshal(m) // the service worker shows title/body
	urgency := webpush.UrgencyNormal
	if m.Priority == "high" {
		urgency = webpush.UrgencyHigh
	}
	res, err := webpush.SendNotificationWithContext(ctx, payload, &sub, &webpush.Options{
		HTTPClient:      w.client,
		Subscriber:      w.subject,
		VAPIDPublicKey:  w.public,
		VAPIDPrivateKey: w.private,
		TTL:             3600,
		Urgency:         urgency,
	})
	if err != nil {
		return err
	}
	defer res.Body.Close()
	switch {
	case res.StatusCode == http.StatusNotFound || res.StatusCode == http.StatusGone:
		return errGone // subscription expired / user revoked permission
	case res.StatusCode >= 300:
		return fmt.Errorf("webpush: HTTP %d", res.StatusCode)
	}
	return nil
}
