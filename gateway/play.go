package main

import (
	"bytes"
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"
	"time"

	"github.com/google/uuid"
	"golang.org/x/oauth2"
	"golang.org/x/oauth2/google"
)

const (
	playPackage   = "com.yuguang.lumo"
	playProduct   = "lumo_plus"
	playPlan      = "monthly"
	publisherBase = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/" + playPackage + "/purchases/"
	playScope     = "https://www.googleapis.com/auth/androidpublisher"
)

type playPublisher interface {
	lookup(context.Context, string) (playSubscription, error)
	acknowledge(context.Context, string) error
}
type playItem struct {
	Product string    `json:"productId"`
	Expires time.Time `json:"expiryTime"`
	Offer   struct {
		Plan string `json:"basePlanId"`
	} `json:"offerDetails"`
}
type playSubscription struct {
	State           string `json:"subscriptionState"`
	Acknowledgement string `json:"acknowledgementState"`
	Linked          string `json:"linkedPurchaseToken"`
	Identity        struct {
		ID string `json:"obfuscatedExternalAccountId"`
	} `json:"externalAccountIdentifiers"`
	Items []playItem `json:"lineItems"`
}
type publisherClient struct{ http *http.Client }

func configuredPublisher() (playPublisher, error) {
	path := os.Getenv("LUMO_PLAY_SERVICE_ACCOUNT_FILE")
	if path == "" {
		return nil, nil
	}
	info, err := os.Stat(path)
	if err != nil || !info.Mode().IsRegular() || info.Mode().Perm()&0077 != 0 {
		return nil, errors.New("Play credential file must be private")
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, errors.New("cannot read Play credentials")
	}
	defer clear(data)
	config, err := google.JWTConfigFromJSON(data, playScope)
	if err != nil || config.TokenURL != "https://oauth2.googleapis.com/token" || config.Email == "" || len(config.PrivateKey) == 0 {
		return nil, errors.New("invalid Play service account")
	}
	transport := newHTTPClient()
	transport.Timeout = 10 * time.Second
	ctx := context.WithValue(context.Background(), oauth2.HTTPClient, transport)
	client := config.Client(ctx)
	client.Timeout = 15 * time.Second
	client.CheckRedirect = func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }
	return &publisherClient{client}, nil
}

func (p *publisherClient) request(ctx context.Context, method, path string, out any) error {
	var body io.Reader
	if method == http.MethodPost {
		body = strings.NewReader("{}")
	}
	req, err := http.NewRequestWithContext(ctx, method, publisherBase+path, body)
	if err != nil {
		return errMissing
	}
	req.Header.Set("Content-Type", "application/json")
	resp, e := p.http.Do(req)
	if e != nil {
		return errors.New("publisher unavailable")
	}
	defer resp.Body.Close()
	if resp.StatusCode == 404 || resp.StatusCode == 410 {
		return errMissing
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("publisher status %d", resp.StatusCode)
	}
	if out == nil {
		return nil
	}
	return json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(out)
}
func (p *publisherClient) lookup(ctx context.Context, token string) (playSubscription, error) {
	var s playSubscription
	e := p.request(ctx, http.MethodGet, "subscriptionsv2/tokens/"+url.PathEscape(token), &s)
	return s, e
}
func (p *publisherClient) acknowledge(ctx context.Context, token string) error {
	return p.request(ctx, http.MethodPost, "subscriptions/"+playProduct+"/tokens/"+url.PathEscape(token)+":acknowledge", nil)
}

type memberStatus struct {
	Exempt         bool   `json:"exempt"`
	Name           string `json:"name"`
	PlayID         string `json:"playId"`
	BillingEnabled bool   `json:"billingEnabled"`
	Plus           bool   `json:"plus"`
	Expires        int64  `json:"expires"`
	State          string `json:"state"`
}

func (a *accountService) playIdentity(ctx context.Context, name string) (string, error) {
	var id string
	if err := a.store.db.QueryRowContext(ctx, "SELECT account_id FROM play_accounts WHERE member=?", name).Scan(&id); err == nil {
		return id, nil
	} else if !errors.Is(err, sql.ErrNoRows) {
		return "", err
	}
	if _, e := a.store.db.ExecContext(ctx, "INSERT INTO play_accounts(member,account_id) VALUES(?,?) ON CONFLICT(member) DO NOTHING", name, uuid.NewString()); e != nil {
		return "", e
	}
	e := a.store.db.QueryRowContext(ctx, "SELECT account_id FROM play_accounts WHERE member=?", name).Scan(&id)
	return id, e
}

func playExpiry(s playSubscription, now time.Time) (time.Time, bool) {
	switch s.State {
	case "SUBSCRIPTION_STATE_ACTIVE", "SUBSCRIPTION_STATE_IN_GRACE_PERIOD", "SUBSCRIPTION_STATE_CANCELED":
	default:
		return time.Time{}, false
	}
	var expiry time.Time
	for _, item := range s.Items {
		if item.Product == playProduct && item.Offer.Plan == playPlan && item.Expires.After(expiry) {
			expiry = item.Expires
		}
	}
	return expiry, expiry.After(now)
}

