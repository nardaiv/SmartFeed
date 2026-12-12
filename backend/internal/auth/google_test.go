package auth_test

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"encoding/base64"
	"encoding/json"
	"math/big"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/golang-jwt/jwt/v5"

	"github.com/nardaiv/SmartFeed/backend/internal/auth"
)

const clientID = "web-client.apps.googleusercontent.com"

type fixture struct {
	key  *rsa.PrivateKey
	v    *auth.JWKSVerifier
	hits *int
}

func newFixture(t *testing.T) fixture {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	hits := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		hits++
		w.Header().Set("Cache-Control", "public, max-age=3600")
		json.NewEncoder(w).Encode(map[string]any{"keys": []map[string]string{{
			"kid": "k1", "kty": "RSA", "alg": "RS256",
			"n": base64.RawURLEncoding.EncodeToString(key.N.Bytes()),
			"e": base64.RawURLEncoding.EncodeToString(big.NewInt(int64(key.E)).Bytes()),
		}}})
	}))
	t.Cleanup(srv.Close)
	return fixture{key: key, v: auth.NewJWKSVerifier(clientID, srv.URL), hits: &hits}
}

func (f fixture) token(t *testing.T, mut func(jwt.MapClaims)) string {
	t.Helper()
	c := jwt.MapClaims{
		"iss": "https://accounts.google.com", "aud": clientID, "sub": "1234567890",
		"email": "Cat.Lover@Example.com", "email_verified": true,
		"exp": time.Now().Add(time.Hour).Unix(), "iat": time.Now().Unix(),
	}
	if mut != nil {
		mut(c)
	}
	tok := jwt.NewWithClaims(jwt.SigningMethodRS256, c)
	tok.Header["kid"] = "k1"
	s, err := tok.SignedString(f.key)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func TestVerifyAcceptsGoodToken(t *testing.T) {
	f := newFixture(t)
	id, err := f.v.Verify(context.Background(), f.token(t, nil))
	if err != nil {
		t.Fatal(err)
	}
	if id.Sub != "1234567890" || id.Email != "cat.lover@example.com" || !id.EmailVerified {
		t.Fatalf("identity %+v", id)
	}
	// Second token reuses the cached keys.
	if _, err := f.v.Verify(context.Background(), f.token(t, nil)); err != nil || *f.hits != 1 {
		t.Fatalf("err=%v key fetches=%d, want 1", err, *f.hits)
	}
}

func TestVerifyAcceptsBareIssuerAndStringVerified(t *testing.T) {
	f := newFixture(t)
	id, err := f.v.Verify(context.Background(), f.token(t, func(c jwt.MapClaims) {
		c["iss"] = "accounts.google.com"
		c["email_verified"] = "true"
	}))
	if err != nil || !id.EmailVerified {
		t.Fatalf("id=%+v err=%v", id, err)
	}
}

func TestVerifyRejectsBadTokens(t *testing.T) {
	f := newFixture(t)
	cases := map[string]func(jwt.MapClaims){
		"wrong audience": func(c jwt.MapClaims) { c["aud"] = "someone-else" },
		"wrong issuer":   func(c jwt.MapClaims) { c["iss"] = "https://evil.example" },
		"expired":        func(c jwt.MapClaims) { c["exp"] = time.Now().Add(-time.Hour).Unix() },
		"no expiry":      func(c jwt.MapClaims) { delete(c, "exp") },
		"no email":       func(c jwt.MapClaims) { delete(c, "email") },
		"no subject":     func(c jwt.MapClaims) { delete(c, "sub") },
	}
	for name, mut := range cases {
		if _, err := f.v.Verify(context.Background(), f.token(t, mut)); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}

	// Unverified email is returned as unverified (the API refuses it).
	id, err := f.v.Verify(context.Background(), f.token(t, func(c jwt.MapClaims) { c["email_verified"] = false }))
	if err != nil || id.EmailVerified {
		t.Errorf("unverified: id=%+v err=%v", id, err)
	}

	// Signed with a different key.
	other, _ := rsa.GenerateKey(rand.Reader, 2048)
	forged := jwt.NewWithClaims(jwt.SigningMethodRS256, jwt.MapClaims{
		"iss": "https://accounts.google.com", "aud": clientID, "sub": "1", "email": "a@b.co",
		"exp": time.Now().Add(time.Hour).Unix(),
	})
	forged.Header["kid"] = "k1"
	s, _ := forged.SignedString(other)
	if _, err := f.v.Verify(context.Background(), s); err == nil {
		t.Error("forged signature accepted")
	}

	// alg=none and HMAC-with-public-key tricks.
	none, _ := jwt.NewWithClaims(jwt.SigningMethodNone, jwt.MapClaims{
		"iss": "https://accounts.google.com", "aud": clientID, "sub": "1", "email": "a@b.co",
		"exp": time.Now().Add(time.Hour).Unix(),
	}).SignedString(jwt.UnsafeAllowNoneSignatureType)
	if _, err := f.v.Verify(context.Background(), none); err == nil {
		t.Error("alg=none accepted")
	}
	hs := jwt.NewWithClaims(jwt.SigningMethodHS256, jwt.MapClaims{"aud": clientID, "exp": time.Now().Add(time.Hour).Unix()})
	hs.Header["kid"] = "k1"
	hss, _ := hs.SignedString([]byte(strings.Repeat("x", 32)))
	if _, err := f.v.Verify(context.Background(), hss); err == nil {
		t.Error("HS256 accepted")
	}

	if _, err := f.v.Verify(context.Background(), "not-a-jwt"); err == nil {
		t.Error("garbage accepted")
	}
}
