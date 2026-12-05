// Package store persists accounts, pairings and device data in SQLite (pure Go driver, no CGO).
// The server stores RAW telemetry only; habit statistics are computed by the clients.
package store

import (
	"context"
	"database/sql"
	_ "embed"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	_ "modernc.org/sqlite"
)

//go:embed schema.sql
var schema string

var ErrNotFound = errors.New("not found")

type Store struct{ db *sql.DB }

type User struct {
	ID        int64
	Email     string
	PwHash    string // empty for accounts created with Google only (no password login possible)
	GoogleSub string // Google account ID, empty if not linked
}

type Device struct {
	ID       string `json:"id"`
	OwnerID  int64  `json:"-"`
	Name     string `json:"name"`
	FW       string `json:"fw"`
	LastSeen int64  `json:"last_seen"`
	Online   bool   `json:"online"`
}

type Telemetry struct {
	TS       int64   `json:"ts"`
	BowlG    float64 `json:"bowl_g"`
	HopperMM int     `json:"hopper_mm"`
	VbatMV   int     `json:"vbat_mv"`
	Type     string  `json:"type"`
	Unsynced bool    `json:"unsynced"`
	Eco      bool    `json:"eco"`
}

type Event struct {
	TS     int64          `json:"ts"`
	Type   string         `json:"type"`
	Source string         `json:"source"`
	Data   map[string]any `json:"data"`
}

type PushTarget struct {
	Kind  string `json:"kind"` // fcm | ntfy | webpush | webhook
	Value string `json:"value"`
}

func Open(dataDir string) (*Store, error) {
	if err := os.MkdirAll(dataDir, 0o750); err != nil {
		return nil, err
	}
	dsn := "file:" + filepath.Join(dataDir, "petfeeder.db") +
		"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)&_pragma=foreign_keys(1)"
	db, err := sql.Open("sqlite", dsn)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1) // SQLite: one writer; plenty for a hobby-scale server
	if _, err := db.Exec(schema); err != nil {
		return nil, fmt.Errorf("migrate: %w", err)
	}
	if err := migrate(db); err != nil {
		return nil, fmt.Errorf("migrate: %w", err)
	}
	return &Store{db: db}, nil
}

// migrate applies changes that CREATE IF NOT EXISTS cannot express. Each step is idempotent.
func migrate(db *sql.DB) error {
	var n int
	if err := db.QueryRow(`SELECT COUNT(*) FROM pragma_table_info('users') WHERE name='google_sub'`).Scan(&n); err != nil {
		return err
	}
	if n == 0 { // Google sign-in: a stable Google account ID per user
		if _, err := db.Exec(`ALTER TABLE users ADD COLUMN google_sub TEXT`); err != nil {
			return err
		}
	}
	_, err := db.Exec(`CREATE UNIQUE INDEX IF NOT EXISTS users_google_sub ON users(google_sub) WHERE google_sub IS NOT NULL`)
	return err
}

func (s *Store) Close() error { return s.db.Close() }

// ------------------------------------------------------------------ users

func (s *Store) CreateUser(ctx context.Context, email, pwHash string) (int64, error) {
	res, err := s.db.ExecContext(ctx, `INSERT INTO users(email, pw_hash, created_at) VALUES(?,?,?)`,
		email, pwHash, time.Now().Unix())
	if err != nil {
		return 0, err
	}
	return res.LastInsertId()
}

func (s *Store) UserByEmail(ctx context.Context, email string) (User, error) {
	return s.oneUser(ctx, `WHERE email=?`, email)
}

func (s *Store) UserByGoogleSub(ctx context.Context, sub string) (User, error) {
	return s.oneUser(ctx, `WHERE google_sub=?`, sub)
}

func (s *Store) oneUser(ctx context.Context, where string, arg any) (User, error) {
	var u User
	err := s.db.QueryRowContext(ctx, `SELECT id, email, pw_hash, COALESCE(google_sub,'') FROM users `+where, arg).
		Scan(&u.ID, &u.Email, &u.PwHash, &u.GoogleSub)
	if errors.Is(err, sql.ErrNoRows) {
		return u, ErrNotFound
	}
	return u, err
}

// CreateGoogleUser makes an account that can only sign in with Google (empty password hash).
func (s *Store) CreateGoogleUser(ctx context.Context, email, sub string) (int64, error) {
	res, err := s.db.ExecContext(ctx, `INSERT INTO users(email, pw_hash, google_sub, created_at) VALUES(?,?,?,?)`,
		email, "", sub, time.Now().Unix())
	if err != nil {
		return 0, err
	}
	return res.LastInsertId()
}

// LinkGoogle attaches a Google account to an existing user.
func (s *Store) LinkGoogle(ctx context.Context, userID int64, sub string) error {
	_, err := s.db.ExecContext(ctx, `UPDATE users SET google_sub=? WHERE id=?`, sub, userID)
	return err
}

