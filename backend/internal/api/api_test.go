package api_test

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/OWNER/petfeeder/backend/internal/api"
	"github.com/OWNER/petfeeder/backend/internal/config"
	"github.com/OWNER/petfeeder/backend/internal/hub"
	"github.com/OWNER/petfeeder/backend/internal/notify"
	"github.com/OWNER/petfeeder/backend/internal/store"
)

func newServer(t *testing.T) *httptest.Server {
	t.Helper()
	cfg := config.Config{PublicURL: "http://test", DataDir: t.TempDir(), SignupEnabled: true, RetentionDays: 90}
	st, err := store.Open(cfg.DataDir)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	srv := api.New(cfg, st, hub.New(), notify.New(st, notify.Options{NtfyURL: "http://127.0.0.1:1"}), nil)
	ts := httptest.NewServer(srv.Routes())
	t.Cleanup(ts.Close)
	return ts
}

func post(t *testing.T, c *http.Client, url string, body any, out any) int {
	t.Helper()
	b, _ := json.Marshal(body)
	res, err := c.Post(url, "application/json", bytes.NewReader(b))
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if out != nil {
		json.NewDecoder(res.Body).Decode(out)
	}
	return res.StatusCode
}

// Full flow: sign up → pairing code → device claims it → device WS → status visible → command relayed.
func TestPairAndRelay(t *testing.T) {
	ts := newServer(t)
	jar, _ := cookiejar.New(nil)
	user := &http.Client{Jar: jar}

	if code := post(t, user, ts.URL+"/api/v1/auth/signup", map[string]string{"email": "a@b.co", "password": "hunter2hunter2"}, nil); code != 200 {
		t.Fatalf("signup: %d", code)
	}
	var claim struct{ Code string }
	post(t, user, ts.URL+"/api/v1/claims", nil, &claim)
	if len(claim.Code) != 6 {
		t.Fatalf("claim code %q", claim.Code)
	}

	var tok struct {
		DeviceToken string `json:"device_token"`
	}
	if code := post(t, http.DefaultClient, ts.URL+"/v1/devices/claim",
		map[string]string{"code": claim.Code, "device_id": "pf-test", "fw": "1.0.0"}, &tok); code != 200 || tok.DeviceToken == "" {
		t.Fatalf("device claim: %d", code)
	}
	// A code works only once.
	if code := post(t, http.DefaultClient, ts.URL+"/v1/devices/claim",
		map[string]string{"code": claim.Code, "device_id": "pf-other"}, nil); code != 404 {
		t.Fatalf("reused code should fail, got %d", code)
	}

	// Simulated feeder
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/v1/device/ws"
	dev, _, err := websocket.Dial(ctx, wsURL, &websocket.DialOptions{
		HTTPHeader: http.Header{"Authorization": {"Bearer " + tok.DeviceToken}},
	})
	if err != nil {
		t.Fatal(err)
	}
	defer dev.CloseNow()
	dev.Write(ctx, websocket.MessageText, []byte(`{"t":"status","d":{"bowl_g":12.5,"hopper_pct":60,"feeder":"idle"}}`))

	// Backlog upload: the server stores the batch and acks the cursor.
	dev.Write(ctx, websocket.MessageText, []byte(`{"t":"logs","d":{"cursor":1795050600,"records":[`+
		`{"ts":1795050000,"bowl_g":0,"hopper_mm":100,"vbat_mv":4100,"type":"sample","unsynced":false,"eco":false},`+
		`{"ts":1795050600,"bowl_g":24,"hopper_mm":102,"vbat_mv":4100,"type":"sample","unsynced":false,"eco":false}]}}`))
	_, ackData, err := dev.Read(ctx)
	if err != nil || !strings.Contains(string(ackData), `"logs_ack"`) || !strings.Contains(string(ackData), "1795050600") {
		t.Fatalf("logs_ack: %s %v", ackData, err)
	}

	// Feeder answers every command with an ack.
	go func() {
		for {
			_, data, err := dev.Read(ctx)
			if err != nil {
				return
			}
			var f struct {
				T string         `json:"t"`
				D map[string]any `json:"d"`
			}
			json.Unmarshal(data, &f)
			if f.T == "cmd" {
				ack, _ := json.Marshal(map[string]any{"t": "ack", "d": map[string]any{"id": f.D["id"], "ok": true}})
				dev.Write(ctx, websocket.MessageText, ack)
			}
		}
	}()

	// Status shows up for the owner (poll briefly: the frame is processed asynchronously).
	var status map[string]any
	for i := 0; i < 50; i++ {
		res, _ := user.Get(ts.URL + "/api/v1/devices/pf-test/status")
		json.NewDecoder(res.Body).Decode(&status)
		res.Body.Close()
		if res.StatusCode == 200 {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	if status["bowl_g"] != 12.5 || status["online"] != true {
		t.Fatalf("status = %v", status)
	}

	var ack map[string]any
	if code := post(t, user, ts.URL+"/api/v1/devices/pf-test/commands", map[string]any{"cmd": "feed", "args": map[string]any{"grams": 20}}, &ack); code != 200 || ack["ok"] != true {
		t.Fatalf("command: %d %v", code, ack)
	}
	var tel []map[string]any
	res, _ := user.Get(ts.URL + "/api/v1/devices/pf-test/telemetry?from=1795000000&to=1795100000")
	json.NewDecoder(res.Body).Decode(&tel)
	res.Body.Close()
	if len(tel) != 2 || tel[1]["bowl_g"] != 24.0 {
		t.Fatalf("telemetry = %v", tel)
	}

	// Local-only commands are refused remotely.
	if code := post(t, user, ts.URL+"/api/v1/devices/pf-test/commands", map[string]any{"cmd": "factory_reset"}, nil); code != 403 {
		t.Fatalf("factory_reset should be forbidden remotely, got %d", code)
	}
	// Another user can't see the device.
	other := &http.Client{}
	if res, _ := other.Get(ts.URL + "/api/v1/devices/pf-test/status"); res.StatusCode != 401 {
		t.Fatalf("anonymous access: %d", res.StatusCode)
	}
}

func TestSignupValidation(t *testing.T) {
	ts := newServer(t)
	if code := post(t, http.DefaultClient, ts.URL+"/api/v1/auth/signup", map[string]string{"email": "nope", "password": "short"}, nil); code != 400 {
		t.Fatalf("want 400, got %d", code)
	}
}
