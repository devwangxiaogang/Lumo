package main

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

func allSpeechFixture(t *testing.T) (*store, string, string) {
	t.Helper()
	s, token, denied := speechFixture(t)
	if e := s.setSpeech(context.Background(), speechCredentials{}, []string{"tts", "asr", "ast", "realtime"}); e != nil {
		t.Fatal(e)
	}
	return s, token, denied
}
func TestAllSpeechCredentialsCapabilitiesAndRevocation(t *testing.T) {
	s, token, _ := speechFixture(t)
	ctx := context.Background()
	g := newGateway(s, &http.Client{}, 2)
	status := func(tok string) map[string]bool {
		w := httptest.NewRecorder()
		g.ServeHTTP(w, req("GET", speechStatusPath, tok, ""))
		if w.Code != 200 {
			t.Fatalf("status %d", w.Code)
		}
		var result map[string]bool
		if json.Unmarshal(w.Body.Bytes(), &result) != nil || len(result) != 4 {
			t.Fatal("bad status")
		}
		return result
	}
	if got := status(token); !got["tts"] || !got["asr"] || got["ast"] || got["realtime"] {
		t.Fatal("upgrade widened old capabilities")
	}
	if e := s.setSpeech(ctx, speechCredentials{}, []string{"tts", "asr", "ast", "realtime"}); e != nil {
		t.Fatal(e)
	}
	p, e := s.provider(ctx, "speech")
	if e != nil {
		t.Fatal(e)
	}
	c, e := decodeSpeech(p.key)
	if e != nil || c.APIKey != "fixture-speech-key" || c.ASRResource != asrDefaultResource {
		t.Fatal("existing credential lost")
	}
	for cap, got := range status(token) {
		if !got {
			t.Fatalf("explicit capability %s unavailable", cap)
		}
	}
	for _, cap := range []string{"tts", "asr", "ast", "realtime"} {
		h := c.headers(cap)
		if h.Get("X-Api-Key") != c.APIKey || h.Get("Authorization") != "" || h.Get("X-Api-App-Id") != "" || h.Get("X-Api-Access-Key") != "" {
			t.Fatal("modern authentication mixed")
		}
		if cap == "realtime" {
			if h.Get("X-Api-Resource-Id") != "" || h.Get("X-Api-App-Key") != "" {
				t.Fatal("modern realtime legacy headers sent")
			}
		}
		if cap == "ast" && h.Get("X-Api-Resource-Id") != astResource {
			t.Fatal("AST resource missing")
		}
	}
	scoped, e := s.newDevice(ctx, device{id: "speech-ast-only", providers: []string{"speech"}, modelScopes: []string{"speech:ast"}, rpm: 120, daily: 10000, parallel: 2})
	if e != nil {
		t.Fatal(e)
	}
	if got := status(scoped); got["tts"] || got["asr"] || !got["ast"] || got["realtime"] {
		t.Fatal("device capability scope widened")
	}
	if e = s.setSpeech(ctx, speechCredentials{}, []string{"tts"}); e != nil {
		t.Fatal(e)
	}
	if got := status(token); !got["tts"] || got["asr"] || got["ast"] || got["realtime"] {
		t.Fatal("revoked capability still enabled")
	}
	if e = s.setSpeech(ctx, speechCredentials{}, []string{}); e != nil {
		t.Fatal(e)
	}
	if got := status(token); got["tts"] || got["asr"] || got["ast"] || got["realtime"] {
		t.Fatal("explicit all-disabled not effective")
	}
	legacy := speechCredentials{AppID: "legacy-id", AccessToken: "legacy-token", ASRResource: asrDefaultResource}
	if e = s.setSpeech(ctx, legacy, []string{"tts", "asr", "ast", "realtime"}); e == nil {
		t.Fatal("legacy realtime silently reused credential")
	}
	if e = s.setSpeech(ctx, legacy, []string{"tts", "asr", "ast"}); e != nil {
		t.Fatal(e)
	}
	if e = s.setSpeech(ctx, speechCredentials{RealtimeAppID: "rt-id", RealtimeAccessToken: "rt-token"}, []string{"tts", "asr", "ast", "realtime"}); e != nil {
		t.Fatal(e)
	}
	p, e = s.provider(ctx, "speech")
	if e != nil {
		t.Fatal(e)
	}
	c, e = decodeSpeech(p.key)
	if e != nil {
		t.Fatal(e)
	}
	for _, cap := range []string{"tts", "ast"} {
		h := c.headers(cap)
		if h.Get("X-Api-App-Id") != "legacy-id" || h.Get("X-Api-App-Key") != "" || h.Get("X-Api-Access-Key") != "legacy-token" {
			t.Fatal("wrong legacy TTS/AST authentication")
		}
	}
	h := c.headers("asr")
	if h.Get("X-Api-App-Key") != "legacy-id" || h.Get("X-Api-Access-Key") != "legacy-token" || h.Get("X-Api-App-Id") != "" {
		t.Fatal("wrong legacy ASR authentication")
	}
	h = c.headers("realtime")
	if h.Get("X-Api-App-Id") != "rt-id" || h.Get("X-Api-Access-Key") != "rt-token" || h.Get("X-Api-App-Key") != realtimeLegacyAppKey || h.Get("X-Api-Resource-Id") != realtimeResource {
		t.Fatal("wrong separate realtime legacy authentication")
	}
}

