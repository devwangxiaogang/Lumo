package main

import (
	"context"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

const accountBase = "/providers/account/v1/"
const accountSchema = `
CREATE TABLE IF NOT EXISTS members (
 name TEXT PRIMARY KEY, salt BLOB NOT NULL, verifier BLOB NOT NULL, expires INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS member_sessions (
 digest BLOB PRIMARY KEY, member TEXT NOT NULL REFERENCES members(name), device TEXT NOT NULL REFERENCES devices(id), until INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS member_session_owner ON member_sessions(member,device);
CREATE TABLE IF NOT EXISTS member_devices (
 member TEXT PRIMARY KEY REFERENCES members(name), device TEXT NOT NULL UNIQUE REFERENCES devices(id));
CREATE TABLE IF NOT EXISTS billing_exempt (
 device TEXT PRIMARY KEY REFERENCES devices(id), digest BLOB NOT NULL UNIQUE);
CREATE TABLE IF NOT EXISTS play_accounts (
 member TEXT PRIMARY KEY REFERENCES members(name), account_id TEXT NOT NULL UNIQUE);
CREATE TABLE IF NOT EXISTS play_receipts (
 digest BLOB PRIMARY KEY, member TEXT NOT NULL REFERENCES members(name), payload BLOB NOT NULL,
 expires INTEGER NOT NULL, checked INTEGER NOT NULL, state TEXT NOT NULL, replaced INTEGER NOT NULL DEFAULT 0);
CREATE INDEX IF NOT EXISTS play_owner ON play_receipts(member, checked);
CREATE TABLE IF NOT EXISTS study_cards (
 id INTEGER PRIMARY KEY, member TEXT NOT NULL REFERENCES members(name), stamp BLOB NOT NULL,
 payload BLOB NOT NULL, UNIQUE(member, stamp));`

var memberName = regexp.MustCompile("^[a-z0-9][a-z0-9_]{3,31}$")

type memberRequest struct {
	Name          string     `json:"name"`
	Password      string     `json:"password"`
	PurchaseToken string     `json:"purchaseToken"`
	Card          *studyCard `json:"card"`
	ID            int64      `json:"id"`
}
type studyCard struct {
	ID     int64  `json:"id,omitempty"`
	Source string `json:"source"`
	Target string `json:"target"`
	Lang   string `json:"lang"`
}
type authWindow struct {
	start    time.Time
	attempts int
}
type accountService struct {
	store    *store
	play     playPublisher
	managed  bool
	mu       sync.Mutex
	attempts map[string]authWindow
	busy     chan struct{}
}

func newAccounts(s *store, play playPublisher) *accountService {
	return &accountService{store: s, play: play, attempts: make(map[string]authWindow), busy: make(chan struct{}, 1)}
}

func (a *accountService) allowAuth(deviceID string) bool {
	a.mu.Lock()
	defer a.mu.Unlock()
	now := time.Now()
	w := a.attempts[deviceID]
	if now.Sub(w.start) >= time.Minute {
		w = authWindow{start: now}
	}
	if w.attempts >= 8 {
		return false
	}
	w.attempts++
	a.attempts[deviceID] = w
	return true
}

func accountJSON(w http.ResponseWriter, data any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(data)
}
func sessionDigest(token string) []byte {
	sum := sha256.Sum256([]byte(token))
	return sum[:]
}
func (a *accountService) authenticate(ctx context.Context, d device, form memberRequest, register bool) (string, error) {
	db := a.store.db
	salt := make([]byte, 16)
	rand.Read(salt)
	var expected []byte
	var missing bool
	if !register {
		e := db.QueryRowContext(ctx, "SELECT salt,verifier FROM members WHERE name=?", form.Name).Scan(&salt, &expected)
		missing = errors.Is(e, sql.ErrNoRows)
		if e != nil && !missing {
			return "", e
		}
	}
	hash, err := pbkdf2.Key(sha256.New, form.Password, salt, 600000, 32)
	if err != nil {
		return "", err
	}
	if !register && (missing || subtle.ConstantTimeCompare(hash, expected) != 1) {
		return "", errMissing
	}
	raw := make([]byte, 32)
	rand.Read(raw)
	token := base64.RawURLEncoding.EncodeToString(raw)
	tx, e := db.BeginTx(ctx, nil)
	if e != nil {
		return "", e
	}
	defer tx.Rollback()
	if register {
		if _, e = tx.ExecContext(ctx, "INSERT INTO members(name,salt,verifier) VALUES(?,?,?)", form.Name, salt, hash); e != nil {
			return "", errMissing
		}
	}
	now := time.Now().Unix()
	if d.id == "" {
		d.id, e = ensureVirtualDevice(ctx, tx, form.Name)
		if e != nil {
			return "", e
		}
	}
	if _, e = tx.ExecContext(ctx, "DELETE FROM member_sessions WHERE until<=?", now); e != nil {
		return "", e
	}
	// Keep up to five independent sign-ins. One phone logging in cannot kick out all the others.
	if _, e = tx.ExecContext(ctx, `DELETE FROM member_sessions WHERE member=? AND device=? AND digest NOT IN
      (SELECT digest FROM member_sessions WHERE member=? AND device=? ORDER BY until DESC,rowid DESC LIMIT 4)`, form.Name, d.id, form.Name, d.id); e != nil {
		return "", e
	}
	if _, e = tx.ExecContext(ctx, "INSERT INTO member_sessions VALUES(?,?,?,?)", sessionDigest(token), form.Name, d.id, now+30*86400); e != nil {
		return "", e
	}
	return token, tx.Commit()
}

func (a *accountService) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	op := strings.TrimPrefix(r.URL.Path, accountBase)
	if r.URL.RawPath != "" || strings.Contains(op, "/") {
		http.NotFound(w, r)
		return
	}
	if r.Method != http.MethodPost || r.URL.RawQuery != "" {
		http.NotFound(w, r)
		return
	}
	ctx := r.Context()
	token := tokenFrom(r)
	publicAuth := a.managed && (op == "register" || op == "login") && len(r.Header.Values("Authorization")) == 0 && len(r.Header.Values("X-Goog-Api-Key")) == 0
	var d device
	var e error
	if !publicAuth {
		d, e = a.store.device(ctx, token)
		if e != nil {
			authError(w, e)
			return
		}
		if op == "access" {
			accountJSON(w, map[string]bool{"exempt": a.exempt(ctx, d)})
			return
		}
		if d.member != "" && (op == "login" || op == "register") {
			respondError(w, 403, "sign out first")
			return
		}
	}
	raw, e := io.ReadAll(http.MaxBytesReader(w, r.Body, 16<<10))
	media, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type"))
	var req memberRequest
	if e != nil || media != "application/json" || !utf8.Valid(raw) || !decodeStrict(raw, &req) {
		respondError(w, 400, "invalid account request")
		return
	}
	if op == "register" || op == "login" {
		req.Name = strings.ToLower(strings.TrimSpace(req.Name))
		if !memberName.MatchString(req.Name) || utf8.RuneCountInString(req.Password) < 10 || len(req.Password) > 256 {
			respondError(w, 400, "invalid credentials format")
			return
		}
		if !a.allowAuth(d.id) {
			respondError(w, 429, "try later")
			return
		}
		select {
		case a.busy <- struct{}{}:
			defer func() { <-a.busy }()
		default:
			respondError(w, 429, "try later")
			return
		}
		token, err := a.authenticate(ctx, d, req, op == "register")
		if err != nil {
			respondError(w, 403, "account unavailable")
			return
		}
		accountJSON(w, map[string]string{"session": token, "name": req.Name})
		return
	}
	values := r.Header.Values("X-Lumo-Session")
	if len(values) != 1 || len(values[0]) != 43 || (d.member != "" && "lumo_"+values[0] != token) {
		respondError(w, 401, "login required")
		return
	}
	digest := sessionDigest(values[0])
	now := time.Now().Unix()
	var name string
	db := a.store.db
	e = db.QueryRowContext(ctx, `SELECT member FROM member_sessions
    WHERE digest=? AND device=? AND until>?`, digest, d.id, now).Scan(&name)
	if e != nil {
		respondError(w, 401, "login required")
		return
	}
	switch op {
	case "delete-account":
		if !a.allowAuth(d.id) {
			respondError(w, 429, "try later")
			return
		}
		select {
		case a.busy <- struct{}{}:
			defer func() { <-a.busy }()
		default:
			respondError(w, 429, "try later")
			return
		}
		if err := a.deleteMember(ctx, name, digest, req.Password); err != nil {
			if errors.Is(err, errMissing) {
				respondError(w, 403, "confirmation required")
			} else {
				respondError(w, 503, "could not close account")
			}
			return
		}
		accountJSON(w, map[string]bool{"ok": true})
	case "logout":
		if _, e = db.ExecContext(ctx, "DELETE FROM member_sessions WHERE digest=?", digest); e != nil {
			respondError(w, 500, "logout failed")
			return
		}
		accountJSON(w, map[string]bool{"ok": true})
	case "me", "verify":
		if op == "verify" {
			if a.play == nil || a.exempt(ctx, d) {
				respondError(w, 503, "billing is not configured")
				return
			}
			if !a.allowAuth("play:" + d.id) {
				respondError(w, 429, "try later")
				return
			}
			if err := a.verifyPurchase(ctx, name, req.PurchaseToken); err != nil {
				if errors.Is(err, errMissing) {
					respondError(w, 403, "purchase not eligible")
				} else {
					respondError(w, 503, "cannot verify purchase")
				}
				return
			}
		}
		status, err := a.statusForDevice(ctx, d, name)
		if err != nil {
			respondError(w, 503, "could not refresh account")
			return
		}
		accountJSON(w, status)
	case "cards", "save", "remove":
		if op == "save" {
			status, err := a.statusForDevice(ctx, d, name)
			if err != nil {
				respondError(w, 503, "cannot refresh")
				return
			}
			if !status.Plus {
				respondError(w, 403, "membership required")
				return
			}
		}
		if e = a.cards(ctx, w, op, name, req); e != nil {
			respondError(w, 400, "card unavailable")
		}
	default:
		http.NotFound(w, r)
	}
}

