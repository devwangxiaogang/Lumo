package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func TestRealtimeHeartbeatPreservesMutedClientAndReleasesLostPhone(t *testing.T) {
	s, token, _ := allSpeechFixture(t)
	var upstreamFrames atomic.Int32
	fake := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		upgrader := websocket.Upgrader{}
		ws, e := upgrader.Upgrade(w, r, nil)
		if e != nil {
			t.Error(e)
			return
		}
		defer ws.Close()
		if _, _, e = ws.ReadMessage(); e != nil {
			return
		}
		if e = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"session.created"}`)); e != nil {
			return
		}
		for {
			_, _, err := ws.ReadMessage()
			if err != nil {
				return
			}
			upstreamFrames.Add(1)
		}
	}))
	defer fake.Close()

	g := newGateway(s, &http.Client{}, 2)
	g.realtimePing = 80 * time.Millisecond
	g.speechDial = func(ctx context.Context, _ string, _ http.Header) (*websocket.Conn, *http.Response, error) {
		return websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(fake.URL, "http"), nil)
	}
	local := httptest.NewServer(g)
	defer local.Close()
	start := func() *websocket.Conn {
		t.Helper()
		phone, _, e := speechWS(t, local, speechRealtimePath, token)
		if e != nil {
			t.Fatal(e)
		}
		if e = phone.WriteMessage(websocket.TextMessage, []byte(fixtureRTStart)); e != nil {
			t.Fatal(e)
		}
		_, raw, e := phone.ReadMessage()
		if e != nil || !strings.Contains(string(raw), "session.created") {
			t.Fatal("not ready", e)
		}
		return phone
	}
	phone := start()
	defer phone.Close()
	// Reply to at least six pings, then simulate a dead phone that never
	// closes the connection. No speech or control data should be synthesized.
	var count atomic.Int32
	respond := phone.PingHandler()
	phone.SetPingHandler(func(appData string) error {
		if count.Add(1) <= 6 {
			return respond(appData)
		}
		return nil
	})
	_, _, e := phone.ReadMessage()
	if !websocket.IsCloseError(e, websocket.ClosePolicyViolation) || count.Load() < 7 {
		t.Fatalf("unexpected close after %d pings: %v", count.Load(), e)
	}
	waitSpeechReleased(t, g)
	if upstreamFrames.Load() != 0 {
		t.Fatal("ping leaked into upstream traffic")
	}
	next := start()
	next.Close()
	waitSpeechReleased(t, g)
}