func fixtureASTStart(id string) []byte {
	m := astStr(nil, 4, astResource)
	m = astStr(m, 5, id)
	m = astStr(m, 6, id)
	user := astStr(nil, 1, "caller-identifier")
	user = astStr(user, 3, "Android")
	q := astStr(nil, 1, "s2s")
	q = astStr(q, 2, "zh")
	q = astStr(q, 3, "en")
	q = astStr(q, 4, "zh_female_vv_uranus_bigtts")
	b := astBytes(nil, 1, m)
	b = astNum(b, 2, 100)
	b = astBytes(b, 3, user)
	b = astBytes(b, 4, astAudioConfig(true))
	b = astBytes(b, 5, astAudioConfig(false))
	return astBytes(b, 6, q)
}

const fixtureRTStart = `{"type":"session.create","session":{"model":"1.2.6.1","instructions":"fixture instructions","audio":{"input":{"format":{"type":"pcm","rate":16000}},"output":{"format":{"type":"pcm_s16le","rate":24000},"voice":"zh_female_vv_uranus_bigtts","speed":0,"loudness":0}}}}`

func waitSpeechReleased(t *testing.T, g *gateway) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for {
		g.mu.Lock()
		active := g.speechActive
		g.mu.Unlock()
		if !active {
			return
		}
		if time.Now().After(deadline) {
			t.Fatal("speech slot leaked")
		}
		time.Sleep(5 * time.Millisecond)
	}
}
func speechWS(t *testing.T, server *httptest.Server, path, token string) (*websocket.Conn, *http.Response, error) {
	t.Helper()
	h := http.Header{"Authorization": []string{"Bearer " + token}}
	ws, resp, e := websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(server.URL, "http")+path, h)
	if ws != nil {
		_ = ws.SetReadDeadline(time.Now().Add(4 * time.Second))
	}
	return ws, resp, e
}
func TestASTLiveRelayBoundariesAndCancellation(t *testing.T) {
	s, tok, denied := allSpeechFixture(t)
	stopped := make(chan struct{}, 2)
	fake := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u := websocket.Upgrader{}
		ws, e := u.Upgrade(w, r, nil)
		if e != nil {
			t.Error(e)
			return
		}
		defer ws.Close()
		defer func() { stopped <- struct{}{} }()
		typ, start, e := ws.ReadMessage()
		if e != nil || typ != websocket.BinaryMessage {
			t.Error("missing validated AST start", e)
			return
		}
		f, e := readAST(start)
		if e != nil || !f.numberIs(2, 100) || strings.Contains(string(start), "caller-identifier") {
			t.Error("AST start not sanitized")
			return
		}
		// Untrusted provider metadata is dropped before the app sees success.
		started := astNum(astBytes(nil, 1, astStr(nil, 2, "fixture-speech-key")), 2, 150)
		if ws.WriteMessage(websocket.BinaryMessage, started) != nil {
			return
		}
		typ, packet, e := ws.ReadMessage()
		if e != nil {
			return
		} // client cancellation may end here
		if typ != websocket.BinaryMessage {
			t.Error("bad packet type")
			return
		}
		safe, bytes, finished, e := prepareASTEvent(packet)
		if e != nil || finished || bytes != 2560 || len(safe) != len(packet) {
			t.Error("invalid AST audio forwarding")
			return
		}
		response := astStr(astNum(astBytes(nil, 1, astStr(nil, 2, "fixture-speech-key")), 2, 651), 4, "fixture transcript")
		if ws.WriteMessage(websocket.BinaryMessage, response) != nil {
			return
		}
		_, packet, e = ws.ReadMessage()
		if e != nil {
			return
		}
		f, e = readAST(packet)
		if e != nil || !f.numberIs(2, 102) {
			t.Error("missing AST finish")
			return
		}
		_ = ws.WriteMessage(websocket.BinaryMessage, astNum(nil, 2, 152))
	}))
	defer fake.Close()
	g := newGateway(s, &http.Client{}, 2)
	var calls atomic.Int32
	g.speechDial = func(ctx context.Context, url string, h http.Header) (*websocket.Conn, *http.Response, error) {
		calls.Add(1)
		if url != speechASTUpstream || h.Get("X-Api-Key") != "fixture-speech-key" || h.Get("X-Api-Resource-Id") != astResource || h.Get("Authorization") != "" || uuid.Validate(h.Get("X-Api-Connect-Id")) != nil {
			t.Error("bad AST credential or root")
		}
		return websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(fake.URL, "http"), nil)
	}
	server := httptest.NewServer(g)
	defer server.Close()
	if ws, resp, e := speechWS(t, server, speechASTPath, denied); e == nil || ws != nil || resp == nil || resp.StatusCode != 403 || calls.Load() != 0 {
		t.Fatal("AST authorization widened")
	} else {
		resp.Body.Close()
	}
	ws, _, e := speechWS(t, server, speechASTPath, tok)
	if e != nil {
		t.Fatal(e)
	}
	_ = ws.WriteMessage(websocket.BinaryMessage, astNum(nil, 2, 200))
	_, _, _ = ws.ReadMessage()
	ws.Close()
	waitSpeechReleased(t, g)
	if calls.Load() != 0 {
		t.Fatal("malformed first frame made paid upstream connection")
	}
	ws, _, e = speechWS(t, server, speechASTPath, tok)
	if e != nil {
		t.Fatal(e)
	}
	defer ws.Close()
	if e = ws.WriteMessage(websocket.BinaryMessage, fixtureASTStart(uuid.NewString())); e != nil {
		t.Fatal(e)
	}
	_, frame, e := ws.ReadMessage()
	if e != nil || strings.Contains(string(frame), "fixture-speech-key") {
		t.Fatal("AST started metadata not sanitized", e)
	}
	if f, e := readAST(frame); e != nil || !f.numberIs(2, 150) {
		t.Fatal("missing AST started")
	}
	// A realtime session cannot compete for the global voice slot.
	if other, resp, e := speechWS(t, server, speechRealtimePath, tok); e == nil || other != nil || resp == nil || resp.StatusCode != 429 {
		t.Fatal("global speech concurrency violated")
	} else {
		resp.Body.Close()
	}
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("POST", speechTTSPath, tok, "{}"))
	if w.Code != 429 {
		t.Fatal("TTS competed with AST")
	}
	// Text slots remain separate.
	d, _ := s.device(context.Background(), tok)
	if !g.acquire(d) {
		t.Fatal("speech held text slot")
	}
	g.release(d)
	packet := astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, make([]byte, 2560)))
	if e = ws.WriteMessage(websocket.BinaryMessage, packet); e != nil {
		t.Fatal(e)
	}
	_, frame, e = ws.ReadMessage()
	if e != nil || strings.Contains(string(frame), "fixture-speech-key") {
		t.Fatal("AST transcript metadata leaked", e)
	}
	f, e := readAST(frame)
	text, _ := f.str(4, 100)
	if e != nil || text != "fixture transcript" {
		t.Fatal("AST transcript not forwarded")
	}
	if e = ws.WriteMessage(websocket.BinaryMessage, astNum(nil, 2, 102)); e != nil {
		t.Fatal(e)
	}
	_, frame, e = ws.ReadMessage()
	f, _ = readAST(frame)
	if e != nil || !f.numberIs(2, 152) {
		t.Fatal("AST session finish missing", e)
	}
	ws.Close()
	waitSpeechReleased(t, g)
	select {
	case <-stopped:
	case <-time.After(3 * time.Second):
		t.Fatal("upstream not closed")
	}
	ws, _, e = speechWS(t, server, speechASTPath, tok)
	if e != nil {
		t.Fatal(e)
	}
	_ = ws.WriteMessage(websocket.BinaryMessage, fixtureASTStart(uuid.NewString()))
	_, _, e = ws.ReadMessage()
	if e != nil {
		t.Fatal(e)
	}
	ws.Close()
	select {
	case <-stopped:
	case <-time.After(3 * time.Second):
		t.Fatal("cancel did not close AST upstream")
	}
	waitSpeechReleased(t, g)
	if calls.Load() != 2 {
		t.Fatal("unexpected AST upstream count")
	}
}

