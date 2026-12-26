package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

func waitForQueuedRedial(t *testing.T, g *gateway) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		g.mu.Lock()
		pending := g.realtimeOwner != nil && g.realtimeOwner.waiting
		g.mu.Unlock()
		if pending {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatal("redial was not waiting for the old socket")
}

func TestRealtimeRedialWaitsForReleaseAndRechecksAccess(t *testing.T) {
	for _, revoke := range []bool{false, true} {
		label := "released"
		if revoke {
			label = "revoked"
		}
		t.Run(label, func(t *testing.T) {
			s, token, _ := allSpeechFixture(t)
			g := newGateway(s, &http.Client{}, 2)
			server := httptest.NewServer(g)
			defer server.Close()
			d, err := s.device(context.Background(), token)
			if err != nil {
				t.Fatal(err)
			}
			client := uuid.NewString()
			type result struct {
				socket *websocket.Conn
				code   int
			}
			dial := func(id string) result {
				h := http.Header{"Authorization": []string{"Bearer " + token}}
				if id != "" {
					h.Set("X-Lumo-Voice-Client", id)
				}
				ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
				defer cancel()
				c, resp, _ := websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(server.URL, "http")+speechRealtimePath, h)
				if resp == nil {
					return result{c, 0}
				}
				if c == nil {
					resp.Body.Close()
				}
				return result{c, resp.StatusCode}
			}
			// No session.create: no paid dial should be possible in this test.
			first := dial(client)
			if first.socket == nil {
				t.Fatalf("initial status %d", first.code)
			}
			defer first.socket.Close()
			out := make(chan result, 1)
			go func() { out <- dial(client) }()
			waitForQueuedRedial(t, g)
			for _, id := range []string{client, uuid.NewString(), "", "bad-client-id"} {
				other := dial(id)
				if other.socket != nil {
					other.socket.Close()
				}
				if other.code != 429 {
					t.Fatalf("competing call had status %d", other.code)
				}
			}
			var requests int
			if e := s.db.QueryRow("SELECT coalesce(sum(realtime_requests),0) FROM speech_live_day WHERE device=?", d.id).Scan(&requests); e != nil || requests != 1 {
				t.Fatalf("waiting charged usage %d: %v", requests, e)
			}
			if revoke {
				if e := s.revoke(context.Background(), d.id); e != nil {
					t.Fatal(e)
				}
			}
			first.socket.Close()
			next := <-out
			if next.socket != nil {
				next.socket.Close()
			}
			if revoke {
				if next.code != 401 && next.code != 403 {
					t.Fatalf("revoked redial status %d", next.code)
				}
			} else if next.code != 101 || next.socket == nil {
				t.Fatalf("redial status %d", next.code)
			}
			waitSpeechReleased(t, g)
		})
	}
}

func TestRealtimeWaitCancelTimeoutAndDeviceIsolation(t *testing.T) {
	g := &gateway{}
	if !g.takeSpeech("a", "app") {
		t.Fatal("no initial lease")
	}
	defer g.releaseSpeech()
	if g.waitForRedial(context.Background(), "b", "app", time.Millisecond) {
		t.Fatal("unrelated device was admitted to the wait")
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan bool, 1)
	go func() { done <- g.waitForRedial(ctx, "a", "app", time.Minute) }()
	waitForQueuedRedial(t, g)
	cancel()
	select {
	case waited := <-done:
		if !waited {
			t.Fatal("did not wait")
		}
	case <-time.After(time.Second):
		t.Fatal("cancelled wait stayed open")
	}
	if !g.waitForRedial(context.Background(), "a", "app", 5*time.Millisecond) {
		t.Fatal("waiter leaked after cancellation")
	}
	if g.takeSpeech("a", "app") {
		t.Fatal("timeout displaced a live socket")
	}
}
