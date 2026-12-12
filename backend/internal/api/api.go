// Package api implements the cloud REST + WebSocket API (docs/protocol.md §5).
package api

import (
	"context"
	"encoding/json"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"

	"github.com/nardaiv/SmartFeed/backend/internal/auth"
	"github.com/nardaiv/SmartFeed/backend/internal/config"
	"github.com/nardaiv/SmartFeed/backend/internal/hub"
	"github.com/nardaiv/SmartFeed/backend/internal/notify"
	"github.com/nardaiv/SmartFeed/backend/internal/store"
)

const (
	sessionCookie = "pf_session"
	sessionTTL    = 30 * 24 * time.Hour
	claimTTL      = 10 * time.Minute
	offlineAfter  = 10 * time.Minute
)

type Server struct {
	cfg    config.Config
	store  *store.Store
	hub    *hub.Hub
	notify *notify.Notifier
	limit  *rateLimiter
	static http.Handler
	google auth.GoogleVerifier // nil when GOOGLE_CLIENT_ID is not set
}

func New(cfg config.Config, s *store.Store, h *hub.Hub, n *notify.Notifier, static http.Handler) *Server {
	srv := &Server{cfg: cfg, store: s, hub: h, notify: n, limit: newRateLimiter(10, time.Minute), static: static}
	if cfg.GoogleClientID != "" {
		srv.google = auth.NewGoogleVerifier(cfg.GoogleClientID)
	}
	return srv
}

// SetGoogleVerifier replaces the Google token verifier (tests inject a fake).
func (s *Server) SetGoogleVerifier(v auth.GoogleVerifier) { s.google = v }

func (s *Server) Routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte("ok")) })

	// Accounts
	mux.HandleFunc("POST /api/v1/auth/signup", s.limited(s.signup))
	mux.HandleFunc("POST /api/v1/auth/login", s.limited(s.login))
	mux.HandleFunc("POST /api/v1/auth/google", s.limited(s.googleLogin))
	mux.HandleFunc("POST /api/v1/auth/logout", s.logout)
	mux.HandleFunc("GET /api/v1/config", s.publicConfig)
	mux.HandleFunc("GET /api/v1/me", s.user(s.me))

	// Devices (client side)
	mux.HandleFunc("GET /api/v1/devices", s.user(s.listDevices))
	mux.HandleFunc("POST /api/v1/claims", s.user(s.createClaim))
	mux.HandleFunc("GET /api/v1/devices/{id}/status", s.user(s.deviceStatus))
	mux.HandleFunc("GET /api/v1/devices/{id}/info", s.user(s.deviceInfo))
	mux.HandleFunc("GET /api/v1/devices/{id}/config", s.user(s.deviceConfig))
	mux.HandleFunc("GET /api/v1/devices/{id}/telemetry", s.user(s.deviceTelemetry))
	mux.HandleFunc("GET /api/v1/devices/{id}/events", s.user(s.deviceEvents))
	mux.HandleFunc("POST /api/v1/devices/{id}/commands", s.user(s.deviceCommand))
	mux.HandleFunc("DELETE /api/v1/devices/{id}", s.user(s.deleteDevice))
	mux.HandleFunc("POST /api/v1/push/targets", s.user(s.addPushTarget))
	mux.HandleFunc("GET /api/v1/push/vapid", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"public_key": s.notify.VAPIDPublicKey()})
	})
	mux.HandleFunc("GET /api/v1/ws", s.user(s.userWS))

	// Device side
	mux.HandleFunc("POST /v1/devices/claim", s.limited(s.claimDevice))
	mux.HandleFunc("GET /v1/device/ws", s.deviceWS)

	if s.static != nil {
		mux.Handle("/", s.static)
	}
	return logRequests(mux)
}

// ================================================================ helpers

type userHandler func(w http.ResponseWriter, r *http.Request, uid int64)

func (s *Server) user(h userHandler) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token := bearer(r)
		if token == "" {
			if c, err := r.Cookie(sessionCookie); err == nil {
				token = c.Value
			}
		}
		uid, err := s.store.SessionUser(r.Context(), auth.HashToken(token))
		if token == "" || err != nil {
			writeErr(w, http.StatusUnauthorized, "login required")
			return
		}
		h(w, r, uid)
	}
}

func (s *Server) limited(h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !s.limit.allow(clientIP(r)) {
			writeErr(w, http.StatusTooManyRequests, "too many attempts, try again in a minute")
			return
		}
		h(w, r)
	}
}

