package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func sampleRecoveryFrame() []byte {
	p := make([]byte, 640)
	for i := 0; i < len(p); i += 2 {
		binary.LittleEndian.PutUint16(p[i:], uint16(1100+(i%90)))
	}
	return p
}

func candidateForRecovery(r *voiceRecovery, frame []byte, count int) {
	r.input(websocket.TextMessage, []byte(`{"type":"input_audio_unmute.commit"}`))
	for i := 0; i < count; i++ {
		r.input(websocket.BinaryMessage, frame)
	}
	r.input(websocket.TextMessage, []byte(`{"type":"input_audio_buffer.commit"}`))
	r.input(websocket.TextMessage, []byte(`{"type":"input_audio_mute.commit"}`))
	r.output([]byte(`{"type":"input_audio_buffer.committed"}`))
	r.output([]byte(`{"type":"response.done"}`))
}

func TestRecoveryNoDuplicateChargeOrRetention(t *testing.T) {
	r := &voiceRecovery{}
	pcm := sampleRecoveryFrame()
	for _, kind := range []string{"silence", "short", "oversize", "text", "audio", "recognition", "cancel"} {
		frame, n := pcm, 28
		switch kind {
		case "silence":
			frame = make([]byte, 640)
		case "short":
			n = 5
		case "oversize":
			n = recoveryLimit/640 + 1
		}
		candidateForRecovery(r, frame, n)
		switch kind {
		case "text":
			r.output([]byte(`{"type":"response.output_text.delta","delta":"ok"}`))
		case "audio":
			r.output([]byte(`{"type":"response.output_audio.delta","delta":"AAA="}`))
		case "recognition":
			r.output([]byte(`{"type":"conversation.item.input_audio_transcription.completed","transcript":"ok"}`))
		case "cancel":
			r.input(websocket.TextMessage, []byte(`{"type":"response.cancel"}`))
		}
		_, got, _, stop := r.take(context.Background())
		if stop != nil {
			stop()
		}
		if len(got) != 0 || r.used != 0 || len(r.pcm) != 0 {
			t.Fatal(kind)
		}
	}
	for i := 0; i < maxRecoveries; i++ {
		candidateForRecovery(r, pcm, 25)
		n, got, ctx, stop := r.take(context.Background())
		if n <= 0 || len(got) != 25*640 || ctx.Err() != nil {
			t.Fatal("no qualifying clip", i)
		}
		if again, _, _, _ := r.take(context.Background()); again != 0 {
			t.Fatal("duplicate grant")
		}
		r.input(websocket.TextMessage, []byte(`{"type":"input_audio_unmute.commit"}`))
		if ctx.Err() == nil {
			t.Fatal("next turn did not abort old work")
		}
		stop()
	}
	candidateForRecovery(r, pcm, 20)
	_, more, _, stop := r.take(context.Background())
	defer stop()
	if more != nil || r.used != maxRecoveries {
		t.Fatal("per call bound")
	}
}