func TestRealtimeManagedRelayAndSafeOutput(t *testing.T) {
	s, tok, _ := allSpeechFixture(t)
	fake := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u := websocket.Upgrader{}
		ws, e := u.Upgrade(w, r, nil)
		if e != nil {
			t.Error(e)
			return
		}
		defer ws.Close()
		typ, start, e := ws.ReadMessage()
		if e != nil || typ != websocket.TextMessage {
			t.Error("missing realtime start", e)
			return
		}
		if _, _, _, _, e = prepareRealtimeEvent(start, true); e != nil {
			t.Error("invalid rebuilt realtime start")
			return
		}
		_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"session.created","session":{"id":"fixture-speech-key"}}`))
		typ, frame, e := ws.ReadMessage()
		if e != nil || typ != websocket.TextMessage {
			t.Error("missing realtime audio", e)
			return
		}
		if _, audio, _, _, e := prepareRealtimeEvent(frame, false); e != nil || audio != 640 {
			t.Error("wrong audio bytes")
			return
		}
		_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"conversation.item.input_audio_transcription.failed","error":{"code":45000002,"message":"fixture-speech-key"}}`))
		_, frame, e = ws.ReadMessage()
		if e != nil {
			return
		}
		if _, audio, _, _, e := prepareRealtimeEvent(frame, false); e != nil || audio != 640 {
			t.Error("missing next turn after transcription failure")
			return
		}
		_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"response.output_audio.delta","delta":"AAECBA==","secret":"fixture-speech-key"}`))
		_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"response.output_text.delta","delta":"fixture text","secret":"fixture-speech-key"}`))
		_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"error","status_code":45000001,"error":{"message":"fixture-speech-key"}}`))
		_, frame, e = ws.ReadMessage()
		if e != nil {
			return
		}
		if _, _, _, done, e := prepareRealtimeEvent(frame, false); e != nil || !done {
			t.Error("missing session.close")
			return
		}
		_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"session.closed","session":{"id":"fixture-speech-key"}}`))
	}))
	defer fake.Close()
	g := newGateway(s, &http.Client{}, 2)
	var calls atomic.Int32
	g.speechDial = func(ctx context.Context, url string, h http.Header) (*websocket.Conn, *http.Response, error) {
		calls.Add(1)
		if url != speechRealtimeUpstream || h.Get("X-Api-Key") != "fixture-speech-key" || h.Get("X-Api-Resource-Id") != "" || h.Get("X-Api-App-Key") != "" || h.Get("Authorization") != "" {
			t.Error("bad realtime auth")
		}
		return websocket.DefaultDialer.DialContext(ctx, "ws"+strings.TrimPrefix(fake.URL, "http"), nil)
	}
	server := httptest.NewServer(g)
	defer server.Close()
	ws, _, e := speechWS(t, server, speechRealtimePath, tok)
	if e != nil {
		t.Fatal(e)
	}
	_ = ws.WriteMessage(websocket.TextMessage, []byte(strings.Replace(fixtureRTStart, `"model":"1.2.6.1"`, `"model":"1.2.6.1","tools":[]`, 1)))
	_, _, _ = ws.ReadMessage()
	ws.Close()
	waitSpeechReleased(t, g)
	if calls.Load() != 0 {
		t.Fatal("unsupported realtime options opened upstream")
	}
	ws, _, e = speechWS(t, server, speechRealtimePath, tok)
	if e != nil {
		t.Fatal(e)
	}
	defer ws.Close()
	_ = ws.WriteMessage(websocket.TextMessage, []byte(fixtureRTStart))
	_, raw, e := ws.ReadMessage()
	if e != nil || !strings.Contains(string(raw), "session.created") || strings.Contains(string(raw), "fixture-speech-key") {
		t.Fatal("session creation unsafe", e)
	}
	audio := base64.StdEncoding.EncodeToString(make([]byte, 640))
	_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"input_audio_buffer.append","audio":"`+audio+`"}`))
	_, raw, e = ws.ReadMessage()
	var event struct {
		Type  string `json:"type"`
		Error struct {
			Code int `json:"code"`
		} `json:"error"`
	}
	if e != nil || json.Unmarshal(raw, &event) != nil || event.Type != "conversation.item.input_audio_transcription.failed" ||
		event.Error.Code != 45000002 || strings.Contains(string(raw), "fixture-speech-key") {
		t.Fatal("single-turn failure was fatal or leaked upstream details", e)
	}
	_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"input_audio_buffer.append","audio":"`+audio+`"}`))
	for _, want := range []string{"response.output_audio.delta", "fixture text", "45000001"} {
		_, raw, e = ws.ReadMessage()
		if e != nil || !strings.Contains(string(raw), want) || strings.Contains(string(raw), "fixture-speech-key") {
			t.Fatal("realtime response missing or unsafe", e)
		}
	}
	_ = ws.WriteMessage(websocket.TextMessage, []byte(`{"type":"session.close"}`))
	_, raw, e = ws.ReadMessage()
	if e != nil || !strings.Contains(string(raw), "session.closed") || strings.Contains(string(raw), "fixture-speech-key") {
		t.Fatal("realtime terminal unsafe", e)
	}
	ws.Close()
	waitSpeechReleased(t, g)
	if calls.Load() != 1 {
		t.Fatal("unexpected realtime upstream count")
	}
	rows, e := s.listSpeechDiagnostics(context.Background())
	if e != nil || len(rows) != 2 || !strings.Contains(strings.Join(rows[1], " "), "45000001") {
		t.Fatal("missing safe realtime diagnosis", e)
	}
}

