package main

import (
	"bytes"
	"context"
	"encoding/binary"
	"math"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

func makeSinePCM(samples int, freqHz float64, amp float64) []byte {
	out := make([]byte, samples*2)
	for i := 0; i < samples; i++ {
		v := int16(amp * math.Sin(2*math.Pi*freqHz*float64(i)/16000.0))
		binary.LittleEndian.PutUint16(out[i*2:], uint16(v))
	}
	return out
}

func makeASTStartFrame(source, target string) []byte {
	id := uuid.NewString()
	var m, u, q []byte
	m = astStr(m, 4, astResource)
	m = astStr(m, 5, id)
	m = astStr(m, 6, id)
	u = astStr(u, 1, "aidemo")
	u = astStr(u, 3, "Android")
	q = astStr(q, 1, "s2s")
	q = astStr(q, 2, source)
	q = astStr(q, 3, target)
	out := astBytes(nil, 1, m)
	out = astNum(out, 2, 100)
	out = astBytes(out, 3, u)
	out = astBytes(out, 4, astAudioConfig(true))
	out = astBytes(out, 5, astAudioConfig(false))
	return astBytes(out, 6, q)
}

func TestIMAADPCMRoundTripAndExactLengths(t *testing.T) {
	for _, samples := range []int{1, 2, 3, 4, 15, 16, 1280, 3200} {
		pcm := makeSinePCM(samples, 440, 12000)
		step := 0
		block, err := imaADPCMEncode(pcm, &step)
		if err != nil {
			t.Fatalf("encode %d samples: %v", samples, err)
		}
		if samples == 1280 && len(block) != 644 {
			t.Fatalf("expected 644-byte ADPCM block for 80ms frame, got %d", len(block))
		}
		decoded, err := imaADPCMDecode(block, 6400)
		if err != nil {
			t.Fatalf("decode %d samples: %v", samples, err)
		}
		if len(decoded) != len(pcm) {
			t.Fatalf("length mismatch for %d samples: got %d want %d", samples, len(decoded), len(pcm))
		}
		if samples >= 160 {
			var sig, noise float64
			for i := 0; i < samples; i++ {
				a := float64(int16(binary.LittleEndian.Uint16(pcm[i*2:])))
				b := float64(int16(binary.LittleEndian.Uint16(decoded[i*2:])))
				sig += a * a
				noise += (a - b) * (a - b)
			}
			snr := 10 * math.Log10(sig/noise)
			if snr < 20.0 {
				t.Fatalf("low cold-start SNR for %d samples: %.2f dB", samples, snr)
			}
			// Second consecutive frame with carried stepIndex reaches full steady-state SNR.
			block2, err := imaADPCMEncode(pcm, &step)
			if err != nil {
				t.Fatalf("encode steady %d samples: %v", samples, err)
			}
			decoded2, err := imaADPCMDecode(block2, 6400)
			if err != nil {
				t.Fatalf("decode steady %d samples: %v", samples, err)
			}
			sig, noise = 0, 0
			for i := 0; i < samples; i++ {
				a := float64(int16(binary.LittleEndian.Uint16(pcm[i*2:])))
				b := float64(int16(binary.LittleEndian.Uint16(decoded2[i*2:])))
				sig += a * a
				noise += (a - b) * (a - b)
			}
			steadySNR := 10 * math.Log10(sig/noise)
			if steadySNR < 30.0 {
				t.Fatalf("low steady-state SNR for %d samples: %.2f dB", samples, steadySNR)
			}
		}
	}
}

func TestIMAADPCMCrossPlatformVector(t *testing.T) {
	// Shared reference vector checked identically in Android AstTransportTest.
	samples := []int16{0, 1000, 4000, 12000, 20000, 15000, -5000, -18000, -2000, 500}
	pcm := make([]byte, len(samples)*2)
	for i, s := range samples {
		binary.LittleEndian.PutUint16(pcm[i*2:], uint16(s))
	}
	step := 0
	block, err := imaADPCMEncode(pcm, &step)
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := imaADPCMDecode(block, 6400)
	if err != nil {
		t.Fatal(err)
	}
	wantBlock := []byte{0x00, 0x00, 0x00, 0x01, 0x77, 0x77, 0xf7, 0x9f, 0x07}
	if !bytes.Equal(block, wantBlock) {
		t.Fatalf("vector block=%x want=%x", block, wantBlock)
	}
	if len(decoded) != len(pcm) || step != 63 {
		t.Fatalf("vector len=%d step=%d", len(decoded), step)
	}
}

func TestCompactASTRejectsUnnegotiatedOrMalformedFrames(t *testing.T) {
	var ready atomic.Bool
	ready.Store(true)
	now := time.Now()
	pcm := makeSinePCM(1280, 300, 8000)
	block, err := imaADPCMEncode(pcm, nil)
	if err != nil {
		t.Fatal(err)
	}
	compact := append([]byte{astWireOpAudio}, block...)

	unnegotiated := newLiveInput("ast", &ready, now)
	if _, err := unnegotiated.next(websocket.BinaryMessage, compact, now); err == nil {
		t.Fatal("accepted compact audio without negotiation")
	}
	if _, err := unnegotiated.next(websocket.BinaryMessage, []byte{astWireOpMute, 0}, now); err == nil {
		t.Fatal("accepted compact mute without negotiation")
	}

	v := newLiveInput("ast", &ready, now)
	v.compactAST = true
	var muted atomic.Bool
	v.muteDownlink = &muted
	// Bad step index, bad flags, non-zero padding nibble, oversized block, bad mute frame.
	badStep := append([]byte(nil), compact...)
	badStep[3] = 89
	if _, err := v.next(websocket.BinaryMessage, badStep, now); err == nil {
		t.Fatal("accepted invalid step index")
	}
	badFlags := append([]byte(nil), compact...)
	badFlags[4] = 2
	if _, err := v.next(websocket.BinaryMessage, badFlags, now); err == nil {
		t.Fatal("accepted invalid flags")
	}
	badPad := append([]byte(nil), compact...)
	badPad[len(badPad)-1] |= 0x10
	if _, err := v.next(websocket.BinaryMessage, badPad, now); err == nil {
		t.Fatal("accepted non-zero padding nibble")
	}
	oversized := make([]byte, 1+4+1601) // 3203 samples = 6406 PCM bytes > 6400
	oversized[0] = astWireOpAudio
	if _, err := v.next(websocket.BinaryMessage, oversized, now); err == nil {
		t.Fatal("accepted oversized decoded PCM")
	}
	for _, badMute := range [][]byte{{astWireOpMute}, {astWireOpMute, 2}, {astWireOpMute, 0, 1}} {
		if _, err := v.next(websocket.BinaryMessage, badMute, now); err == nil {
			t.Fatalf("accepted invalid mute frame %x", badMute)
		}
	}
	// Valid compact audio charges exact decoded PCM bytes (2560).
	out, err := v.next(websocket.BinaryMessage, compact, now)
	if err != nil || v.audioBytes != 2560 || len(out) < 2560 {
		t.Fatalf("compact audio failed: err=%v bytes=%d out=%d", err, v.audioBytes, len(out))
	}
	// Mute control frame toggles downlink flag without forwarding payload.
	if out, err := v.next(websocket.BinaryMessage, []byte{astWireOpMute, 0}, now); err != nil || out != nil || !muted.Load() {
		t.Fatalf("mute off failed: err=%v out=%v muted=%v", err, out, muted.Load())
	}
	if out, err := v.next(websocket.BinaryMessage, []byte{astWireOpMute, 1}, now); err != nil || out != nil || muted.Load() {
		t.Fatalf("mute on failed: err=%v out=%v muted=%v", err, out, muted.Load())
	}
}

func TestCompactASTNegotiationCompressesUplinkDownlinkAndSupportsMute(t *testing.T) {
	s, tok, _ := allSpeechFixture(t)
	uplinkPCM := makeSinePCM(1280, 500, 9000)
	downlinkPCM := makeSinePCM(1280, 700, 10000)
	var providerGotAudio atomic.Int32
	provider := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var upgrader websocket.Upgrader
		ws, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			t.Error(err)
			return
		}
		defer ws.Close()
		if _, _, err := ws.ReadMessage(); err != nil {
			t.Error("start read:", err)
			return
		}
		if err := ws.WriteMessage(websocket.BinaryMessage, astNum(nil, 2, 150)); err != nil {
			t.Error("send 150:", err)
			return
		}
		// Expect first uplink audio as standard protobuf 200 with 2560 decoded PCM bytes.
		typ, raw, err := ws.ReadMessage()
		if err != nil || typ != websocket.BinaryMessage {
			t.Error("audio read:", err)
			return
		}
		fields, err := readAST(raw)
		if err != nil || !fields.numberIs(2, 200) {
			t.Error("upstream did not receive protobuf 200")
			return
		}
		req, err := fields.nested(4)
		if err != nil {
			t.Error("upstream missing audio submessage")
			return
		}
		pcm, ok := req.bytes(14)
		if !ok || len(pcm) != 2560 {
			t.Errorf("upstream PCM size=%d want=2560", len(pcm))
			return
		}
		providerGotAudio.Add(1)
		// Send caption + TTS audio while unmuted.
		if err := ws.WriteMessage(websocket.BinaryMessage, astStr(astNum(nil, 2, 655), 4, "hello")); err != nil {
			t.Error(err)
			return
		}
		if err := ws.WriteMessage(websocket.BinaryMessage, astBytes(astNum(nil, 2, 352), 3, downlinkPCM)); err != nil {
			t.Error(err)
			return
		}
		// Wait for second audio packet (after client sends mute=0) and send TTS + caption + finish.
		if _, _, err := ws.ReadMessage(); err != nil {
			t.Error("second audio:", err)
			return
		}
		providerGotAudio.Add(1)
		if err := ws.WriteMessage(websocket.BinaryMessage, astBytes(astNum(nil, 2, 352), 3, downlinkPCM)); err != nil {
			t.Error(err)
			return
		}
		if err := ws.WriteMessage(websocket.BinaryMessage, astStr(astNum(nil, 2, 655), 4, "muted-caption")); err != nil {
			t.Error(err)
			return
		}
		if _, _, err := ws.ReadMessage(); err != nil {
			t.Error("finish read:", err)
			return
		}
		_ = ws.WriteMessage(websocket.BinaryMessage, astNum(nil, 2, 152))
	}))
	defer provider.Close()

	g := newGateway(s, &http.Client{}, 2)
	g.speechDial = func(ctx context.Context, _ string, h http.Header) (*websocket.Conn, *http.Response, error) {
		if h.Get(astWireHeader) != "" {
			t.Error("private AST wire header leaked to upstream provider")
		}
		return websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(provider.URL, "http"), nil)
	}
	server := httptest.NewServer(g)
	defer server.Close()

	h := make(http.Header)
	h.Set("Authorization", "Bearer "+tok)
	h.Set(astWireHeader, astWireADPCM)
	ws, resp, err := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+"/providers/speech/v1/ast", h)
	if err != nil {
		t.Fatal(err)
	}
	defer ws.Close()
	if resp.Header.Get(astWireHeader) != astWireADPCM {
		t.Fatal("missing negotiated AST wire response header")
	}
	_ = ws.SetReadDeadline(time.Now().Add(5 * time.Second))
	if err := ws.WriteMessage(websocket.BinaryMessage, makeASTStartFrame("zh", "en")); err != nil {
		t.Fatal(err)
	}
	if _, raw, err := ws.ReadMessage(); err != nil || !bytes.Equal(raw, astNum(nil, 2, 150)) {
		t.Fatalf("expected 150 ready, got %x err=%v", raw, err)
	}
	encStep := 0
	block, err := imaADPCMEncode(uplinkPCM, &encStep)
	if err != nil {
		t.Fatal(err)
	}
	if err := ws.WriteMessage(websocket.BinaryMessage, append([]byte{astWireOpAudio}, block...)); err != nil {
		t.Fatal(err)
	}
	// Receive caption 655 then compact TTS 0x02.
	_, raw, err := ws.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	f, err := readAST(raw)
	if err != nil || !f.numberIs(2, 655) {
		t.Fatalf("expected 655 caption, got %x", raw)
	}
	_, raw, err = ws.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	if len(raw) != 645 || raw[0] != astWireOpTTS {
		t.Fatalf("expected 645-byte compact TTS frame, got len=%d op=%x", len(raw), raw[0])
	}
	decTTS, err := imaADPCMDecode(raw[1:], 6400)
	if err != nil || len(decTTS) != 2560 {
		t.Fatalf("compact TTS decode failed: len=%d err=%v", len(decTTS), err)
	}
	// Switch to captions-only mode (mute downlink TTS), send another audio frame, confirm TTS is skipped while caption arrives.
	if err := ws.WriteMessage(websocket.BinaryMessage, []byte{astWireOpMute, 0}); err != nil {
		t.Fatal(err)
	}
	block2, err := imaADPCMEncode(uplinkPCM, &encStep)
	if err != nil {
		t.Fatal(err)
	}
	if err := ws.WriteMessage(websocket.BinaryMessage, append([]byte{astWireOpAudio}, block2...)); err != nil {
		t.Fatal(err)
	}
	_, raw, err = ws.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	if len(raw) > 0 && raw[0] == astWireOpTTS {
		t.Fatal("downlink TTS was not suppressed while muted")
	}
	f, err = readAST(raw)
	if err != nil || !f.numberIs(2, 655) {
		t.Fatalf("expected muted-caption 655, got %x", raw)
	}
	if err := ws.WriteMessage(websocket.BinaryMessage, astNum(nil, 2, 102)); err != nil {
		t.Fatal(err)
	}
	if _, raw, err := ws.ReadMessage(); err != nil || !bytes.Equal(raw, astNum(nil, 2, 152)) {
		t.Fatalf("expected 152 finish, got %x err=%v", raw, err)
	}
	if providerGotAudio.Load() != 2 {
		t.Fatalf("unexpected provider audio count %d", providerGotAudio.Load())
	}
	ws.Close()
	waitSpeechReleased(t, g)
}