func TestRecoveryServerReusesPCMWhileLiveCallRemainsOpen(t *testing.T) {
	store, token, _ := allSpeechFixture(t)
	var asrCalls, liveCalls atomic.Int32
	realTime := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		ws, err := (&websocket.Upgrader{}).Upgrade(w, req, nil)
		if err != nil {
			t.Error(err)
			return
		}
		defer ws.Close()
		for {
			_, body, e := ws.ReadMessage()
			if e != nil {
				return
			}
			var event rtEvent
			if json.Unmarshal(body, &event) != nil {
				t.Error("invalid provider event")
				return
			}
			switch event.Type {
			case "session.create":
				ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"session.created"}`))
			case "input_audio_buffer.commit":
				ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"input_audio_buffer.committed"}`))
				ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"response.done"}`))
			case "speech_text_buffer.commit":
				ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"response.output_audio.delta","delta":"AAECBA=="}`))
			case "lumo.recover":
				t.Error("local control reached provider")
			}
		}
	}))
	defer realTime.Close()
	asr := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		ws, e := (&websocket.Upgrader{}).Upgrade(w, req, nil)
		if e != nil {
			t.Error(e)
			return
		}
		defer ws.Close()
		var wave bytes.Buffer
		for {
			_, f, e := ws.ReadMessage()
			if e != nil {
				return
			}
			kind, body, e := unpackASR(f)
			if e != nil {
				t.Error(e)
				return
			}
			if kind == 0x10 {
				continue
			}
			wave.Write(body)
			if kind == 0x22 {
				break
			}
		}
		want := bytes.Repeat(sampleRecoveryFrame(), 32)
		if !bytes.Equal(wave.Bytes(), recoveryWAV(want)) {
			t.Error("PCM changed or was uploaded twice")
		}
		packet, _ := packASR(0x10, []byte(`{"result":{"text":"two plus three"},"secret":"never forward"}`))
		packet[1] = 0x92
		ws.WriteMessage(websocket.BinaryMessage, packet)
	}))
	defer asr.Close()
	g := newGateway(store, &http.Client{}, 2)
	g.speechDial = func(ctx context.Context, target string, h http.Header) (*websocket.Conn, *http.Response, error) {
		var dest string
		switch target {
		case speechRealtimeUpstream:
			dest = realTime.URL
			liveCalls.Add(1)
		case speechASRUpstream:
			dest = asr.URL
			asrCalls.Add(1)
		default:
			t.Error("wrong route")
		}
		return websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(dest, "http"), nil)
	}
	srv := httptest.NewServer(g)
	defer srv.Close()
	hd := make(http.Header)
	hd.Set("Authorization", "Bearer "+token)
	hd.Set(realtimeWireHeader, realtimeWirePCM)
	hd.Set(recoveryHeader, recoveryVersion)
	ws, resp, e := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+speechRealtimePath, hd)
	if e != nil {
		t.Fatal(e)
	}
	defer ws.Close()
	if resp.Header.Get(recoveryHeader) != recoveryVersion {
		t.Fatal("no opt-in")
	}
	_ = ws.SetReadDeadline(time.Now().Add(6 * time.Second))
	send := func(text string) {
		t.Helper()
		if e := ws.WriteMessage(websocket.TextMessage, []byte(text)); e != nil {
			t.Fatal(e)
		}
	}
	read := func(want string) {
		t.Helper()
		_, data, err := ws.ReadMessage()
		if err != nil || !bytes.Contains(data, []byte(want)) || bytes.Contains(data, []byte("never forward")) {
			t.Fatal("missing or unsafe result", want, err)
		}
	}
	send(fixtureRTStart)
	read("session.created")
	send(`{"type":"input_audio_unmute.commit"}`)
	for i := 0; i < 32; i++ {
		if err := ws.WriteMessage(websocket.BinaryMessage, sampleRecoveryFrame()); err != nil {
			t.Fatal(err)
		}
	}
	send(`{"type":"input_audio_buffer.commit"}`)
	send(`{"type":"input_audio_mute.commit"}`)
	read("audio_buffer.committed")
	read("response.done")
	send(recoveryRequest)
	send(recoveryRequest)
	read("two plus three")
	send(`{"type":"speech_text_buffer.commit","text":"five"}`)
	read("response.output_audio.delta")
	ws.Close()
	waitSpeechReleased(t, g)
	if asrCalls.Load() != 1 || liveCalls.Load() != 1 {
		t.Fatal("duplicate billed connection")
	}
	var used, calls int
	if err := store.db.QueryRow("SELECT sum(asr_seconds),sum(asr_requests) FROM speech_day").Scan(&used, &calls); err != nil || used != 1 || calls != 1 {
		t.Fatalf("usage seconds=%d calls=%d err=%v", used, calls, err)
	}
}

func TestRecoveryRejectsMissingAccessAndMalformedResults(t *testing.T) {
	s, token, denied := allSpeechFixture(t)
	g := newGateway(s, &http.Client{}, 2)
	g.speechDial = func(context.Context, string, http.Header) (*websocket.Conn, *http.Response, error) {
		t.Fatal("unauthorized dial")
		return nil, nil, nil
	}
	d, _ := s.device(context.Background(), token)
	if text := g.recoverSpeech(context.Background(), denied, d, sampleRecoveryFrame()); text != "" {
		t.Fatal("wrong credential")
	}
	if e := s.revoke(context.Background(), d.id); e != nil {
		t.Fatal(e)
	}
	g.recoverSpeech(context.Background(), token, d, sampleRecoveryFrame())
	for _, bad := range [][]byte{nil, make([]byte, 8), {0x11, 0xf0, 0x11, 0, 0, 0, 0, 0}, {0x11, 0x93, 0x11, 0, 0, 0, 0, 0}} {
		if _, _, e := recoveryResult(bad); e == nil {
			t.Fatal("malformed packet accepted")
		}
	}
}
