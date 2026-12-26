package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

var identifier = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`)
var modelID = regexp.MustCompile(`^[A-Za-z0-9~][A-Za-z0-9_./:@~-]{0,179}$`)
var providerIDs = map[string]bool{"deepseek": true, "gemini": true, "doubao": true, "openai": true, "custom": true, "free": true, "speech": true}

const allProviderModels = "*"
const freeProviderRoot = "https://ai-gateway.kilo.ai/api/v1"
const speechRoot = "https://openspeech.bytedance.com"

var officialProviderRoots = map[string]string{
	"deepseek": "https://api.deepseek.com/v1",
	"gemini":   "https://generativelanguage.googleapis.com/v1",
	"doubao":   "https://ark.cn-beijing.volces.com/api/v3",
	"openai":   "https://api.openai.com/v1",
	"free":     freeProviderRoot,
	"speech":   speechRoot,
}
var errQuota = errors.New("request allowance exceeded")
var errMissing = errors.New("not configured or revoked")

type store struct {
	db   *sql.DB
	aead cipher.AEAD
}

type provider struct {
	id, base, key string
	models        []string
}
type device struct {
	member                 string
	exempt                 bool
	id                     string
	providers, modelScopes []string
	rpm, daily, parallel   int
}

// Match only server-configured authenticated device(s) (comma-separated).
// Keep accounting, revocation, protocol bounds and the shared server capacity in effect.
func (d device) unlimitedUsage() bool {
	if d.id == "" {
		return false
	}
	raw := os.Getenv("LUMO_UNLIMITED_DEVICE")
	if raw == "" {
		return false
	}
	for _, entry := range strings.Split(raw, ",") {
		if strings.TrimSpace(entry) == d.id {
			return true
		}
	}
	return false
}

func createMaster(dir string) error {
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	if err := ensurePrivate(dir, true); err != nil {
		return err
	}
	path := filepath.Join(dir, "master.key")
	f, err := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	defer f.Close()
	key := make([]byte, 32)
	if _, err = io.ReadFull(rand.Reader, key); err == nil {
		_, err = f.Write(key)
	}
	if err == nil {
		err = f.Sync()
	}
	if err != nil {
		_ = os.Remove(path)
	}
	return err
}
func ensurePrivate(path string, dir bool) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if (dir && !info.IsDir()) || (!dir && !info.Mode().IsRegular()) || info.Mode().Perm()&0077 != 0 {
		return fmt.Errorf("insecure filesystem path: %s", path)
	}
	return nil
}
func openStore(dir string) (*store, error) {
	if err := ensurePrivate(dir, true); err != nil {
		return nil, err
	}
	master := filepath.Join(dir, "master.key")
	if err := ensurePrivate(master, false); err != nil {
		return nil, err
	}
	key, err := os.ReadFile(master)
	if err != nil {
		return nil, err
	}
	defer clear(key)
	if len(key) != 32 {
		return nil, errors.New("invalid master key")
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	aead, err := cipher.NewGCM(block)
	if err != nil {
		return nil, err
	}
	path := filepath.Join(dir, "gateway.db")
	f, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err == nil {
		_ = f.Close()
	} else if !errors.Is(err, os.ErrExist) {
		return nil, err
	}
	if err := ensurePrivate(path, false); err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1)
	db.SetMaxIdleConns(1)
	_, err = db.Exec(`PRAGMA busy_timeout=5000;
 PRAGMA journal_mode=WAL;
 PRAGMA foreign_keys=ON;
 CREATE TABLE IF NOT EXISTS providers (id TEXT PRIMARY KEY, base TEXT NOT NULL, nonce BLOB NOT NULL, secret BLOB NOT NULL, models TEXT NOT NULL);
 CREATE TABLE IF NOT EXISTS devices (id TEXT PRIMARY KEY, token_hash BLOB NOT NULL UNIQUE, providers TEXT NOT NULL, model_scopes TEXT NOT NULL DEFAULT '', rpm INT NOT NULL, daily INT NOT NULL, parallel INT NOT NULL, revoked INT NOT NULL DEFAULT 0);
 CREATE TABLE IF NOT EXISTS quota (device TEXT PRIMARY KEY REFERENCES devices(id), minute INT NOT NULL, minute_calls INT NOT NULL);
 CREATE TABLE IF NOT EXISTS usage_day (device TEXT NOT NULL REFERENCES devices(id), day INT NOT NULL, requests INT NOT NULL, bytes INT NOT NULL DEFAULT 0, successes INT NOT NULL DEFAULT 0, PRIMARY KEY(device,day));
 CREATE TABLE IF NOT EXISTS usage_provider_day (device TEXT NOT NULL REFERENCES devices(id), provider TEXT NOT NULL, day INT NOT NULL, requests INT NOT NULL, bytes INT NOT NULL DEFAULT 0, successes INT NOT NULL DEFAULT 0, PRIMARY KEY(device,provider,day));
 CREATE TABLE IF NOT EXISTS speech_day (device TEXT NOT NULL REFERENCES devices(id), day INT NOT NULL, tts_chars INT NOT NULL DEFAULT 0, asr_seconds INT NOT NULL DEFAULT 0, tts_requests INT NOT NULL DEFAULT 0, asr_requests INT NOT NULL DEFAULT 0, PRIMARY KEY(device,day));
 CREATE TABLE IF NOT EXISTS speech_live_day (device TEXT NOT NULL REFERENCES devices(id), day INT NOT NULL, reserved_seconds INT NOT NULL DEFAULT 0, ast_requests INT NOT NULL DEFAULT 0, realtime_requests INT NOT NULL DEFAULT 0, PRIMARY KEY(device,day));
 CREATE TABLE IF NOT EXISTS speech_diagnostic (capability TEXT PRIMARY KEY, at INT NOT NULL, resource TEXT NOT NULL, auth_mode TEXT NOT NULL, http_status INT NOT NULL, provider_code INT NOT NULL, log_id TEXT NOT NULL);` + accountSchema)
	if err != nil {
		_ = db.Close()
		return nil, err
	}
	return &store{db: db, aead: aead}, nil
}
func parseCSV(raw string, valid func(string) bool) ([]string, error) {
	out := []string{}
	seen := map[string]bool{}
	for _, part := range strings.Split(raw, ",") {
		s := strings.TrimSpace(part)
		if !valid(s) || seen[s] {
			return nil, errors.New("invalid or repeated allowlist item")
		}
		seen[s] = true
		out = append(out, s)
	}
	if len(out) > 100 {
		return nil, errors.New("allowlist too large")
	}
	return out, nil
}
func contains(values []string, want string) bool {
	for _, v := range values {
		if v == want {
			return true
		}
	}
	return false
}

// An omitted field is distinct from an explicit "*": omission preserves an existing
// provider's settings and defaults to all only when creating a new provider.
func parseProviderModels(raw string) ([]string, error) {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return nil, nil
	}
	if raw == allProviderModels {
		return []string{allProviderModels}, nil
	}
	return parseCSV(raw, modelID.MatchString)
}
func validateProviderModels(models []string) error {
	if len(models) == 1 && models[0] == allProviderModels {
		return nil
	}
	if len(models) == 0 || len(models) > 100 {
		return errors.New("invalid provider model policy")
	}
	seen := map[string]bool{}
	for _, id := range models {
		if !modelID.MatchString(id) || seen[id] {
			return errors.New("invalid provider model policy")
		}
		seen[id] = true
	}
	return nil
}
func (p provider) allowsModel(id string) bool {
	if !modelID.MatchString(id) || (p.id == "free" && !explicitFreeID(id)) {
		return false
	}
	if contains(p.models, allProviderModels) {
		return len(p.models) == 1
	}
	return contains(p.models, id)
}
func normalizeBase(raw string) (string, error) {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || u.Scheme != "https" || u.User != nil || u.Hostname() == "" || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || u.Opaque != "" || u.RawPath != "" || (u.Port() != "" && u.Port() != "443") {
		return "", errors.New("HTTPS provider root with no credentials, query or fragment required")
	}
	if !strings.Contains(u.Hostname(), ".") || strings.HasSuffix(strings.ToLower(u.Hostname()), ".local") || net.ParseIP(u.Hostname()) != nil {
		return "", errors.New("public DNS provider hostname required")
	}
	if strings.Contains(u.Path, "//") || strings.Contains(u.Path, "..") || strings.Contains(u.Path, "\\") {
		return "", errors.New("invalid provider root")
	}
	u.Path = strings.TrimRight(u.Path, "/")
	return u.String(), nil
}
func (s *store) setProvider(ctx context.Context, id, base, key string, models []string) error {
	if !providerIDs[id] || (id != "free" && len(key) < 1) || len(key) > 4096 || strings.ContainsAny(key, "\r\n\t ") || (id == "free" && key != "") {
		return errors.New("invalid provider or key")
	}
	// Resolve defaults and update inside one transaction. No migration changes pre-existing
	// explicit lists or custom roots, and a key rotation omitting either field preserves it.
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var oldBase, oldModels string
	err = tx.QueryRowContext(ctx, `SELECT base,models FROM providers WHERE id=?`, id).Scan(&oldBase, &oldModels)
	existing := err == nil
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	if strings.TrimSpace(base) == "" {
		if existing {
			base = oldBase
		} else {
			base = officialProviderRoots[id]
		}
	}
	if models == nil {
		if existing {
			models = strings.Split(oldModels, ",")
		} else {
			models = []string{allProviderModels}
		}
	}
	if err = validateProviderModels(models); err != nil {
		return err
	}
	if id == "free" && !contains(models, allProviderModels) {
		for _, model := range models {
			if !explicitFreeID(model) {
				return errors.New("free allowlist requires explicitly named free models")
			}
		}
	}
	base, err = normalizeBase(base)
	if err != nil {
		return err
	}
	if id == "speech" && (base != speechRoot || !validSpeechEncoded(key) || !validSpeechModels(models)) {
		return errors.New("invalid speech credential, root or capabilities")
	}
	if id == "free" && base != freeProviderRoot {
		return errors.New("free provider requires the official anonymous Kilo root")
	}
	nonce := make([]byte, s.aead.NonceSize())
	if _, err = io.ReadFull(rand.Reader, nonce); err != nil {
		return err
	}
	ciphertext := s.aead.Seal(nil, nonce, []byte(key), []byte(id+"\x00"+base))
	if _, err = tx.ExecContext(ctx, `INSERT INTO providers(id,base,nonce,secret,models) VALUES(?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET base=excluded.base,nonce=excluded.nonce,secret=excluded.secret,models=excluded.models`, id, base, nonce, ciphertext, strings.Join(models, ",")); err != nil {
		return err
	}
	return tx.Commit()
}
func (s *store) provider(ctx context.Context, id string) (provider, error) {
	p := provider{id: id}
	var nonce, ct []byte
	var models string
	err := s.db.QueryRowContext(ctx, `SELECT base,nonce,secret,models FROM providers WHERE id=?`, id).Scan(&p.base, &nonce, &ct, &models)
	if errors.Is(err, sql.ErrNoRows) {
		return p, errMissing
	}
	if err != nil {
		return p, err
	}
	if len(nonce) != s.aead.NonceSize() {
		return p, errors.New("invalid encrypted key")
	}
	plain, err := s.aead.Open(nil, nonce, ct, []byte(id+"\x00"+p.base))
	if err != nil {
		return p, errors.New("cannot decrypt provider key")
	}
	defer clear(plain)
	p.key = string(plain)
	if id == "speech" && (p.base != speechRoot || !validSpeechEncoded(p.key)) {
		return provider{id: id}, errors.New("invalid speech provider")
	}
	if id == "free" && (p.key != "" || p.base != freeProviderRoot) {
		return provider{id: id}, errors.New("invalid anonymous free provider configuration")
	}
	p.models = strings.Split(models, ",")
	if err = validateProviderModels(p.models); err != nil {
		return provider{id: id}, err
	}
	return p, nil
}
func (d device) allowsModel(p, m string) bool {
	return len(d.modelScopes) == 0 || contains(d.modelScopes, p+":"+m)
}
func validateScope(raw string) bool {
	p, m, ok := strings.Cut(raw, ":")
	return ok && providerIDs[p] && modelID.MatchString(m)
}
func (s *store) newDevice(ctx context.Context, d device) (string, error) {
	if !identifier.MatchString(d.id) || len(d.providers) == 0 || d.rpm < 1 || d.rpm > 120 || d.daily < 1 || d.daily > 10000 || d.parallel < 1 || d.parallel > 4 {
		return "", errors.New("invalid device quota or name")
	}
	for _, scope := range d.modelScopes {
		p, _, _ := strings.Cut(scope, ":")
		if !validateScope(scope) || !contains(d.providers, p) {
			return "", errors.New("model scope must match allowed provider")
		}
	}
	secret := make([]byte, 32)
	if _, err := io.ReadFull(rand.Reader, secret); err != nil {
		return "", err
	}
	token := "lumo_" + base64.RawURLEncoding.EncodeToString(secret)
	clear(secret)
	digest := sha256.Sum256([]byte(token))
	_, err := s.db.ExecContext(ctx, `INSERT INTO devices(id,token_hash,providers,model_scopes,rpm,daily,parallel) VALUES(?,?,?,?,?,?,?)`, d.id, digest[:], strings.Join(d.providers, ","), strings.Join(d.modelScopes, ","), d.rpm, d.daily, d.parallel)
	if err != nil {
		return "", err
	}
	return token, nil
}
func validToken(t string) bool {
	if !strings.HasPrefix(t, "lumo_") || len(t) != 48 {
		return false
	}
	b, e := base64.RawURLEncoding.DecodeString(t[5:])
	return e == nil && len(b) == 32
}
func (s *store) device(ctx context.Context, token string) (device, error) {
	if !validToken(token) {
		return device{}, errMissing
	}
	digest := sha256.Sum256([]byte(token))
	var d device
	var providers, scopes string
	err := s.db.QueryRowContext(ctx, `SELECT id,providers,model_scopes,rpm,daily,parallel FROM devices WHERE token_hash=? AND revoked=0`, digest[:]).Scan(&d.id, &providers, &scopes, &d.rpm, &d.daily, &d.parallel)
	if errors.Is(err, sql.ErrNoRows) {
		// Subscription clients get a scoped session. A private device token can
		// never be synthesized from an account session, even on the owner phone.
		err = s.db.QueryRowContext(ctx, `SELECT d.id,d.providers,d.model_scopes,d.rpm,d.daily,d.parallel,m.member
            FROM member_sessions m JOIN member_devices v ON m.member=v.member AND m.device=v.device
            JOIN devices d ON v.device=d.id WHERE m.digest=? AND m.until>? AND d.revoked=0`,
			sessionDigest(token[5:]), time.Now().Unix()).Scan(&d.id, &providers, &scopes, &d.rpm, &d.daily, &d.parallel, &d.member)
	} else if err == nil {
		var match int
		err = s.db.QueryRowContext(ctx, "SELECT EXISTS(SELECT 1 FROM billing_exempt WHERE device=? AND digest=?)", d.id, digest[:]).Scan(&match)
		d.exempt = match == 1
	}
	if errors.Is(err, sql.ErrNoRows) {
		return d, errMissing
	}
	if err != nil {
		return d, err
	}
	d.providers = strings.Split(providers, ",")
	if scopes != "" {
		d.modelScopes = strings.Split(scopes, ",")
	}
	return d, nil
}
func (s *store) revoke(ctx context.Context, id string) error {
	r, err := s.db.ExecContext(ctx, `UPDATE devices SET revoked=1 WHERE id=?`, id)
	if err != nil {
		return err
	}
	n, err := r.RowsAffected()
	if err == nil && n == 0 {
		return errMissing
	}
	return err
}

// Grant only free access, retaining the device token and all its existing quotas.
// A scoped device must be recreated explicitly rather than accidentally widened.
func (s *store) grantFree(ctx context.Context, id string) error {
	return s.grantUnscoped(ctx, id, "free")
}
func (s *store) grantSpeech(ctx context.Context, id string) error {
	return s.grantUnscoped(ctx, id, "speech")
}
func (s *store) grantUnscoped(ctx context.Context, id, route string) error {
	if !identifier.MatchString(id) {
		return errors.New("invalid device name")
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var providers, scopes string
	err = tx.QueryRowContext(ctx, "SELECT providers,model_scopes FROM devices WHERE id=? AND revoked=0", id).Scan(&providers, &scopes)
	if errors.Is(err, sql.ErrNoRows) {
		return errMissing
	}
	if err != nil {
		return err
	}
	if contains(strings.Split(providers, ","), route) {
		return tx.Commit()
	}
	if scopes != "" {
		return errors.New("explicit model-scoped device requires explicit capability scopes")
	}
	_, err = tx.ExecContext(ctx, "UPDATE devices SET providers=? WHERE id=? AND revoked=0", providers+","+route, id)
	if err != nil {
		return err
	}
	return tx.Commit()
}
func (s *store) reserve(ctx context.Context, d device, now time.Time, routeProvider ...string) error {
	minute, day := now.Unix()/60, now.Unix()/86400
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var active int
	if err = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM devices WHERE id=? AND revoked=0`, d.id).Scan(&active); err != nil {
		return err
	}
	if active != 1 {
		return errMissing
	}
	var oldMin int64
	var minCalls, dayCalls int
	err = tx.QueryRowContext(ctx, `SELECT minute,minute_calls FROM quota WHERE device=?`, d.id).Scan(&oldMin, &minCalls)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	if oldMin != minute {
		minCalls = 0
	}
	err = tx.QueryRowContext(ctx, `SELECT requests FROM usage_day WHERE device=? AND day=?`, d.id, day).Scan(&dayCalls)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	if !d.unlimitedUsage() && (minCalls >= d.rpm || dayCalls >= d.daily) {
		return errQuota
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO quota(device,minute,minute_calls) VALUES(?,?,?) ON CONFLICT(device) DO UPDATE SET minute=excluded.minute,minute_calls=excluded.minute_calls`, d.id, minute, minCalls+1)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `INSERT INTO usage_day(device,day,requests) VALUES(?,?,1) ON CONFLICT(device,day) DO UPDATE SET requests=requests+1`, d.id, day)
	if err != nil {
		return err
	}
	if len(routeProvider) == 1 && providerIDs[routeProvider[0]] {
		_, err = tx.ExecContext(ctx, "INSERT INTO usage_provider_day(device,provider,day,requests) VALUES(?,?,?,1) ON CONFLICT(device,provider,day) DO UPDATE SET requests=requests+1", d.id, routeProvider[0], day)
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx, "DELETE FROM usage_provider_day WHERE day<?", day-31)
		if err != nil {
			return err
		}
	}
	_, err = tx.ExecContext(ctx, `DELETE FROM usage_day WHERE day<?`, day-31)
	if err != nil {
		return err
	}
	return tx.Commit()
}
func (s *store) record(ctx context.Context, d device, now time.Time, n int64, success bool, routeProvider ...string) {
	ok := 0
	if success {
		ok = 1
	}
	_, _ = s.db.ExecContext(ctx, `UPDATE usage_day SET bytes=bytes+?,successes=successes+? WHERE device=? AND day=?`, n, ok, d.id, now.Unix()/86400)
	if len(routeProvider) == 1 && providerIDs[routeProvider[0]] {
		_, _ = s.db.ExecContext(ctx, "UPDATE usage_provider_day SET bytes=bytes+?,successes=successes+? WHERE device=? AND provider=? AND day=?", n, ok, d.id, routeProvider[0], now.Unix()/86400)
	}
}