func (s *Store) CreateSession(ctx context.Context, tokenHash string, userID int64, ttl time.Duration) error {
	_, err := s.db.ExecContext(ctx, `INSERT INTO sessions(token_hash, user_id, expires_at) VALUES(?,?,?)`,
		tokenHash, userID, time.Now().Add(ttl).Unix())
	return err
}

func (s *Store) SessionUser(ctx context.Context, tokenHash string) (int64, error) {
	var uid int64
	err := s.db.QueryRowContext(ctx, `SELECT user_id FROM sessions WHERE token_hash=? AND expires_at>?`,
		tokenHash, time.Now().Unix()).Scan(&uid)
	if errors.Is(err, sql.ErrNoRows) {
		return 0, ErrNotFound
	}
	return uid, err
}

func (s *Store) DeleteSession(ctx context.Context, tokenHash string) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM sessions WHERE token_hash=?`, tokenHash)
	return err
}

// ----------------------------------------------------------- claims/devices

func (s *Store) CreateClaim(ctx context.Context, code string, userID int64, ttl time.Duration) (int64, error) {
	exp := time.Now().Add(ttl).Unix()
	_, err := s.db.ExecContext(ctx, `INSERT OR REPLACE INTO claims(code, user_id, expires_at) VALUES(?,?,?)`,
		code, userID, exp)
	return exp, err
}

// RedeemClaim consumes a valid code and creates/re-assigns the device to the code's owner.
func (s *Store) RedeemClaim(ctx context.Context, code, deviceID, fw, tokenHash string) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var uid int64
	err = tx.QueryRowContext(ctx, `SELECT user_id FROM claims WHERE code=? AND expires_at>?`, code, time.Now().Unix()).Scan(&uid)
	if errors.Is(err, sql.ErrNoRows) {
		return ErrNotFound
	} else if err != nil {
		return err
	}
	if _, err = tx.ExecContext(ctx, `DELETE FROM claims WHERE code=?`, code); err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO devices(id, owner_id, name, token_hash, fw, last_seen, created_at)
		VALUES(?,?,?,?,?,0,?)
		ON CONFLICT(id) DO UPDATE SET owner_id=excluded.owner_id, token_hash=excluded.token_hash, fw=excluded.fw`,
		deviceID, uid, deviceID, tokenHash, fw, time.Now().Unix())
	if err != nil {
		return err
	}
	return tx.Commit()
}

func (s *Store) DeviceByToken(ctx context.Context, tokenHash string) (Device, error) {
	var d Device
	err := s.db.QueryRowContext(ctx, `SELECT id, owner_id, name, fw, last_seen FROM devices WHERE token_hash=?`, tokenHash).
		Scan(&d.ID, &d.OwnerID, &d.Name, &d.FW, &d.LastSeen)
	if errors.Is(err, sql.ErrNoRows) {
		return d, ErrNotFound
	}
	return d, err
}

func (s *Store) DeviceForUser(ctx context.Context, id string, userID int64) (Device, error) {
	var d Device
	err := s.db.QueryRowContext(ctx, `SELECT id, owner_id, name, fw, last_seen FROM devices WHERE id=? AND owner_id=?`, id, userID).
		Scan(&d.ID, &d.OwnerID, &d.Name, &d.FW, &d.LastSeen)
	if errors.Is(err, sql.ErrNoRows) {
		return d, ErrNotFound
	}
	return d, err
}

func (s *Store) DevicesForUser(ctx context.Context, userID int64) ([]Device, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT id, owner_id, name, fw, last_seen FROM devices WHERE owner_id=? ORDER BY name`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Device{}
	for rows.Next() {
		var d Device
		if err := rows.Scan(&d.ID, &d.OwnerID, &d.Name, &d.FW, &d.LastSeen); err != nil {
			return nil, err
		}
		out = append(out, d)
	}
	return out, rows.Err()
}

func (s *Store) DeleteDevice(ctx context.Context, id string, userID int64) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM devices WHERE id=? AND owner_id=?`, id, userID)
	return err
}

func (s *Store) TouchDevice(ctx context.Context, id, fw string) error {
	_, err := s.db.ExecContext(ctx, `UPDATE devices SET last_seen=?, fw=COALESCE(NULLIF(?, ''), fw) WHERE id=?`,
		time.Now().Unix(), fw, id)
	return err
}

func (s *Store) SaveStatus(ctx context.Context, id string, statusJSON []byte) error {
	_, err := s.db.ExecContext(ctx, `INSERT INTO device_status(device_id, json, updated_at) VALUES(?,?,?)
		ON CONFLICT(device_id) DO UPDATE SET json=excluded.json, updated_at=excluded.updated_at`,
		id, string(statusJSON), time.Now().Unix())
	return err
}

