package store

import (
	"context"
	"database/sql"
	"path/filepath"
	"testing"
)

// An existing database made before Google sign-in (no google_sub column) must upgrade in place.
func TestMigrateAddsGoogleSubToOldDatabase(t *testing.T) {
	dir := t.TempDir()
	old, err := sql.Open("sqlite", "file:"+filepath.Join(dir, "petfeeder.db"))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := old.Exec(`CREATE TABLE users (id INTEGER PRIMARY KEY, email TEXT NOT NULL UNIQUE COLLATE NOCASE,
		pw_hash TEXT NOT NULL, created_at INTEGER NOT NULL);
		INSERT INTO users(email, pw_hash, created_at) VALUES('old@example.com','x',1);`); err != nil {
		t.Fatal(err)
	}
	old.Close()

	for i := 0; i < 2; i++ { // opening twice proves the migration is idempotent
		st, err := Open(dir)
		if err != nil {
			t.Fatalf("open #%d: %v", i+1, err)
		}
		ctx := context.Background()
		u, err := st.UserByEmail(ctx, "old@example.com")
		if err != nil || (i == 0 && u.GoogleSub != "") {
			t.Fatalf("old user: %+v %v", u, err)
		}
		if i == 0 {
			if err := st.LinkGoogle(ctx, u.ID, "g-1"); err != nil {
				t.Fatal(err)
			}
		}
		if g, err := st.UserByGoogleSub(ctx, "g-1"); err != nil || g.ID != u.ID {
			t.Fatalf("by sub: %+v %v", g, err)
		}
		// Two users cannot share a Google account.
		if _, err := st.CreateGoogleUser(ctx, "other@example.com", "g-1"); err == nil {
			t.Fatal("duplicate google_sub accepted")
		}
		st.Close()
	}
}
