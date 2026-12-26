package main

import (
	"context"
	"crypto/sha256"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestAccountLifecycle(t *testing.T) {
	s, deviceToken, _ := fixture(t)
	g := newGateway(s, nil, 2)
	call := func(op, body, session string, code int) map[string]any {
		t.Helper()
		r := req("POST", accountBase+op, deviceToken, body)
		if session != "" {
			r.Header.Set("X-Lumo-Session", session)
		}
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		if w.Code != code {
			t.Fatalf("%s returned %d, want %d", op, w.Code, code)
		}
		var result map[string]any
		_ = json.Unmarshal(w.Body.Bytes(), &result)
		return result
	}
	auth := `{"name":"demo_01","password":"a demo passphrase"}`
	call("register", `{"name":"demo_01","password":"abc"}`, "", 400)
	first := call("register", auth, "", 200)["session"].(string)
	call("register", auth, "", 403)
	call("login", strings.Replace(auth, "demo passphrase", "wrong password", 1), "", 403)
	session := call("login", auth, "", 200)["session"].(string)
	call("me", "{}", first, 200)
	if call("me", "{}", session, 200)["billingEnabled"] != false {
		t.Fatal("billing enabled without a service account")
	}
	call("verify", "{}", session, 503)
	card := `{"card":{"source":"sunrise","target":"日出","lang":"zh"}}`
	call("save", card, session, 403)
	mock := &testPublisher{}
	g.accounts.play = mock
	who := call("me", "{}", session, 200)["playId"].(string)
	item := playItem{Product: playProduct, Expires: time.Now().Add(time.Hour)}
	item.Offer.Plan = playPlan
	mock.subscription = playSubscription{State: "SUBSCRIPTION_STATE_ACTIVE", Acknowledgement: "ACKNOWLEDGEMENT_STATE_PENDING", Items: []playItem{item}}
	mock.subscription.Identity.ID = who
	if call("verify", `{"purchaseToken":"test-order-123"}`, session, 200)["plus"] != true {
		t.Fatal("verify")
	}
	call("save", card, session, 200)
	if len(call("save", card, session, 200)["cards"].([]any)) != 1 {
		t.Fatal("duplicate card")
	}
	second := call("register", strings.Replace(auth, "demo_01", "demo_02", 1), "", 200)["session"].(string)
	if len(call("cards", "{}", second, 200)["cards"].([]any)) != 0 {
		t.Fatal("isolation")
	}
	call("remove", `{"id":1}`, session, 200)
	if len(call("cards", "{}", session, 200)["cards"].([]any)) != 0 {
		t.Fatal("remove")
	}
	call("delete-account", `{"password":"wrong password"}`, second, 403)
	call("delete-account", `{"password":"a demo passphrase"}`, second, 200)
	call("me", "{}", second, 401)
	call("logout", "{}", session, 200)
	call("me", "{}", session, 401)
}

func TestOwnerPinAndDirectRegistration(t *testing.T) {
	s, ownerToken, _ := fixture(t)
	g := newGateway(s, nil, 2)
	ctx := context.Background()
	t.Setenv("LUMO_EXEMPT_DEVICE", "phone")
	t.Setenv("LUMO_SUBSCRIPTIONS", "on")
	if e := g.accounts.configureAccess(); e != nil {
		t.Fatal(e)
	}
	d, e := g.accounts.forInference(ctx, ownerToken)
	if e != nil || !d.exempt || !contains(d.providers, "doubao") {
		t.Fatal("owner lost access")
	}
	invoke := func(op, deviceToken, session, body string, code int) map[string]any {
		r := req("POST", accountBase+op, deviceToken, body)
		if session != "" {
			r.Header.Set("X-Lumo-Session", session)
		}
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		if w.Code != code {
			t.Fatalf("%s: %d", op, w.Code)
		}
		v := map[string]any{}
		_ = json.Unmarshal(w.Body.Bytes(), &v)
		return v
	}
	credentials := `{"name":"acct_01","password":"a private account passphrase"}`
	session := invoke("register", "", "", credentials, 200)["session"].(string)
	token := "lumo_" + session
	public, e := g.accounts.forInference(ctx, token)
	if e != nil || public.exempt || len(public.providers) != 1 || public.providers[0] != "free" {
		t.Fatal("unpaid scope")
	}
	first := invoke("me", token, session, "{}", 200)
	if first["plus"] == true || first["exempt"] == true {
		t.Fatal("unpaid member")
	}
	ownerLogin := invoke("login", ownerToken, "", credentials, 200)["session"].(string)
	if invoke("me", ownerToken, ownerLogin, "{}", 200)["exempt"] != true {
		t.Fatal("owner")
	}
	if _, e := s.device(ctx, "lumo_"+ownerLogin); e == nil {
		t.Fatal("owner sign-in session reused for inference")
	}
	if invoke("me", token, session, "{}", 200)["plus"] == true {
		t.Fatal("owner leaked to regular account")
	}
	mock := &testPublisher{}
	g.accounts.play = mock
	item := playItem{Product: playProduct, Expires: time.Now().Add(time.Hour)}
	item.Offer.Plan = playPlan
	mock.subscription = playSubscription{State: "SUBSCRIPTION_STATE_ACTIVE", Acknowledgement: "ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED", Items: []playItem{item}}
	mock.subscription.Identity.ID = first["playId"].(string)
	invoke("verify", token, session, `{"purchaseToken":"registered-user-purchase"}`, 200)
	paid, e := g.accounts.forInference(ctx, token)
	if e != nil || !contains(paid.providers, "speech") || paid.exempt {
		t.Fatal("paid access")
	}
	invoke("logout", token, session, "{}", 200)
	if _, e := s.device(ctx, token); e == nil {
		t.Fatal("session still live")
	}
	if e = s.revoke(ctx, "phone"); e != nil {
		t.Fatal(e)
	}
	if _, e = g.accounts.forInference(ctx, ownerToken); e == nil {
		t.Fatal("revoked pin")
	}
	rotated := "lumo_" + strings.Repeat("b", 43)
	hash := sha256.Sum256([]byte(rotated))
	if _, e = s.db.Exec("UPDATE devices SET revoked=0, token_hash=? WHERE id='phone'", hash[:]); e != nil {
		t.Fatal(e)
	}
	if e = g.accounts.configureAccess(); e != nil {
		t.Fatal(e)
	}
	changed, e := g.accounts.forInference(ctx, rotated)
	if e != nil || changed.exempt || contains(changed.providers, "doubao") {
		t.Fatal("rotation bypass")
	}
}
