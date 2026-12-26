package main

import (
	"bytes"
	"context"
	"errors"
	"testing"
	"time"
)

type testPublisher struct {
	subscription playSubscription
	acked        int
	failAck      bool
}

func (p *testPublisher) lookup(ctx context.Context, token string) (playSubscription, error) {
	return p.subscription, nil
}
func (p *testPublisher) acknowledge(ctx context.Context, token string) error {
	if p.failAck {
		return errors.New("unavailable")
	}
	p.acked++
	p.subscription.Acknowledgement = "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED"
	return nil
}
func TestPlayStatesAndPlan(t *testing.T) {
	now := time.Now()
	item := playItem{Product: playProduct, Expires: now.Add(time.Hour)}
	item.Offer.Plan = playPlan
	for state, yes := range map[string]bool{"ACTIVE": true, "IN_GRACE_PERIOD": true, "CANCELED": true, "ON_HOLD": false, "PAUSED": false, "PENDING": false, "EXPIRED": false, "UNSPECIFIED": false} {
		v := playSubscription{State: "SUBSCRIPTION_STATE_" + state, Items: []playItem{item}}
		if _, ok := playExpiry(v, now); ok != yes {
			t.Fatal(state)
		}
		if _, ok := playExpiry(v, now.Add(2*time.Hour)); ok {
			t.Fatal("expired", state)
		}
	}
	for _, field := range []string{"product", "plan"} {
		wrong := item
		if field == "product" {
			wrong.Product = "not-lumo"
		} else {
			wrong.Offer.Plan = "intro"
		}
		if _, ok := playExpiry(playSubscription{State: "SUBSCRIPTION_STATE_ACTIVE", Items: []playItem{wrong}}, now); ok {
			t.Fatal(field)
		}
	}
}
func TestPlayRestoreOwnershipAndRevocation(t *testing.T) {
	s, _, _ := fixture(t)
	ctx := context.Background()
	if _, e := s.db.Exec("INSERT INTO members(name,salt,verifier) VALUES('owner',X'01',X'02'),('other',X'01',X'03')"); e != nil {
		t.Fatal(e)
	}
	p := &testPublisher{}
	a := newAccounts(s, p)
	id, e := a.playIdentity(ctx, "owner")
	if e != nil {
		t.Fatal(e)
	}
	item := playItem{Product: playProduct, Expires: time.Now().Add(time.Hour)}
	item.Offer.Plan = playPlan
	p.subscription = playSubscription{State: "SUBSCRIPTION_STATE_ACTIVE", Acknowledgement: "ACKNOWLEDGEMENT_STATE_PENDING", Items: []playItem{item}}
	p.subscription.Identity.ID = id
	const token = "test-purchase-token"
	if a.verifyPurchase(ctx, "other", token) == nil {
		t.Fatal("account mismatch")
	}
	p.failAck = true
	if a.verifyPurchase(ctx, "owner", token) == nil {
		t.Fatal("failed acknowledgement")
	}
	p.failAck = false
	st, e := a.membership(ctx, "owner")
	if e != nil || !st.Plus || p.acked != 1 {
		t.Fatal(e, st.Plus, p.acked)
	}
	if e = a.verifyPurchase(ctx, "owner", token); e != nil {
		t.Fatal(e)
	}
	st, e = a.membership(ctx, "owner")
	if e != nil || st.Expires != item.Expires.Unix() || p.acked != 1 {
		t.Fatal("duplicate")
	}
	var enc []byte
	if e = s.db.QueryRow("SELECT payload FROM play_receipts").Scan(&enc); e != nil || bytes.Contains(enc, []byte(token)) {
		t.Fatal("token at rest")
	}
	p.subscription.Items[0].Expires = time.Now().Add(24 * time.Hour)
	if _, e = s.db.Exec("UPDATE play_receipts SET checked=0"); e != nil {
		t.Fatal(e)
	}
	st, e = a.membership(ctx, "owner")
	if e != nil || st.Expires != p.subscription.Items[0].Expires.Unix() {
		t.Fatal("renewal", e)
	}
	p.subscription.Linked = token
	if e = a.verifyPurchase(ctx, "owner", "replacement"); e != nil {
		t.Fatal(e)
	}
	if a.verifyPurchase(ctx, "owner", token) == nil {
		t.Fatal("replaced receipt")
	}
	p.subscription.State = "SUBSCRIPTION_STATE_ON_HOLD"
	if e = a.verifyPurchase(ctx, "owner", "replacement"); e != nil {
		t.Fatal(e)
	}
	st, e = a.membership(ctx, "owner")
	if e != nil || st.Plus {
		t.Fatal("entitlement not revoked", e)
	}
}