func TestTranscriptionFailureBeforeReadyTerminatesSession(t *testing.T) {
	var ready atomic.Bool
	output := liveOutput{cap: "realtime", ready: &ready}
	raw := []byte(`{"type":"conversation.item.input_audio_transcription.failed","error":{"code":45000002}}`)
	_, terminal, failed, code, err := output.next(websocket.TextMessage, raw)
	if err != nil || !terminal || !failed || ready.Load() || code != 45000002 {
		t.Fatal("a failure before session.created cannot be recovered", err)
	}
}

func TestRealtimeInstructionsShareTextBudget(t *testing.T) {
	var ready atomic.Bool
	now := time.Now()
	input := newLiveInput("realtime", &ready, now)
	start := strings.Replace(fixtureRTStart, "fixture instructions", strings.Repeat("语", 4000), 1)
	if _, e := input.start([]byte(start), uuid.NewString()); e != nil {
		t.Fatal(e)
	}
	ready.Store(true)
	commit := func(text string) error {
		_, e := input.next(websocket.TextMessage, []byte(`{"type":"speech_text_buffer.commit","text":"`+text+`"}`), now)
		return e
	}
	if e := commit(strings.Repeat("译", 1000)); e != nil {
		t.Fatal(e)
	}
	if commit("a") == nil {
		t.Fatal("initial instructions were not counted toward session text limit")
	}
}

