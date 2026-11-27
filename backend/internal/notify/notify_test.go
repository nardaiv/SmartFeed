package notify

import (
	"context"
	"crypto"
	"crypto/ecdh"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/OWNER/petfeeder/backend/internal/store"
)

// fakeGoogle serves the OAuth token endpoint and FCM messages:send. Tokens "dead" get 404 (UNREGISTERED).
func fakeGoogle(t *testing.T, key *rsa.PrivateKey, tokenCalls, sendCalls *atomic.Int32) *httptest.Server {
	t.Helper()
	mux := http.NewServeMux()
	mux.HandleFunc("POST /token", func(w http.ResponseWriter, r *http.Request) {
		tokenCalls.Add(1)
		r.ParseForm()
		parts := strings.Split(r.Form.Get("assertion"), ".")
		if len(parts) != 3 {
			http.Error(w, "bad jwt", 400)
			return
		}
		sig, _ := base64.RawURLEncoding.DecodeString(parts[2])
		sum := sha256.Sum256([]byte(parts[0] + "." + parts[1]))
		if rsa.VerifyPKCS1v15(&key.PublicKey, crypto.SHA256, sum[:], sig) != nil {
			http.Error(w, "bad signature", 401)
			return
		}
		claims, _ := base64.RawURLEncoding.DecodeString(parts[1])
		if !strings.Contains(string(claims), fcmScope) {
			http.Error(w, "bad scope", 400)
			return
		}
		json.NewEncoder(w).Encode(map[string]any{"access_token": "at-123", "expires_in": 3600})
	})
	mux.HandleFunc("POST /v1/projects/demo/messages:send", func(w http.ResponseWriter, r *http.Request) {
		sendCalls.Add(1)
		if r.Header.Get("Authorization") != "Bearer at-123" {
			http.Error(w, "no auth", 401)
			return
		}
		var body struct {
			Message struct {
				Token        string            `json:"token"`
				Notification map[string]string `json:"notification"`
			} `json:"message"`
		}
		json.NewDecoder(r.Body).Decode(&body)
		if body.Message.Token == "dead" {
			http.Error(w, `{"error":{"status":"NOT_FOUND"}}`, 404)
			return
		}
		if body.Message.Notification["body"] == "" {
			http.Error(w, "empty", 400)
		}
	})
	ts := httptest.NewServer(mux)
	t.Cleanup(ts.Close)
	return ts
}

func testFCM(t *testing.T) (*fcmSender, *atomic.Int32, *atomic.Int32) {
	key, _ := rsa.GenerateKey(rand.Reader, 2048)
	der, _ := x509.MarshalPKCS8PrivateKey(key)
	var tokenCalls, sendCalls atomic.Int32
	ts := fakeGoogle(t, key, &tokenCalls, &sendCalls)
	f, err := newFCM(serviceAccount{
		ProjectID: "demo", ClientEmail: "svc@demo.iam.gserviceaccount.com",
		PrivateKey: string(pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der})),
		TokenURI:   ts.URL + "/token",
	}, ts.URL, ts.Client())
	if err != nil {
		t.Fatal(err)
	}
	return f, &tokenCalls, &sendCalls
}

func TestFCMSendAndTokenCache(t *testing.T) {
	f, tokenCalls, sendCalls := testFCM(t)
	m := Message{DeviceID: "pf-1", Title: "Pet feeder", Body: "Food is low", Priority: "high"}
	for i := 0; i < 3; i++ {
		if err := f.send(context.Background(), "reg-token", m); err != nil {
			t.Fatal(err)
		}
	}
	if tokenCalls.Load() != 1 || sendCalls.Load() != 3 {
		t.Fatalf("token calls %d (want 1, cached), send calls %d", tokenCalls.Load(), sendCalls.Load())
	}
	if err := f.send(context.Background(), "dead", m); !errors.Is(err, errGone) {
		t.Fatalf("unregistered token: want errGone, got %v", err)
	}
}

func TestWebPushSend(t *testing.T) {
	var got atomic.Int32
	push := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		if !strings.HasPrefix(r.Header.Get("Authorization"), "vapid ") || r.Header.Get("Content-Encoding") != "aes128gcm" || len(b) == 0 {
			http.Error(w, "bad push", 400)
			return
		}
		if strings.HasSuffix(r.URL.Path, "/gone") {
			w.WriteHeader(http.StatusGone)
			return
		}
		got.Add(1)
		w.WriteHeader(http.StatusCreated)
	}))
	defer push.Close()

	priv, pub, err := GenerateVAPID()
	if err != nil {
		t.Fatal(err)
	}
	w := &webPushSender{public: pub, private: priv, subject: "mailto:test@example.com", client: push.Client()}
	// A browser subscription: P-256 public key + 16-byte auth secret.
	bk, _ := ecdh.P256().GenerateKey(rand.Reader)
	auth := make([]byte, 16)
	rand.Read(auth)
	sub := func(path string) string {
		b, _ := json.Marshal(map[string]any{"endpoint": push.URL + path, "keys": map[string]string{
			"p256dh": base64.RawURLEncoding.EncodeToString(bk.PublicKey().Bytes()),
			"auth":   base64.RawURLEncoding.EncodeToString(auth),
		}})
		return string(b)
	}
	m := Message{Title: "Pet feeder", Body: "Fed 30 g"}
	if err := w.send(context.Background(), sub("/ok"), m); err != nil || got.Load() != 1 {
		t.Fatalf("send: %v (delivered %d)", err, got.Load())
	}
	if err := w.send(context.Background(), sub("/gone"), m); !errors.Is(err, errGone) {
		t.Fatalf("expired subscription: want errGone, got %v", err)
	}
}

func TestDeadTargetsAreRemoved(t *testing.T) {
	st, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	ctx := context.Background()
	uid, _ := st.CreateUser(ctx, "a@b.co", "x")
	st.AddPushTarget(ctx, uid, store.PushTarget{Kind: "fcm", Value: "dead"})
	st.AddPushTarget(ctx, uid, store.PushTarget{Kind: "fcm", Value: "alive"})

	f, _, _ := testFCM(t)
	n := &Notifier{store: st, client: http.DefaultClient, fcm: f}
	n.Send(ctx, uid, Message{Title: "t", Body: "b"})

	targets, _ := st.PushTargets(ctx, uid)
	if len(targets) != 1 || targets[0].Value != "alive" {
		t.Fatalf("targets after send = %v", targets)
	}
}

func TestForEvent(t *testing.T) {
	if ForEvent("d", "feed_done", nil) != nil {
		t.Fatal("feed_done should not push (too chatty)")
	}
	if m := ForEvent("d", "feed_fault", map[string]any{"reason": "jam"}); m == nil || m.Priority != "high" || !strings.Contains(m.Body, "jam") {
		t.Fatalf("feed_fault = %+v", m)
	}
}
