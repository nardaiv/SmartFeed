// Package config reads all settings from environment variables, so the same image works for the
// default hosted instance and for self-hosters (plan.md §9). The domain is set in ONE place: PUBLIC_URL.
package config

import (
	"os"
	"strconv"
	"strings"
)

type Config struct {
	PublicURL      string // e.g. https://feeder.example.com (used for cookies and links)
	ListenAddr     string // e.g. :8080 (Caddy terminates TLS in front)
	DataDir        string // SQLite database lives here
	SignupEnabled  bool   // self-hosters can close sign-ups after creating their account
	RetentionDays  int    // raw telemetry retention
	NtfyURL        string // default ntfy server for push targets of kind "ntfy"
	FCMCredFile    string // optional Firebase service-account JSON (Android push)
	VAPIDPublic    string // optional Web Push keys for the cloud website (`server -gen-vapid`)
	VAPIDPrivate   string
	GoogleClientID string // optional: the Google *Web* OAuth client ID that enables "Sign in with Google"
	VAPIDSubject   string // contact for push services, e.g. mailto:admin@example.com (default: PUBLIC_URL)
}

func Load() Config {
	return Config{
		PublicURL:      env("PUBLIC_URL", "http://localhost:8080"),
		ListenAddr:     env("LISTEN_ADDR", ":8080"),
		DataDir:        env("DATA_DIR", "./data"),
		SignupEnabled:  envBool("SIGNUP_ENABLED", true),
		RetentionDays:  envInt("RETENTION_DAYS", 90),
		NtfyURL:        env("NTFY_URL", "https://ntfy.sh"),
		FCMCredFile:    env("FCM_CREDENTIALS_FILE", ""),
		VAPIDPublic:    env("VAPID_PUBLIC_KEY", ""),
		VAPIDPrivate:   env("VAPID_PRIVATE_KEY", ""),
		VAPIDSubject:   env("VAPID_SUBJECT", ""),
		GoogleClientID: env("GOOGLE_CLIENT_ID", ""),
	}
}

// SecureCookies is true when the public URL is HTTPS.
func (c Config) SecureCookies() bool { return strings.HasPrefix(c.PublicURL, "https://") }

func env(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func envBool(k string, def bool) bool {
	if v, err := strconv.ParseBool(os.Getenv(k)); err == nil {
		return v
	}
	return def
}

func envInt(k string, def int) int {
	if v, err := strconv.Atoi(os.Getenv(k)); err == nil {
		return v
	}
	return def
}