func TestLiveQuotaValidationAndSafeDiagnostic(t *testing.T) {
	s, tok, _ := allSpeechFixture(t)
	ctx := context.Background()
	d, e := s.device(ctx, tok)
	if e != nil {
		t.Fatal(e)
	}
	now := time.Date(2026, 12, 26, 12, 0, 0, 0, time.UTC)
	for i := 0; i < 4; i++ {
		cap := "ast"
		if i%2 != 0 {
			cap = "realtime"
		}
		if e = s.reserveLive(ctx, d, cap, now); e != nil {
			t.Fatal(e)
		}
	}
	if e = s.reserveLive(ctx, d, "ast", now); !errors.Is(e, errQuota) {
		t.Fatal("shared live quota not enforced", e)
	}
	s.settleLive(d, now, 30*time.Second)
	s.settleLive(d, now, 30*time.Second)
	if e = s.reserveLive(ctx, d, "realtime", now); e != nil {
		t.Fatal("reservation not settled", e)
	}
	if !s.liveAllowed(ctx, d, "realtime") {
		t.Fatal("configured live route denied")
	}
	if e = s.setSpeech(ctx, speechCredentials{}, []string{"tts", "asr", "ast"}); e != nil {
		t.Fatal(e)
	}
	if s.liveAllowed(ctx, d, "realtime") {
		t.Fatal("live revocation not enforced")
	}
	// HTTP diagnostics use only allowlisted numeric metadata and a shaped log-id.
	p, e := s.provider(ctx, "speech")
	if e != nil {
		t.Fatal(e)
	}
	c, e := decodeSpeech(p.key)
	if e != nil {
		t.Fatal(e)
	}
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		res := reply(403, "application/json", `{"error":"fixture-speech-key"}`)
		res.Header.Set("X-Api-Status-Code", "45000001")
		res.Header.Set("X-Tt-Logid", "202612261923070FACFE6D19421815D605")
		res.Header.Set("X-Api-Message", "fixture-speech-key")
		return res, nil
	})}, 2)
	body := `{"user":{"uid":"fixture"},"req_params":{"text":"fixture text","speaker":"zh_female_vv_uranus_bigtts","audio_params":{"format":"pcm","sample_rate":24000}}}`
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("POST", speechTTSPath, tok, body))
	if w.Code != 403 || w.Header().Get("X-Api-Status-Code") != "45000001" || w.Header().Get("X-Tt-Logid") == "" || w.Header().Get("X-Api-Message") != "" || strings.Contains(w.Body.String(), "fixture-speech-key") {
		t.Fatal("TTS error diagnostic unsafe")
	}
	diag, e := s.listSpeechDiagnostics(ctx)
	if e != nil || len(diag) != 2 {
		t.Fatal("safe diagnostic not stored", e)
	}
	serialized, _ := json.Marshal(diag)
	if strings.Contains(string(serialized), "fixture-speech-key") || strings.Contains(string(serialized), "fixture text") {
		t.Fatal("sensitive payload persisted")
	}
	resp := &http.Response{StatusCode: 403, Header: http.Header{"X-Tt-Logid": []string{"fixture-speech-key"}, "X-Api-Status-Code": []string{"fixture text"}}, Body: io.NopCloser(strings.NewReader(""))}
	safe := makeSpeechDiagnostic("ast", c, resp, 0)
	if safe.logID != "" || safe.providerCode != 0 {
		t.Fatal("invalid diagnostics accepted")
	}
	if e = s.revoke(ctx, d.id); e != nil {
		t.Fatal(e)
	}
	if s.liveAllowed(ctx, d, "ast") {
		t.Fatal("revoked device retained live access")
	}
	if e = s.reserveLive(ctx, d, "ast", now); !errors.Is(e, errMissing) {
		t.Fatal("revoked device obtained allowance")
	}
}