func bearer(r *http.Request) string {
	if h := r.Header.Get("Authorization"); strings.HasPrefix(h, "Bearer ") {
		return strings.TrimPrefix(h, "Bearer ")
	}
	return ""
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, code int, msg string) {
	writeJSON(w, code, map[string]any{"ok": false, "error": msg})
}

func readJSON(r *http.Request, v any) error {
	return json.NewDecoder(http.MaxBytesReader(nil, r.Body, 1<<20)).Decode(v)
}

// clientIP is the address rate limits are keyed on (plan.md §15 R4). Forwarding headers are believed
// only when the TCP peer is a proxy we run (Caddy or cloudflared on the Docker network, or localhost);
// anyone else's X-Forwarded-For is ignored. Of that header only the LAST entry counts: earlier entries
// can be typed by the client, the last one was added by the proxy nearest to us (Caddy replaces the
// header with the peer address; Cloudflare appends the real client to whatever the client sent).
// CF-Connecting-IP is deliberately not used: Caddy passes it through untouched, so it can be forged.
func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	peer := net.ParseIP(host)
	if peer == nil || !(peer.IsLoopback() || peer.IsPrivate()) {
		return host
	}
	xf := r.Header.Values("X-Forwarded-For")
	if len(xf) == 0 {
		return host
	}
	parts := strings.Split(xf[len(xf)-1], ",")
	if ip := net.ParseIP(strings.TrimSpace(parts[len(parts)-1])); ip != nil {
		return ip.String()
	}
	return host
}

// ================================================================ accounts

var emailRe = regexp.MustCompile(`^[^@\s]+@[^@\s]+\.[^@\s]+$`)

type credentials struct {
	Email    string `json:"email"`
	Password string `json:"password"`
}

func (s *Server) signup(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.SignupEnabled {
		writeErr(w, http.StatusForbidden, "sign-ups are closed on this server")
		return
	}
	var c credentials
	if readJSON(r, &c) != nil || !emailRe.MatchString(c.Email) || len(c.Password) < 8 {
		writeErr(w, http.StatusBadRequest, "valid email and a password of 8+ characters required")
		return
	}
	hash, err := auth.HashPassword(c.Password)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "hash failed")
		return
	}
	uid, err := s.store.CreateUser(r.Context(), strings.ToLower(c.Email), hash)
	if err != nil {
		writeErr(w, http.StatusConflict, "account already exists")
		return
	}
	s.startSession(w, r, uid)
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var c credentials
	if readJSON(r, &c) != nil {
		writeErr(w, http.StatusBadRequest, "bad request")
		return
	}
	u, err := s.store.UserByEmail(r.Context(), strings.ToLower(c.Email))
	ok := false
	if err == nil {
		ok, _ = auth.CheckPassword(c.Password, u.PwHash)
	}
	if !ok {
		writeErr(w, http.StatusUnauthorized, "wrong email or password")
		return
	}
	s.startSession(w, r, u.ID)
}

// publicConfig tells clients what this server offers, so the web page and the app only show
// "Sign in with Google" when the server can verify it. The client ID is public by design.
func (s *Server) publicConfig(w http.ResponseWriter, _ *http.Request) {
	id := ""
	if s.google != nil {
		id = s.cfg.GoogleClientID
	}
	writeJSON(w, http.StatusOK, map[string]any{"googleClientId": id, "signupEnabled": s.cfg.SignupEnabled})
}

// googleLogin: the client sends the Google ID token; we verify it and open the same session that
// email/password login does. Existing accounts are matched by Google ID first, then linked by a
// *verified* email, otherwise a new Google-only account is created (if sign-ups are open).
func (s *Server) googleLogin(w http.ResponseWriter, r *http.Request) {
	if s.google == nil {
		writeErr(w, http.StatusNotFound, "google sign-in is not enabled on this server")
		return
	}
	var body struct {
		IDToken string `json:"id_token"`
	}
	if readJSON(r, &body) != nil || body.IDToken == "" {
		writeErr(w, http.StatusBadRequest, "id_token required")
		return
	}
	id, err := s.google.Verify(r.Context(), body.IDToken)
	if err != nil || !id.EmailVerified {
		writeErr(w, http.StatusUnauthorized, "google sign-in failed")
		return
	}
	ctx := r.Context()
	u, err := s.store.UserByGoogleSub(ctx, id.Sub)
	switch {
	case err == nil:
		// returning Google user
	case !errors.Is(err, store.ErrNotFound):
		writeErr(w, http.StatusInternalServerError, "lookup failed")
		return
	default:
		u, err = s.store.UserByEmail(ctx, id.Email)
		switch {
		case err == nil && u.GoogleSub != "" && u.GoogleSub != id.Sub:
			writeErr(w, http.StatusConflict, "this email is linked to a different Google account")
			return
		case err == nil: // same person, verified email: link the accounts
			if err := s.store.LinkGoogle(ctx, u.ID, id.Sub); err != nil {
				writeErr(w, http.StatusInternalServerError, "link failed")
				return
			}
		case errors.Is(err, store.ErrNotFound):
			if !s.cfg.SignupEnabled {
				writeErr(w, http.StatusForbidden, "sign-ups are closed on this server")
				return
			}
			uid, err := s.store.CreateGoogleUser(ctx, id.Email, id.Sub)
			if err != nil {
				writeErr(w, http.StatusInternalServerError, "could not create account")
				return
			}
			u.ID = uid
		default:
			writeErr(w, http.StatusInternalServerError, "lookup failed")
			return
		}
	}
	s.startSession(w, r, u.ID)
}

