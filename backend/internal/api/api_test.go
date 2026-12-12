package api_test

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/nardaiv/SmartFeed/backend/internal/api"
	"github.com/nardaiv/SmartFeed/backend/internal/auth"
	"github.com/nardaiv/SmartFeed/backend/internal/config"
	"github.com/nardaiv/SmartFeed/backend/internal/hub"
	"github.com/nardaiv/SmartFeed/backend/internal/notify"
	"github.com/nardaiv/SmartFeed/backend/internal/store"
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

// ---------------------------------------------------------------- Google sign-in

type fakeGoogle struct {
	ids map[string]auth.GoogleIdentity
}

func (f fakeGoogle) Verify(_ context.Context, tok string) (auth.GoogleIdentity, error) {
	if id, ok := f.ids[tok]; ok {
		return id, nil
	}
	return auth.GoogleIdentity{}, errors.New("bad token")
}

func newGoogleServer(t *testing.T, signup bool, v auth.GoogleVerifier) *httptest.Server {
	t.Helper()
	cfg := config.Config{PublicURL: "http://test", DataDir: t.TempDir(), SignupEnabled: signup, RetentionDays: 90, GoogleClientID: "web-id"}
	st, err := store.Open(cfg.DataDir)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { st.Close() })
	srv := api.New(cfg, st, hub.New(), notify.New(st, notify.Options{NtfyURL: "http://127.0.0.1:1"}), nil)
	if v != nil {
		srv.SetGoogleVerifier(v)
	}
	ts := httptest.NewServer(srv.Routes())
	t.Cleanup(ts.Close)
	return ts
}

func googleLogin(t *testing.T, c *http.Client, ts *httptest.Server, tok string) (int, string) {
	t.Helper()
	var out struct{ Token string }
	return post(t, c, ts.URL+"/api/v1/auth/google", map[string]string{"id_token": tok}, &out), out.Token
}

func uidOf(t *testing.T, ts *httptest.Server, token string) int64 {
	t.Helper()
	req, _ := http.NewRequest("GET", ts.URL+"/api/v1/me", nil)
	req.Header.Set("Authorization", "Bearer "+token)
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	var me struct{ ID int64 }
	json.NewDecoder(res.Body).Decode(&me)
	if res.StatusCode != 200 {
		t.Fatalf("me: %d", res.StatusCode)
	}
	return me.ID
}

func TestGoogleLoginCreatesAndReturns(t *testing.T) {
	ts := newGoogleServer(t, true, fakeGoogle{ids: map[string]auth.GoogleIdentity{
		"t1": {Sub: "g-1", Email: "new@example.com", EmailVerified: true},
		"t2": {Sub: "g-1", Email: "renamed@example.com", EmailVerified: true}, // same account, email changed
		"t3": {Sub: "g-2", Email: "x@example.com", EmailVerified: false},
	}})
	c := &http.Client{}
	code, tok1 := googleLogin(t, c, ts, "t1")
	if code != 200 || tok1 == "" {
		t.Fatalf("first login: %d", code)
	}
	code, tok2 := googleLogin(t, c, ts, "t2")
	if code != 200 || uidOf(t, ts, tok1) != uidOf(t, ts, tok2) {
		t.Fatalf("second login must land in the same account (code %d)", code)
	}
	if code, _ := googleLogin(t, c, ts, "t3"); code != 401 {
		t.Fatalf("unverified email: %d", code)
	}
	if code, _ := googleLogin(t, c, ts, "garbage"); code != 401 {
		t.Fatalf("bad token: %d", code)
	}
	// A Google-only account has no password: password login must not work, even with an empty one.
	for _, pw := range []string{"", "anything-at-all"} {
		if code := post(t, c, ts.URL+"/api/v1/auth/login", map[string]string{"email": "new@example.com", "password": pw}, nil); code != 401 {
			t.Fatalf("password login on a Google-only account: %d", code)
		}
	}
}

func TestGoogleLinksExistingPasswordAccount(t *testing.T) {
	ts := newGoogleServer(t, true, fakeGoogle{ids: map[string]auth.GoogleIdentity{
		"t": {Sub: "g-9", Email: "Owner@Example.com", EmailVerified: true},
		"u": {Sub: "g-10", Email: "owner@example.com", EmailVerified: true}, // a different Google account, same email
	}})
	c := &http.Client{}
	var pw struct{ Token string }
	if code := post(t, c, ts.URL+"/api/v1/auth/signup", map[string]string{"email": "owner@example.com", "password": "hunter2hunter2"}, &pw); code != 200 {
		t.Fatalf("signup: %d", code)
	}
	code, tok := googleLogin(t, c, ts, "t")
	if code != 200 || uidOf(t, ts, tok) != uidOf(t, ts, pw.Token) {
		t.Fatalf("Google login should link to the password account (code %d)", code)
	}
	if code := post(t, c, ts.URL+"/api/v1/auth/login", map[string]string{"email": "owner@example.com", "password": "hunter2hunter2"}, nil); code != 200 {
		t.Fatalf("password login should still work after linking: %d", code)
	}
	if code, _ := googleLogin(t, c, ts, "u"); code != 409 {
		t.Fatalf("second Google account on a linked email: %d, want 409", code)
	}
}

func TestGoogleRespectsClosedSignupAndDisabledFeature(t *testing.T) {
	ids := fakeGoogle{ids: map[string]auth.GoogleIdentity{"t": {Sub: "g-1", Email: "a@example.com", EmailVerified: true}}}
	if code, _ := googleLogin(t, &http.Client{}, newGoogleServer(t, false, ids), "t"); code != 403 {
		t.Fatalf("closed sign-ups: %d, want 403", code)
	}
	// No verifier configured (cfg without a client ID).
	ts := newServer(t)
	if code, _ := googleLogin(t, &http.Client{}, ts, "t"); code != 404 {
		t.Fatalf("feature off: %d, want 404", code)
	}
}

func TestPublicConfigShowsClientIDOnlyWhenEnabled(t *testing.T) {
	get := func(ts *httptest.Server) (id string) {
		res, err := http.Get(ts.URL + "/api/v1/config")
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		var cfg struct {
			GoogleClientID string `json:"googleClientId"`
		}
		json.NewDecoder(res.Body).Decode(&cfg)
		return cfg.GoogleClientID
	}
	if got := get(newGoogleServer(t, true, fakeGoogle{})); got != "web-id" {
		t.Fatalf("enabled: %q", got)
	}
	if got := get(newServer(t)); got != "" {
		t.Fatalf("disabled: %q", got)
	}
}