func TestLiveUpstreamHandshakeFailureIsSanitized(t *testing.T) {
	s, tok, _ := allSpeechFixture(t)
	g := newGateway(s, &http.Client{}, 2)
	var calls atomic.Int32
	g.speechDial = func(ctx context.Context, url string, h http.Header) (*websocket.Conn, *http.Response, error) {
		calls.Add(1)
		if h.Get("X-Api-Key") != "fixture-speech-key" || h.Get("Authorization") != "" {
			t.Error("credential boundary")
		}
		return nil, &http.Response{StatusCode: 403, Header: http.Header{"X-Api-Status-Code": {"45000001"}, "X-Tt-Logid": {"202612261923070FACFE6D19421815D605"}, "X-Api-Message": {"fixture-speech-key"}}, Body: io.NopCloser(strings.NewReader("fixture-speech-key"))}, errors.New("synthetic upstream denial")
	}
	server := httptest.NewServer(g)
	defer server.Close()
	for _, x := range []struct {
		path  string
		typ   int
		start []byte
	}{
		{speechASTPath, websocket.BinaryMessage, fixtureASTStart(uuid.NewString())},
		{speechRealtimePath, websocket.TextMessage, []byte(fixtureRTStart)},
	} {
		ws, _, e := speechWS(t, server, x.path, tok)
		if e != nil {
			t.Fatal(e)
		}
		if e = ws.WriteMessage(x.typ, x.start); e != nil {
			t.Fatal(e)
		}
		typ, raw, e := ws.ReadMessage()
		if e != nil || typ != x.typ || !strings.Contains(string(raw), "403") || !strings.Contains(string(raw), "45000001") || strings.Contains(string(raw), "fixture-speech-key") {
			t.Fatal("upstream denial not safely delivered", e)
		}
		if x.path == speechASTPath {
			f, e := readAST(raw)
			if e != nil || !f.numberIs(2, 153) {
				t.Fatal("AST did not receive native failure")
			}
		} else if !strings.Contains(string(raw), `"type":"error"`) {
			t.Fatal("realtime did not receive native failure")
		}
		ws.Close()
		waitSpeechReleased(t, g)
	}
	if calls.Load() != 2 {
		t.Fatal("unexpected retry or fallback")
	}
	rows, e := s.listSpeechDiagnostics(context.Background())
	if e != nil || len(rows) != 3 {
		t.Fatal("missing per-route diagnosis", e)
	}
	for _, r := range rows[1:] {
		if r[4] != "403" || r[5] != "45000001" || strings.Contains(strings.Join(r, " "), "fixture-speech-key") {
			t.Fatal("bad safe diagnostic")
		}
	}
}
func TestStrictLiveProtocolAndAudioLimits(t *testing.T) {
	id := uuid.NewString()
	if _, e := prepareASTStart(astStr(fixtureASTStart(id), 9, "unsupported credential"), uuid.NewString()); e == nil {
		t.Fatal("arbitrary AST field accepted")
	}
	for _, bad := range [][]byte{
		astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, []byte{1, 2, 3})),
		astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, make([]byte, 6402))),
		astNum(nil, 2, 201),
	} {
		if _, _, _, e := prepareASTEvent(bad); e == nil {
			t.Fatal("invalid AST audio/config accepted")
		}
	}
	for _, bad := range []string{
		strings.Replace(fixtureRTStart, `"model":"1.2.6.1"`, `"model":"different-model"`, 1),
		strings.Replace(fixtureRTStart, "zh_female_vv_uranus_bigtts", "custom-voice", 1),
		strings.Replace(fixtureRTStart, `"model":"1.2.6.1"`, `"model":"1.2.6.1","tools":[]`, 1),
	} {
		if _, _, _, _, e := prepareRealtimeEvent([]byte(bad), true); e == nil {
			t.Fatal("arbitrary realtime option accepted")
		}
	}
	if _, _, _, _, e := prepareRealtimeEvent([]byte(`{"type":"input_audio_buffer.append","audio":"AQID"}`), false); e == nil {
		t.Fatal("odd PCM accepted")
	}
	var ready atomic.Bool
	now := time.Now()
	input := newLiveInput("ast", &ready, now)
	packet := astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, make([]byte, 6400)))
	if _, e := input.next(websocket.BinaryMessage, packet, now); e == nil {
		t.Fatal("audio before ready accepted")
	}
	ready.Store(true)
	for i := 0; i < 10; i++ {
		if _, e := input.next(websocket.BinaryMessage, packet, now); e != nil {
			t.Fatal(e)
		}
	}
	if _, e := input.next(websocket.BinaryMessage, packet, now); e == nil {
		t.Fatal("unbounded AST burst accepted")
	}
}