func (s *Server) startSession(w http.ResponseWriter, r *http.Request, uid int64) {
	token, hash, err := auth.NewToken()
	if err == nil {
		err = s.store.CreateSession(r.Context(), hash, uid, sessionTTL)
	}
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "session failed")
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name: sessionCookie, Value: token, Path: "/", HttpOnly: true,
		Secure: s.cfg.SecureCookies(), SameSite: http.SameSiteLaxMode, MaxAge: int(sessionTTL.Seconds()),
	})
	// The token is also returned for the Android app (Authorization: Bearer).
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "token": token})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request) {
	if c, err := r.Cookie(sessionCookie); err == nil {
		s.store.DeleteSession(r.Context(), auth.HashToken(c.Value))
	}
	http.SetCookie(w, &http.Cookie{Name: sessionCookie, Value: "", Path: "/", MaxAge: -1})
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) me(w http.ResponseWriter, _ *http.Request, uid int64) {
	writeJSON(w, http.StatusOK, map[string]any{"id": uid})
}

// ================================================================= devices

func (s *Server) listDevices(w http.ResponseWriter, r *http.Request, uid int64) {
	ds, err := s.store.DevicesForUser(r.Context(), uid)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	for i := range ds {
		ds[i].Online = s.hub.Online(ds[i].ID)
	}
	writeJSON(w, http.StatusOK, ds)
}

func (s *Server) createClaim(w http.ResponseWriter, r *http.Request, uid int64) {
	code, err := auth.NewClaimCode()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "code failed")
		return
	}
	exp, err := s.store.CreateClaim(r.Context(), code, uid, claimTTL)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"code": code, "expires_at": exp})
}

// owned loads the {id} device and checks ownership.
func (s *Server) owned(w http.ResponseWriter, r *http.Request, uid int64) (store.Device, bool) {
	d, err := s.store.DeviceForUser(r.Context(), r.PathValue("id"), uid)
	if err != nil {
		writeErr(w, http.StatusNotFound, "device not found")
		return d, false
	}
	return d, true
}

func (s *Server) deviceStatus(w http.ResponseWriter, r *http.Request, uid int64) {
	d, ok := s.owned(w, r, uid)
	if !ok {
		return
	}
	js, at, err := s.store.Status(r.Context(), d.ID)
	if err != nil {
		writeErr(w, http.StatusNotFound, "no status yet")
		return
	}
	var status map[string]any
	json.Unmarshal(js, &status)
	status["online"] = s.hub.Online(d.ID)
	status["updated_at"] = at
	if !s.hub.Online(d.ID) { // last known values; the device may be in ECO mode
		status["cloud"] = "off"
	}
	writeJSON(w, http.StatusOK, status)
}

func (s *Server) deviceInfo(w http.ResponseWriter, r *http.Request, uid int64) {
	d, ok := s.owned(w, r, uid)
	if !ok {
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"proto": 1, "device_id": d.ID, "model": "esp32s3-n16r8", "fw": d.FW, "www": "",
		"mode":        map[bool]string{true: "normal", false: "eco"}[s.hub.Online(d.ID)],
		"time_synced": true, "cloud": map[string]any{"enabled": true, "url": s.cfg.PublicURL}, "ota_repo": "",
	})
}

// deviceConfig relays get_config to the device (config lives on the feeder, not on the server).
func (s *Server) deviceConfig(w http.ResponseWriter, r *http.Request, uid int64) {
	d, ok := s.owned(w, r, uid)
	if !ok {
		return
	}
	ack, err := s.relay(r.Context(), d.ID, map[string]any{"cmd": "get_config"})
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	var a struct {
		Config json.RawMessage `json:"config"`
	}
	json.Unmarshal(ack, &a)
	w.Header().Set("Content-Type", "application/json")
	w.Write(a.Config)
}

