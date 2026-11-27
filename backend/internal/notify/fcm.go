package notify

// Firebase Cloud Messaging HTTP v1 sender for the Android app, standard library only:
// service-account JSON → RS256-signed JWT → OAuth2 access token (cached) → messages:send.

import (
	"bytes"
	"context"
	"crypto"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"time"
)

const fcmScope = "https://www.googleapis.com/auth/firebase.messaging"

type serviceAccount struct {
	ProjectID   string `json:"project_id"`
	ClientEmail string `json:"client_email"`
	PrivateKey  string `json:"private_key"`
	TokenURI    string `json:"token_uri"`
}

type fcmSender struct {
	sa      serviceAccount
	key     *rsa.PrivateKey
	baseURL string // https://fcm.googleapis.com (overridden in tests)
	client  *http.Client

	mu      sync.Mutex
	token   string
	expires time.Time
}

func loadFCM(path string, client *http.Client) (*fcmSender, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var sa serviceAccount
	if err := json.Unmarshal(raw, &sa); err != nil {
		return nil, fmt.Errorf("service account JSON: %w", err)
	}
	return newFCM(sa, "https://fcm.googleapis.com", client)
}

func newFCM(sa serviceAccount, baseURL string, client *http.Client) (*fcmSender, error) {
	block, _ := pem.Decode([]byte(sa.PrivateKey))
	if block == nil {
		return nil, errors.New("service account: no PEM private key")
	}
	k, err := x509.ParsePKCS8PrivateKey(block.Bytes)
	if err != nil {
		return nil, fmt.Errorf("service account key: %w", err)
	}
	rk, ok := k.(*rsa.PrivateKey)
	if !ok {
		return nil, errors.New("service account key is not RSA")
	}
	if sa.TokenURI == "" {
		sa.TokenURI = "https://oauth2.googleapis.com/token"
	}
	return &fcmSender{sa: sa, key: rk, baseURL: strings.TrimRight(baseURL, "/"), client: client}, nil
}

func (f *fcmSender) signedJWT(now time.Time) (string, error) {
	enc := base64.RawURLEncoding
	header := enc.EncodeToString([]byte(`{"alg":"RS256","typ":"JWT"}`))
	claims, _ := json.Marshal(map[string]any{
		"iss": f.sa.ClientEmail, "scope": fcmScope, "aud": f.sa.TokenURI,
		"iat": now.Unix(), "exp": now.Add(time.Hour).Unix(),
	})
	unsigned := header + "." + enc.EncodeToString(claims)
	sum := sha256.Sum256([]byte(unsigned))
	sig, err := rsa.SignPKCS1v15(rand.Reader, f.key, crypto.SHA256, sum[:])
	if err != nil {
		return "", err
	}
	return unsigned + "." + enc.EncodeToString(sig), nil
}

func (f *fcmSender) accessToken(ctx context.Context) (string, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.token != "" && time.Until(f.expires) > time.Minute {
		return f.token, nil
	}
	jwt, err := f.signedJWT(time.Now())
	if err != nil {
		return "", err
	}
	form := url.Values{"grant_type": {"urn:ietf:params:oauth:grant-type:jwt-bearer"}, "assertion": {jwt}}
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, f.sa.TokenURI, strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	res, err := f.client.Do(req)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	var tok struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	if res.StatusCode != http.StatusOK || json.NewDecoder(res.Body).Decode(&tok) != nil || tok.AccessToken == "" {
		return "", fmt.Errorf("fcm oauth: HTTP %d", res.StatusCode)
	}
	f.token, f.expires = tok.AccessToken, time.Now().Add(time.Duration(tok.ExpiresIn)*time.Second)
	return f.token, nil
}

// send delivers one message to one device registration token. errGone = token is no longer valid.
func (f *fcmSender) send(ctx context.Context, regToken string, m Message) error {
	at, err := f.accessToken(ctx)
	if err != nil {
		return err
	}
	// Channel ids match the Android app's notification channels (mobile/.../notify/Notifications.kt).
	priority, channel := "NORMAL", "activity"
	if m.Priority == "high" {
		priority, channel = "HIGH", "alerts"
	}
	body, _ := json.Marshal(map[string]any{"message": map[string]any{
		"token":        regToken,
		"notification": map[string]string{"title": m.Title, "body": m.Body},
		"data":         map[string]string{"device_id": m.DeviceID},
		"android": map[string]any{
			"priority":     priority,
			"notification": map[string]string{"channel_id": channel},
		},
	}})
	u := fmt.Sprintf("%s/v1/projects/%s/messages:send", f.baseURL, url.PathEscape(f.sa.ProjectID))
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, u, bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer "+at)
	req.Header.Set("Content-Type", "application/json")
	res, err := f.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	switch {
	case res.StatusCode == http.StatusOK:
		return nil
	case res.StatusCode == http.StatusNotFound: // UNREGISTERED: the app was uninstalled or the token rotated
		return errGone
	default:
		return fmt.Errorf("fcm: HTTP %d", res.StatusCode)
	}
}