func TestRealtimeEmptyBoundaries(t *testing.T) {
	for _, raw := range []string{`{"type":"response.output_audio.delta","delta":""}`, `{"type":"response.output_text.delta"}`, `{"type":"conversation.item.input_audio_transcription.completed","private":"secret"}`} {
		out, n, _, end, failed, _, err := sanitizeRealtimeResponse([]byte(raw))
		if err != nil || n != 0 || end || failed || strings.Contains(string(out), "secret") {
			t.Fatal("empty boundary rejected or leaked")
		}
	}
	for _, raw := range []string{`{"type":"response.output_audio.delta","delta":"!"}`, `{"type":"conversation.item.input_audio_transcription.completed","transcript":{}}`} {
		if _, _, _, _, _, _, err := sanitizeRealtimeResponse([]byte(raw)); err == nil {
			t.Fatal("invalid payload accepted")
		}
	}
}

func TestASTEmptyCaptionsKeepStreamOpen(t *testing.T) {
	for _, ev := range []uint64{651, 652, 654, 655, 352} {
		frame := astNum(nil, 2, ev)
		out, _, _, end, failed, _, err := sanitizeASTResponse(frame)
		if err != nil || end || failed || len(out) != 0 {
			t.Fatalf("empty event %d closed session", ev)
		}
		if ev == 352 {
			continue
		}
		for _, bad := range [][]byte{astNum(frame, 4, 1), astBytes(frame, 4, []byte{255}), astBytes(frame, 4, make([]byte, 16385))} {
			if _, _, _, _, _, _, err := sanitizeASTResponse(bad); err == nil {
				t.Fatal("malformed caption accepted")
			}
		}
	}
}