// Only the selected bilingual pair is sent. Never import local history as a side effect of login.
func (a *accountService) cards(ctx context.Context, w http.ResponseWriter, op, name string, req memberRequest) error {
	db := a.store.db
	box := a.store.aead
	aad := []byte("lumo-card-v1/" + name)
	if op == "save" {
		card := req.Card
		if card == nil || len(card.Source) > 2048 || len(card.Target) > 2048 || len(card.Lang) > 24 ||
			strings.TrimSpace(card.Source) == "" || strings.TrimSpace(card.Target) == "" {
			return errMissing
		}
		card.ID = 0
		data, e := json.Marshal(card)
		if e != nil {
			return e
		}
		nonce := make([]byte, box.NonceSize())
		rand.Read(nonce)
		sealed := box.Seal(nonce, nonce, data, aad)
		stamp := sha256.Sum256(append(aad, data...))
		_, e = db.ExecContext(ctx, `INSERT INTO study_cards(member,stamp,payload)
        SELECT ?,?,? WHERE (SELECT count(*) FROM study_cards WHERE member=?)<100
        ON CONFLICT DO NOTHING`, name, stamp[:], sealed, name)
		if e != nil {
			return e
		}
		var exists int
		if e = db.QueryRowContext(ctx, "SELECT 1 FROM study_cards WHERE member=? AND stamp=?", name, stamp[:]).Scan(&exists); e != nil {
			return e
		}
	} else if op == "remove" {
		if _, e := db.ExecContext(ctx, "DELETE FROM study_cards WHERE id=? AND member=?", req.ID, name); e != nil {
			return e
		}
	}
	rows, e := db.QueryContext(ctx, "SELECT id,payload FROM study_cards WHERE member=? ORDER BY id DESC LIMIT 100", name)
	if e != nil {
		return e
	}
	defer rows.Close()
	result := []studyCard{}
	for rows.Next() {
		var payload []byte
		var id int64
		if e = rows.Scan(&id, &payload); e != nil || len(payload) <= box.NonceSize() {
			return errMissing
		}
		plain, e := box.Open(nil, payload[:box.NonceSize()], payload[box.NonceSize():], aad)
		if e != nil {
			return e
		}
		var card studyCard
		if e = json.Unmarshal(plain, &card); e != nil {
			return e
		}
		card.ID = id
		result = append(result, card)
	}
	if e = rows.Err(); e != nil {
		return e
	}
	accountJSON(w, map[string]any{"cards": result})
	return nil
}