func (s *Server) deviceTelemetry(w http.ResponseWriter, r *http.Request, uid int64) {
	d, ok := s.owned(w, r, uid)
	if !ok {
		return
	}
	now := time.Now().Unix()
	from, _ := strconv.ParseInt(r.URL.Query().Get("from"), 10, 64)
	to, err := strconv.ParseInt(r.URL.Query().Get("to"), 10, 64)
	if err != nil || to == 0 {
		to = now
	}
	if from == 0 {
		from = to - 86400
	}
	recs, err := s.store.TelemetryRange(r.Context(), d.ID, from, to)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, recs)
}

func (s *Server) deviceEvents(w http.ResponseWriter, r *http.Request, uid int64) {
	d, ok := s.owned(w, r, uid)
	if !ok {
		return
	}
	from, _ := strconv.ParseInt(r.URL.Query().Get("from"), 10, 64)
	evs, datas, err := s.store.Events(r.Context(), d.ID, from, 200)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	out := make([]store.Event, len(evs))
	for i := range evs {
		out[i] = evs[i]
		json.Unmarshal([]byte(datas[i]), &out[i].Data)
	}
	// oldest first, like the device's events.ndjson
	for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
		out[i], out[j] = out[j], out[i]
	}
	writeJSON(w, http.StatusOK, out)
}

var remoteAllowed = map[string]bool{
	"feed": true, "tare": false, "set_time": true, "set_mode": true, "ota_check": true, "ota_start": true,
	"buzz": true, "reboot": true, "get_config": true, "set_config": true,
}

func (s *Server) deviceCommand(w http.ResponseWriter, r *http.Request, uid int64) {
	d, ok := s.owned(w, r, uid)
	if !ok {
		return
	}
	var cmd map[string]any
	if readJSON(r, &cmd) != nil {
		writeErr(w, http.StatusBadRequest, "bad command")
		return
	}
	name, _ := cmd["cmd"].(string)
	if !remoteAllowed[name] {
		writeErr(w, http.StatusForbidden, "command not allowed remotely")
		return
	}
	ack, err := s.relay(r.Context(), d.ID, cmd)
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Write(ack)
}

func (s *Server) relay(ctx context.Context, deviceID string, cmd map[string]any) (json.RawMessage, error) {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	ack, err := s.hub.Command(ctx, deviceID, cmd)
	if errors.Is(err, hub.ErrOffline) {
		return nil, errors.New("feeder is offline (it may be in ECO mode)")
	}
	return ack, err
}

func (s *Server) deleteDevice(w http.ResponseWriter, r *http.Request, uid int64) {
	if err := s.store.DeleteDevice(r.Context(), r.PathValue("id"), uid); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (s *Server) addPushTarget(w http.ResponseWriter, r *http.Request, uid int64) {
	var t store.PushTarget
	if readJSON(r, &t) != nil || t.Value == "" ||
		!map[string]bool{"fcm": true, "ntfy": true, "webpush": true, "webhook": true}[t.Kind] {
		writeErr(w, http.StatusBadRequest, "kind must be fcm|ntfy|webpush|webhook and value is required")
		return
	}
	if err := s.store.AddPushTarget(r.Context(), uid, t); err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// userWS streams live frames for all of the user's devices.
func (s *Server) userWS(w http.ResponseWriter, r *http.Request, uid int64) {
	c, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer c.CloseNow()
	ch, unsub := s.hub.Subscribe(uid)
	defer unsub()
	ctx := c.CloseRead(r.Context())
	filter := r.URL.Query().Get("device")
	for {
		select {
		case <-ctx.Done():
			return
		case msg := <-ch:
			if filter != "" && !strings.Contains(string(msg), `"device":"`+filter+`"`) {
				continue
			}
			if err := c.Write(ctx, websocket.MessageText, msg); err != nil {
				return
			}
		}
	}
}

// ============================================================= device side

func (s *Server) claimDevice(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Code     string `json:"code"`
		DeviceID string `json:"device_id"`
		FW       string `json:"fw"`
	}
	if readJSON(r, &req) != nil || len(req.Code) != 6 || req.DeviceID == "" {
		writeErr(w, http.StatusBadRequest, "code and device_id required")
		return
	}
	token, hash, err := auth.NewToken()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "token failed")
		return
	}
	if err := s.store.RedeemClaim(r.Context(), req.Code, req.DeviceID, req.FW, hash); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			writeErr(w, http.StatusNotFound, "invalid or expired code")
		} else {
			writeErr(w, http.StatusInternalServerError, err.Error())
		}
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"device_token": token})
}