func TestDeviceUsageExemption(t *testing.T) {
	s, tok, _ := allSpeechFixture(t)
	ctx := context.Background()
	d, err := s.device(ctx, tok)
	if err != nil {
		t.Fatal(err)
	}
	d.rpm, d.daily, d.parallel = 1, 1, 1
	now := time.Now()
	t.Setenv("LUMO_UNLIMITED_DEVICE", d.id)
	if (device{id: d.id + "-other"}).unlimitedUsage() {
		t.Fatal("scope")
	}
	g := newGateway(s, nil, 2)
	if !g.acquire(d) || !g.acquire(d) || g.acquire(d) {
		t.Fatal("shared slots")
	}
	for i := 0; i < 2; i++ {
		if err = s.reserve(ctx, d, now); err != nil {
			t.Fatal(err)
		}
	}
	if err = s.reserveSpeech(ctx, d, "tts", ttsMaxChars+1, now); err == nil {
		t.Fatal("oversize")
	}
	if err = s.reserveSpeech(ctx, d, "tts", 1, now); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 25; i++ {
		if err = s.reserveLive(ctx, d, "ast", now); err != nil {
			t.Fatal(err)
		}
	}
	t.Setenv("LUMO_UNLIMITED_DEVICE", "other")
	if !errors.Is(s.reserveLive(ctx, d, "realtime", now), errQuota) || !errors.Is(s.reserve(ctx, d, now), errQuota) {
		t.Fatal("metering lost")
	}
	t.Setenv("LUMO_UNLIMITED_DEVICE", "other, "+d.id+" , third")
	if !d.unlimitedUsage() || (device{id: "missing"}).unlimitedUsage() {
		t.Fatal("multi-device exemption")
	}
	if liveErrorStage(errASTTranscript) != "ast_transcript" || liveErrorStage(errRealtimePCM) != "provider_audio" {
		t.Fatal("error stage mapping")
	}
	if err = s.revoke(ctx, d.id); err != nil {
		t.Fatal(err)
	}
	if !errors.Is(s.reserveLive(ctx, d, "ast", now), errMissing) {
		t.Fatal("revocation")
	}
}