// The session identifies the owner. Confirm the password before deleting cloud data.
func (a *accountService) deleteMember(ctx context.Context, name string, session []byte, password string) error {
	db := a.store.db
	var salt, expected []byte
	if e := db.QueryRowContext(ctx, "SELECT salt,verifier FROM members WHERE name=?", name).Scan(&salt, &expected); e != nil {
		return e
	}
	actual, e := pbkdf2.Key(sha256.New, password, salt, 600000, 32)
	if e != nil || subtle.ConstantTimeCompare(expected, actual) != 1 {
		return errMissing
	}
	tx, e := db.BeginTx(ctx, nil)
	if e != nil {
		return e
	}
	defer tx.Rollback()
	var valid int
	if e = tx.QueryRowContext(ctx, "SELECT 1 FROM member_sessions WHERE digest=? AND member=? AND until>?", session, name, time.Now().Unix()).Scan(&valid); e != nil {
		return errMissing
	}
	for _, query := range []string{
		"DELETE FROM play_receipts WHERE member=?",
		"DELETE FROM play_accounts WHERE member=?",
		"DELETE FROM study_cards WHERE member=?",
		"DELETE FROM member_sessions WHERE member=?",
		"UPDATE devices SET revoked=1 WHERE id IN (SELECT device FROM member_devices WHERE member=?)",
		"DELETE FROM member_devices WHERE member=?",
		"DELETE FROM members WHERE name=?",
	} {
		if _, e = tx.ExecContext(ctx, query, name); e != nil {
			return e
		}
	}
	return tx.Commit()
}
