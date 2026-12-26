package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func TestOnlyNegotiatedExactAudioFramesCanUseBinary(t *testing.T) {
	var ready atomic.Bool
	now := time.Now()
	v := newLiveInput("realtime", &ready, now)
	pcm := make([]byte, 640)
	if _, err := v.next(websocket.BinaryMessage, pcm, now); err == nil {
		t.Fatal("media accepted before session start")
	}
	ready.Store(true)
	if _, err := v.next(websocket.BinaryMessage, pcm, now); err == nil {
		t.Fatal("unnegotiated binary accepted")
	}
	v.compactPCM = true
	for _, length := range []int{1, 319, 639, 641, 1280, 6400} {
		if _, err := v.next(websocket.BinaryMessage, make([]byte, length), now); err == nil {
			t.Errorf("invalid frame length %d accepted", length)
		}
	}
	if _, err := v.next(websocket.BinaryMessage, pcm, now); err != nil || v.audioBytes != 640 {
		t.Fatal("accounting", err, v.audioBytes)
	}
	v.audioBytes = liveMaxSeconds * asrPCMBytesPerSecond
	if _, err := v.next(websocket.BinaryMessage, pcm, now); err != errAudioAllowance {
		t.Fatal("byte limit not enforced", err)
	}
}

func TestCompactSpeechKeepsProviderProtocolAndAudioIdentical(t *testing.T) {
	s, tok, _ := allSpeechFixture(t)
	original := make([]byte, 640)
	for i := range original {
		original[i] = byte(i * 17)
	}
	provider := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var upgrader websocket.Upgrader
		ws, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			t.Error(err)
			return
		}
		defer ws.Close()
		if typ, _, err := ws.ReadMessage(); err != nil || typ != websocket.TextMessage {
			t.Error("session.create", err)
			return
		}
		if err := ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"session.created"}`)); err != nil {
			t.Error(err)
			return
		}
		typ, raw, err := ws.ReadMessage()
		if err != nil || typ != websocket.TextMessage {
			t.Error("upstream expected JSON", err)
			return
		}
		var event rtEvent
		if json.Unmarshal(raw, &event) != nil || event.Type != "input_audio_buffer.append" || event.Audio == nil || event.EventID == "" {
			t.Error("invalid provider event")
			return
		}
		decoded, err := base64.StdEncoding.DecodeString(*event.Audio)
		if err != nil || !bytes.Equal(decoded, original) {
			t.Error("provider audio changed")
			return
		}
		typ, _, err = ws.ReadMessage()
		if typ != websocket.TextMessage || err != nil {
			t.Error("expected ordered commit", err)
			return
		}
		if err := ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"input_audio_buffer.committed"}`)); err != nil {
			t.Error(err)
		}
	}))
	defer provider.Close()
	g := newGateway(s, &http.Client{}, 2)
	g.speechDial = func(ctx context.Context, _ string, h http.Header) (*websocket.Conn, *http.Response, error) {
		if h.Get(realtimeWireHeader) != "" || h.Get("X-Lumo-Voice-Client") != "" {
			t.Error("private capability reached provider")
		}
		return websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(provider.URL, "http"), nil)
	}
	server := httptest.NewServer(g)
	defer server.Close()
	h := make(http.Header)
	h.Set("Authorization", "Bearer "+tok)
	h.Set(realtimeWireHeader, realtimeWirePCM)
	h.Set("X-Lumo-Voice-Client", "af09e84b-6126-4e7a-957e-5c32883905b7")
	ws, resp, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+speechRealtimePath, h)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.Close()
	if resp.Header.Get(realtimeWireHeader) != realtimeWirePCM {
		t.Fatal("no explicit negotiation")
	}
	_ = ws.SetReadDeadline(time.Now().Add(4 * time.Second))
	if e := ws.WriteMessage(websocket.TextMessage, []byte(fixtureRTStart)); e != nil {
		t.Fatal(e)
	}
	if _, raw, e := ws.ReadMessage(); e != nil || !strings.Contains(string(raw), "session.created") {
		t.Fatal("not ready", e)
	}
	if err = ws.WriteMessage(websocket.BinaryMessage, original); err != nil {
		t.Fatal(err)
	}
	if err = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"input_audio_buffer.commit"}`)); err != nil {
		t.Fatal(err)
	}
	if _, raw, e := ws.ReadMessage(); e != nil || !strings.Contains(string(raw), "audio_buffer.committed") {
		t.Fatal("no commit", e)
	}
	ws.Close()
	waitSpeechReleased(t, g)
}
