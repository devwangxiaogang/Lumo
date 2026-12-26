package main

import (
	"context"
	"crypto/rand"
	"database/sql"
	"errors"
	"github.com/google/uuid"
	"os"
	"time"
)

// This is an explicit deployment option. A quota override never grants paid features.
func (a *accountService) configureAccess() error {
	a.managed = os.Getenv("LUMO_SUBSCRIPTIONS") == "on"
	id := os.Getenv("LUMO_EXEMPT_DEVICE")
	if id == "" {
		return nil
	}
	if !identifier.MatchString(id) {
		return errors.New("invalid exempt device ID")
	}
	// Pin the actual digest once. Do not replace the pin on rotation or reuse of a name.
	_, e := a.store.db.Exec(`INSERT INTO billing_exempt(device,digest)
    SELECT id,token_hash FROM devices WHERE id=? AND revoked=0 AND id NOT IN (SELECT device FROM member_devices)
    ON CONFLICT(device) DO NOTHING`, id)
	return e
}
func (a *accountService) exempt(_ context.Context, d device) bool {
	return d.exempt && d.member == "" && d.id != "" && d.id == os.Getenv("LUMO_EXEMPT_DEVICE")
}

func ensureVirtualDevice(ctx context.Context, tx *sql.Tx, name string) (string, error) {
	var id string
	e := tx.QueryRowContext(ctx, "SELECT device FROM member_devices WHERE member=?", name).Scan(&id)
	if e == nil {
		return id, nil
	}
	if !errors.Is(e, sql.ErrNoRows) {
		return "", e
	}
	id = "member-" + uuid.NewString()
	random := make([]byte, 32)
	rand.Read(random)
	// Independent limits remain in force. This row's random digest is never issued as a credential.
	_, e = tx.ExecContext(ctx, `INSERT INTO devices(id,token_hash,providers,model_scopes,rpm,daily,parallel)
 VALUES(?,?,'free,deepseek,doubao,speech','',12,120,2)`, id, random)
	if e != nil {
		return "", e
	}
	_, e = tx.ExecContext(ctx, "INSERT INTO member_devices(member,device) VALUES(?,?)", name, id)
	return id, e
}

func (a *accountService) statusForDevice(ctx context.Context, d device, name string) (memberStatus, error) {
	if a.exempt(ctx, d) {
		return memberStatus{Name: name, State: "DEVICE_EXEMPT", Plus: true, Exempt: true}, nil
	}
	return a.membership(ctx, name)
}

func (a *accountService) forInference(ctx context.Context, token string) (device, error) {
	d, e := a.store.device(ctx, token)
	if e != nil {
		return device{}, e
	}
	if a.exempt(ctx, d) || (!a.managed && d.member == "") {
		return d, nil
	}
	// Only the exact signed-in session can exercise that account's entitlement.
	if d.member != "" {
		status, e := a.membership(ctx, d.member)
		if e == nil && status.Plus && status.Expires > time.Now().Unix() {
			return d, nil
		}
	}
	if contains(d.providers, "free") {
		d.providers = []string{"free"}
	} else {
		d.providers = nil
	}
	return d, nil
}