// Google owns the expiry timestamp. A repeated purchase can never add time locally.
func (a *accountService) verifyPurchase(ctx context.Context, name, token string) error {
	if a.play == nil || len(token) < 8 || len(token) > 4096 || strings.ContainsAny(token, "/\\\r\n ") {
		return errMissing
	}
	account, e := a.playIdentity(ctx, name)
	if e != nil {
		return e
	}
	digest := sessionDigest(token)
	var owner string
	var replaced int
	e = a.store.db.QueryRowContext(ctx, "SELECT member,replaced FROM play_receipts WHERE digest=?", digest).Scan(&owner, &replaced)
	known := e == nil
	if e != nil && !errors.Is(e, sql.ErrNoRows) {
		return e
	}
	if known && (owner != name || replaced != 0) {
		return errMissing
	}
	purchase, e := a.play.lookup(ctx, token)
	if errors.Is(e, errMissing) && known {
		_, err := a.store.db.ExecContext(ctx, "UPDATE play_receipts SET expires=0,checked=?,state='UNAVAILABLE' WHERE digest=?", time.Now().Unix(), digest)
		return err
	}
	if e != nil {
		return e
	}
	if purchase.Identity.ID != account {
		return errMissing
	}
	now := time.Now()
	expiry, allowed := playExpiry(purchase, now)
	if !known && !allowed {
		return errMissing
	}
	if allowed && purchase.Acknowledgement != "ACKNOWLEDGEMENT_STATE_PENDING" && purchase.Acknowledgement != "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED" {
		return errMissing
	}
	until := int64(0)
	if allowed {
		until = expiry.Unix()
	}
	var linked []byte
	if allowed && purchase.Linked != "" {
		linked = sessionDigest(purchase.Linked)
		if bytes.Equal(linked, digest) {
			return errMissing
		}
	}
	box := a.store.aead
	nonce := make([]byte, box.NonceSize())
	rand.Read(nonce)
	sealed := box.Seal(nonce, nonce, []byte(token), []byte("play/"+name))
	tx, err := a.store.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	if linked != nil {
		// A replaced subscription must not be restored with the previous token.
		var old string
		err = tx.QueryRowContext(ctx, "SELECT member FROM play_receipts WHERE digest=?", linked).Scan(&old)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			return err
		}
		if old != "" && old != name {
			return errMissing
		}
		_, err = tx.ExecContext(ctx, `INSERT INTO play_receipts(digest,member,payload,expires,checked,state,replaced)
        VALUES(?,?,X'',0,?,'REPLACED',1) ON CONFLICT(digest) DO UPDATE SET expires=0,replaced=1,state='REPLACED',payload=X''`, linked, name, now.Unix())
		if err != nil {
			return err
		}
	}
	pending := allowed && purchase.Acknowledgement == "ACKNOWLEDGEMENT_STATE_PENDING"
	checked := now.Unix()
	if pending {
		checked = 0
	}
	result, err := tx.ExecContext(ctx, `INSERT INTO play_receipts(digest,member,payload,expires,checked,state)
    VALUES(?,?,?,?,?,?) ON CONFLICT(digest) DO UPDATE SET
    expires=excluded.expires,checked=excluded.checked,state=excluded.state
    WHERE play_receipts.member=excluded.member AND play_receipts.replaced=0`, digest, name, sealed, until, checked, purchase.State)
	if err != nil {
		return err
	}
	if n, _ := result.RowsAffected(); n != 1 {
		return errMissing
	}
	if err = tx.Commit(); err != nil {
		return err
	}
	if pending {
		if err = a.play.acknowledge(ctx, token); err != nil {
			return err
		}
		_, err = a.store.db.ExecContext(ctx, "UPDATE play_receipts SET checked=? WHERE digest=? AND checked=0", time.Now().Unix(), digest)
	}
	return err
}

// Revalidate active receipts on use and renew from Google even after local expiry.
func (a *accountService) membership(ctx context.Context, name string) (memberStatus, error) {
	st := memberStatus{Name: name, BillingEnabled: a.play != nil, State: "FREE"}
	id, e := a.playIdentity(ctx, name)
	if e != nil {
		return st, e
	}
	st.PlayID = id
	if a.play == nil {
		return st, nil
	}
	for attempt := 0; attempt < 2; attempt++ {
		var checked int64
		var sealed []byte
		e = a.store.db.QueryRowContext(ctx, `SELECT expires,checked,payload,state FROM play_receipts
        WHERE member=? AND replaced=0 ORDER BY expires DESC,checked DESC LIMIT 1`, name).Scan(&st.Expires, &checked, &sealed, &st.State)
		if errors.Is(e, sql.ErrNoRows) {
			return st, nil
		}
		if e != nil {
			return st, e
		}
		now := time.Now().Unix()
		if checked > 0 && now-checked < 300 && (st.Expires == 0 || st.Expires > now) {
			st.Plus = st.Expires > now
			return st, nil
		}
		if attempt > 0 {
			return st, errors.New("Play update pending")
		}
		box := a.store.aead
		if len(sealed) <= box.NonceSize() {
			return st, errMissing
		}
		token, e := box.Open(nil, sealed[:box.NonceSize()], sealed[box.NonceSize():], []byte("play/"+name))
		if e != nil {
			return st, e
		}
		if e = a.verifyPurchase(ctx, name, string(token)); e != nil {
			return st, e
		}
	}
	return st, errMissing
}
