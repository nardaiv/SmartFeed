package auth

// Google sign-in: verifies the ID token (a signed JWT) that the Google button / Android Credential
// Manager hands to the client. Checked here: RS256 signature against Google's published keys,
// issuer, audience (our Web client ID), expiry. No client secret, no redirect flow, no Google token
// is ever stored. We use golang-jwt (already a dependency of webpush) instead of Google's big SDK.

import (
	"context"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/big"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/golang-jwt/jwt/v5"
)

const googleCertsURL = "https://www.googleapis.com/oauth2/v3/certs"

// GoogleIdentity is what we keep from a verified token.
type GoogleIdentity struct {
	Sub           string // stable Google account ID
	Email         string // lower-cased
	EmailVerified bool
}

// GoogleVerifier checks an ID token. The interface lets tests inject a fake.
type GoogleVerifier interface {
	Verify(ctx context.Context, idToken string) (GoogleIdentity, error)
}

type googleClaims struct {
	jwt.RegisteredClaims
	Email         string `json:"email"`
	EmailVerified any    `json:"email_verified"` // bool, or the string "true" in some tokens
}

// JWKSVerifier verifies tokens against a JWKS endpoint (Google's by default).
type JWKSVerifier struct {
	clientID string
	certsURL string
	client   *http.Client

	mu        sync.Mutex
	keys      map[string]*rsa.PublicKey
	expires   time.Time
	lastFetch time.Time
}

func NewGoogleVerifier(clientID string) *JWKSVerifier {
	return NewJWKSVerifier(clientID, googleCertsURL)
}

func NewJWKSVerifier(clientID, certsURL string) *JWKSVerifier {
	return &JWKSVerifier{clientID: clientID, certsURL: certsURL, client: &http.Client{Timeout: 10 * time.Second}}
}

func (v *JWKSVerifier) Verify(ctx context.Context, raw string) (GoogleIdentity, error) {
	var claims googleClaims
	_, err := jwt.ParseWithClaims(raw, &claims, func(t *jwt.Token) (any, error) {
		kid, _ := t.Header["kid"].(string)
		return v.key(ctx, kid)
	},
		jwt.WithValidMethods([]string{"RS256"}),
		jwt.WithAudience(v.clientID),
		jwt.WithExpirationRequired(),
		jwt.WithLeeway(30*time.Second),
	)
	if err != nil {
		return GoogleIdentity{}, fmt.Errorf("invalid google token: %w", err)
	}
	if claims.Issuer != "accounts.google.com" && claims.Issuer != "https://accounts.google.com" {
		return GoogleIdentity{}, errors.New("invalid google token: wrong issuer")
	}
	if claims.Subject == "" || claims.Email == "" {
		return GoogleIdentity{}, errors.New("invalid google token: no subject or email")
	}
	verified := claims.EmailVerified == true
	if s, ok := claims.EmailVerified.(string); ok {
		verified = s == "true"
	}
	return GoogleIdentity{Sub: claims.Subject, Email: strings.ToLower(claims.Email), EmailVerified: verified}, nil
}

// key returns the public key for kid, refreshing the cached set when it expired or the kid is
// unknown (Google rotates keys). Refetches are limited to one per minute.
func (v *JWKSVerifier) key(ctx context.Context, kid string) (*rsa.PublicKey, error) {
	v.mu.Lock()
	defer v.mu.Unlock()
	if k, ok := v.keys[kid]; ok && time.Now().Before(v.expires) {
		return k, nil
	}
	if time.Since(v.lastFetch) > time.Minute || v.keys == nil {
		if err := v.fetch(ctx); err != nil {
			return nil, err
		}
	}
	if k, ok := v.keys[kid]; ok {
		return k, nil
	}
	return nil, errors.New("unknown signing key")
}

func (v *JWKSVerifier) fetch(ctx context.Context) error {
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, v.certsURL, nil)
	res, err := v.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("fetching google keys: HTTP %d", res.StatusCode)
	}
	var set struct {
		Keys []struct {
			Kid, Kty, N, E string
		} `json:"keys"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 1<<20)).Decode(&set); err != nil {
		return err
	}
	keys := map[string]*rsa.PublicKey{}
	for _, k := range set.Keys {
		if k.Kty != "RSA" {
			continue
		}
		n, err1 := base64.RawURLEncoding.DecodeString(k.N)
		e, err2 := base64.RawURLEncoding.DecodeString(k.E)
		if err1 != nil || err2 != nil {
			continue
		}
		keys[k.Kid] = &rsa.PublicKey{N: new(big.Int).SetBytes(n), E: int(new(big.Int).SetBytes(e).Int64())}
	}
	if len(keys) == 0 {
		return errors.New("google key set is empty")
	}
	v.keys, v.lastFetch = keys, time.Now()
	v.expires = time.Now().Add(maxAge(res.Header.Get("Cache-Control")))
	return nil
}

func maxAge(cc string) time.Duration {
	for _, p := range strings.Split(cc, ",") {
		p = strings.TrimSpace(p)
		if s, ok := strings.CutPrefix(p, "max-age="); ok {
			if n, err := strconv.Atoi(s); err == nil && n > 0 {
				return time.Duration(n) * time.Second
			}
		}
	}
	return time.Hour
}