func (s *Store) Status(ctx context.Context, id string) ([]byte, int64, error) {
	var js string
	var at int64
	err := s.db.QueryRowContext(ctx, `SELECT json, updated_at FROM device_status WHERE device_id=?`, id).Scan(&js, &at)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, 0, ErrNotFound
	}
	return []byte(js), at, err
}

// --------------------------------------------------------- telemetry/events

func (s *Store) InsertTelemetry(ctx context.Context, id string, recs []Telemetry) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	stmt, err := tx.PrepareContext(ctx, `INSERT OR IGNORE INTO telemetry(device_id, ts, bowl_mg, hopper_mm, vbat_mv, type, flags)
		VALUES(?,?,?,?,?,?,?)`)
	if err != nil {
		return err
	}
	defer stmt.Close()
	for _, r := range recs {
		flags := 0
		if r.Unsynced {
			flags |= 1
		}
		if r.Eco {
			flags |= 2
		}
		if _, err := stmt.ExecContext(ctx, id, r.TS, int64(r.BowlG*1000), r.HopperMM, r.VbatMV, r.Type, flags); err != nil {
			return err
		}
	}
	return tx.Commit()
}

func (s *Store) TelemetryRange(ctx context.Context, id string, from, to int64) ([]Telemetry, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT ts, bowl_mg, hopper_mm, vbat_mv, type, flags FROM telemetry
		WHERE device_id=? AND ts>=? AND ts<? ORDER BY ts LIMIT 20000`, id, from, to)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Telemetry{}
	for rows.Next() {
		var t Telemetry
		var mg int64
		var flags int
		if err := rows.Scan(&t.TS, &mg, &t.HopperMM, &t.VbatMV, &t.Type, &flags); err != nil {
			return nil, err
		}
		t.BowlG, t.Unsynced, t.Eco = float64(mg)/1000, flags&1 != 0, flags&2 != 0
		out = append(out, t)
	}
	return out, rows.Err()
}

func (s *Store) InsertEvent(ctx context.Context, id string, e Event, dataJSON []byte) error {
	_, err := s.db.ExecContext(ctx, `INSERT INTO events(device_id, ts, type, source, data) VALUES(?,?,?,?,?)`,
		id, e.TS, e.Type, e.Source, string(dataJSON))
	return err
}

func (s *Store) Events(ctx context.Context, id string, from int64, limit int) ([]Event, []string, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT ts, type, source, data FROM events WHERE device_id=? AND ts>=?
		ORDER BY ts DESC LIMIT ?`, id, from, limit)
	if err != nil {
		return nil, nil, err
	}
	defer rows.Close()
	var evs []Event
	var datas []string
	for rows.Next() {
		var e Event
		var data string
		if err := rows.Scan(&e.TS, &e.Type, &e.Source, &data); err != nil {
			return nil, nil, err
		}
		evs = append(evs, e)
		datas = append(datas, data)
	}
	return evs, datas, rows.Err()
}

// -------------------------------------------------------------------- push

func (s *Store) AddPushTarget(ctx context.Context, userID int64, t PushTarget) error {
	_, err := s.db.ExecContext(ctx, `INSERT OR IGNORE INTO push_targets(user_id, kind, value) VALUES(?,?,?)`,
		userID, t.Kind, t.Value)
	return err
}

func (s *Store) DeletePushTarget(ctx context.Context, userID int64, t PushTarget) error {
	_, err := s.db.ExecContext(ctx, `DELETE FROM push_targets WHERE user_id=? AND kind=? AND value=?`, userID, t.Kind, t.Value)
	return err
}

func (s *Store) PushTargets(ctx context.Context, userID int64) ([]PushTarget, error) {
	rows, err := s.db.QueryContext(ctx, `SELECT kind, value FROM push_targets WHERE user_id=?`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []PushTarget
	for rows.Next() {
		var t PushTarget
		if err := rows.Scan(&t.Kind, &t.Value); err != nil {
			return nil, err
		}
		out = append(out, t)
	}
	return out, rows.Err()
}

// --------------------------------------------------------------- retention

func (s *Store) Prune(ctx context.Context, retentionDays int) error {
	cut := time.Now().AddDate(0, 0, -retentionDays).Unix()
	if _, err := s.db.ExecContext(ctx, `DELETE FROM telemetry WHERE ts<?`, cut); err != nil {
		return err
	}
	if _, err := s.db.ExecContext(ctx, `DELETE FROM events WHERE ts<?`, cut); err != nil {
		return err
	}
	now := time.Now().Unix()
	if _, err := s.db.ExecContext(ctx, `DELETE FROM sessions WHERE expires_at<?`, now); err != nil {
		return err
	}
	_, err := s.db.ExecContext(ctx, `DELETE FROM claims WHERE expires_at<?`, now)
	return err
}