func (s *Server) deviceWS(w http.ResponseWriter, r *http.Request) {
	d, err := s.store.DeviceByToken(r.Context(), auth.HashToken(bearer(r)))
	if bearer(r) == "" || err != nil {
		writeErr(w, http.StatusUnauthorized, "bad device token")
		return
	}
	c, err := websocket.Accept(w, r, nil)
	if err != nil {
		return
	}
	defer c.CloseNow()
	c.SetReadLimit(256 << 10)
	detach := s.hub.Attach(d.ID, d.OwnerID, c)
	defer func() {
		detach()
		s.scheduleOfflineCheck(d)
	}()
	slog.Info("device connected", "device", d.ID)
	s.store.TouchDevice(r.Context(), d.ID, "")

	ctx := r.Context()
	for {
		_, data, err := c.Read(ctx)
		if err != nil {
			slog.Info("device disconnected", "device", d.ID, "err", err)
			return
		}
		var f hub.Frame
		if json.Unmarshal(data, &f) != nil {
			continue
		}
		s.handleDeviceFrame(ctx, c, d, f)
	}
}

func (s *Server) handleDeviceFrame(ctx context.Context, c *websocket.Conn, d store.Device, f hub.Frame) {
	switch f.T {
	case "hello":
		var info struct {
			FW string `json:"fw"`
		}
		json.Unmarshal(f.D, &info)
		s.store.TouchDevice(ctx, d.ID, info.FW)
	case "hb":
		s.store.TouchDevice(ctx, d.ID, "")
		s.hub.SendHeartbeat(ctx, c)
	case "status":
		s.store.SaveStatus(ctx, d.ID, f.D)
		s.hub.Publish(d.OwnerID, d.ID, f)
	case "event":
		var e store.Event
		json.Unmarshal(f.D, &e)
		data, _ := json.Marshal(e.Data)
		s.store.InsertEvent(ctx, d.ID, e, data)
		s.hub.Publish(d.OwnerID, d.ID, f)
		if m := notify.ForEvent(d.ID, e.Type, e.Data); m != nil {
			go s.notify.Send(context.Background(), d.OwnerID, *m)
		}
	case "logs":
		// Backlog upload: insert (idempotent), then ack the cursor so the device advances it.
		var batch struct {
			Cursor  int64             `json:"cursor"`
			Records []store.Telemetry `json:"records"`
		}
		if json.Unmarshal(f.D, &batch) != nil {
			return
		}
		if err := s.store.InsertTelemetry(ctx, d.ID, batch.Records); err != nil {
			slog.Error("telemetry insert", "err", err)
			return // no ack: the device resends the batch
		}
		ack, _ := json.Marshal(map[string]int64{"cursor": batch.Cursor})
		frame, _ := json.Marshal(hub.Frame{T: "logs_ack", D: ack})
		c.Write(ctx, websocket.MessageText, frame)
	case "ack":
		s.hub.ResolveAck(d.ID, f.D)
	}
}

func (s *Server) scheduleOfflineCheck(d store.Device) {
	time.AfterFunc(offlineAfter, func() {
		if s.hub.Online(d.ID) {
			return
		}
		if m := notify.ForEvent(d.ID, "device_offline", nil); m != nil {
			s.notify.Send(context.Background(), d.OwnerID, *m)
		}
	})
}

// ============================================================ middleware

type rateLimiter struct {
	mu     sync.Mutex
	max    int
	window time.Duration
	hits   map[string][]time.Time
}

func newRateLimiter(max int, window time.Duration) *rateLimiter {
	return &rateLimiter{max: max, window: window, hits: map[string][]time.Time{}}
}

func (l *rateLimiter) allow(key string) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := time.Now()
	recent := l.hits[key][:0]
	for _, t := range l.hits[key] {
		if now.Sub(t) < l.window {
			recent = append(recent, t)
		}
	}
	if len(recent) >= l.max {
		l.hits[key] = recent
		return false
	}
	l.hits[key] = append(recent, now)
	return true
}

func logRequests(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		next.ServeHTTP(w, r)
		if strings.HasPrefix(r.URL.Path, "/api/") || strings.HasPrefix(r.URL.Path, "/v1/") {
			slog.Debug("http", "method", r.Method, "path", r.URL.Path, "dur", time.Since(start))
		}
	})
}
