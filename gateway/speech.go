package main

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"log"
	"mime"
	"net/http"
	"net/http/httptrace"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

const (
	speechTTSPath          = "/providers/speech/v1/tts"
	speechASRPath          = "/providers/speech/v1/asr"
	speechStatusPath       = "/providers/speech/v1/status"
	speechASTPath          = "/providers/speech/v1/ast"
	speechRealtimePath     = "/providers/speech/v1/realtime"
	speechTTSUpstream      = speechRoot + "/api/v3/tts/unidirectional"
	speechASRUpstream      = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream"
	speechASTUpstream      = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
	speechRealtimeUpstream = "wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue"
	astResource            = "volc.service_type.10053"
	realtimeResource       = "volc.speech.dialog"
	realtimeLegacyAppKey   = "PlgvMymc7f3tQnJ6" // vendor-published protocol constant, not a user credential
	ttsResource            = "seed-tts-2.0"
	asrDefaultResource     = "volc.seedasr.sauc.duration"
	ttsMaxChars            = 1000
	ttsDailyChars          = 5000
	asrMaxSeconds          = 60
	asrDailySeconds        = 600
	asrPCMBytesPerSecond   = 32000
	asrMaxBytes            = asrMaxSeconds*asrPCMBytesPerSecond + 44
	speechMaxFrame         = 256 << 10
	speechMaxResponse      = 12 << 20
)

var asrResources = map[string]bool{
	asrDefaultResource: true, "volc.seedasr.sauc.concurrent": true,
	"volc.bigasr.sauc.duration": true, "volc.bigasr.sauc.concurrent": true,
}
var ttsSpeakers = map[string]bool{
	"zh_female_vv_uranus_bigtts": true, "zh_male_m191_uranus_bigtts": true,
}
var speechLanguage = regexp.MustCompile(`^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}$`)

type speechCredentials struct {
	APIKey              string `json:"api_key,omitempty"`
	AppID               string `json:"app_id,omitempty"`
	AccessToken         string `json:"access_token,omitempty"`
	ASRResource         string `json:"asr_resource"`
	RealtimeAppID       string `json:"realtime_app_id,omitempty"`
	RealtimeAccessToken string `json:"realtime_access_token,omitempty"`
}

func (c speechCredentials) String() string { return "speech credentials <redacted>" }
func validSpeechSecret(s string) bool {
	if len(s) < 1 || len(s) > 1024 {
		return false
	}
	for _, r := range s {
		if r <= 0x20 || r >= 0x7f {
			return false
		}
	}
	return true
}
func (c speechCredentials) valid() bool {
	modern := validSpeechSecret(c.APIKey) && c.AppID == "" && c.AccessToken == "" && c.RealtimeAppID == "" && c.RealtimeAccessToken == ""
	legacyRT := c.RealtimeAppID == "" && c.RealtimeAccessToken == "" || validSpeechSecret(c.RealtimeAppID) && validSpeechSecret(c.RealtimeAccessToken)
	legacy := c.APIKey == "" && validSpeechSecret(c.AppID) && validSpeechSecret(c.AccessToken) && legacyRT
	return (modern || legacy) && asrResources[c.ASRResource]
}
func (c speechCredentials) supports(cap string) bool {
	return c.valid() && speechCapability(cap) && (cap != "realtime" || c.APIKey != "" || c.RealtimeAppID != "" && c.RealtimeAccessToken != "")
}
func decodeSpeech(key string) (speechCredentials, error) {
	var c speechCredentials
	b, e := base64.RawURLEncoding.DecodeString(key)
	if e != nil || len(b) > 3072 {
		return c, errors.New("invalid speech credentials")
	}
	defer clear(b)
	if !decodeStrict(b, &c) || !c.valid() {
		return speechCredentials{}, errors.New("invalid speech credentials")
	}
	return c, nil
}
func validSpeechEncoded(key string) bool { _, e := decodeSpeech(key); return e == nil }
func speechCapability(m string) bool {
	return m == "tts" || m == "asr" || m == "ast" || m == "realtime"
}
func validSpeechModels(models []string) bool {
	if len(models) == 1 && models[0] == "disabled" {
		return true
	}
	if len(models) < 1 || len(models) > 4 {
		return false
	}
	seen := map[string]bool{}
	for _, m := range models {
		if !speechCapability(m) || seen[m] {
			return false
		}
		seen[m] = true
	}
	return true
}
func (s *store) setSpeech(ctx context.Context, c speechCredentials, models []string) error {
	// An omitted credential preserves a configured key. Explicitly supplied primary
	// credentials must be complete and never silently choose between auth modes.
	prior, err := s.provider(ctx, "speech")
	if err != nil && !errors.Is(err, errMissing) {
		return err
	}
	var old speechCredentials
	if err == nil {
		old, err = decodeSpeech(prior.key)
		if err != nil {
			return err
		}
	}
	if c.APIKey == "" && c.AppID == "" && c.AccessToken == "" {
		c.APIKey, c.AppID, c.AccessToken = old.APIKey, old.AppID, old.AccessToken
	}
	if c.ASRResource == "" {
		c.ASRResource = old.ASRResource
	}
	if c.ASRResource == "" {
		c.ASRResource = asrDefaultResource
	}
	if c.APIKey == "" && c.RealtimeAppID == "" && c.RealtimeAccessToken == "" {
		c.RealtimeAppID, c.RealtimeAccessToken = old.RealtimeAppID, old.RealtimeAccessToken
	}
	if models == nil {
		if len(prior.models) > 0 {
			models = prior.models
		} else {
			models = []string{"tts", "asr"}
		}
	}
	if len(models) == 0 {
		models = []string{"disabled"}
	}
	if !c.valid() || !validSpeechModels(models) {
		return errors.New("invalid speech credentials or capabilities")
	}
	for _, m := range models {
		if m != "disabled" && !c.supports(m) {
			return errors.New("explicit realtime legacy credentials required")
		}
	}
	b, e := json.Marshal(c)
	if e != nil {
		return e
	}
	defer clear(b)
	return s.setProvider(ctx, "speech", speechRoot, base64.RawURLEncoding.EncodeToString(b), models)
}
func (c speechCredentials) resource(cap string) string {
	switch cap {
	case "tts":
		return ttsResource
	case "asr":
		return c.ASRResource
	case "ast":
		return astResource
	case "realtime":
		return realtimeResource
	}
	return ""
}
func (c speechCredentials) headers(cap string) http.Header {
	h := make(http.Header)
	if c.APIKey != "" {
		h.Set("X-Api-Key", c.APIKey)
	} else {
		switch cap {
		case "asr":
			h.Set("X-Api-App-Key", c.AppID)
			h.Set("X-Api-Access-Key", c.AccessToken)
		case "realtime":
			h.Set("X-Api-App-Id", c.RealtimeAppID)
			h.Set("X-Api-Access-Key", c.RealtimeAccessToken)
			h.Set("X-Api-App-Key", realtimeLegacyAppKey)
		default:
			h.Set("X-Api-App-Id", c.AppID)
			h.Set("X-Api-Access-Key", c.AccessToken)
		}
	}
	h.Set("X-Api-Request-Id", uuid.NewString())
	// Modern realtime uses only API Key, not legacy resource/auth headers.
	if cap != "realtime" || c.APIKey == "" {
		h.Set("X-Api-Resource-Id", c.resource(cap))
	}
	if cap == "asr" {
		h.Set("X-Api-Sequence", "-1")
	}
	return h
}

// No permissive JSON or arbitrary upstream fields are accepted for the speech route.
func decodeStrict(b []byte, out any) bool {
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	if d.Decode(out) != nil {
		return false
	}
	var extra any
	return errors.Is(d.Decode(&extra), io.EOF)
}

type speechTTSBody struct {
	User struct {
		UID string `json:"uid"`
	} `json:"user"`
	Req struct {
		Text    string `json:"text"`
		Speaker string `json:"speaker"`
		Audio   struct {
			Format     string `json:"format"`
			SampleRate int    `json:"sample_rate"`
		} `json:"audio_params"`
	} `json:"req_params"`
}

func prepareTTS(body []byte) ([]byte, int, error) {
	return prepareTTSFormat(body, false)
}

func prepareTTSFormat(body []byte, compact bool) ([]byte, int, error) {
	var b speechTTSBody
	if !decodeStrict(body, &b) || !utf8.Valid(body) || strings.TrimSpace(b.Req.Text) == "" ||
		b.Req.Audio.Format != "pcm" || b.Req.Audio.SampleRate != 24000 || !ttsSpeakers[b.Req.Speaker] {
		return nil, 0, errors.New("invalid speech request")
	}
	n := utf8.RuneCountInString(b.Req.Text)
	if n > ttsMaxChars {
		return nil, 0, errors.New("speech text limit")
	}
	b.User.UID = "lumo"
	// Only negotiated short reads are assembled and decoded locally.
	if compact && n <= 60 {
		b.Req.Audio.Format = "mp3"
	}
	// A trusted short-clip request can use 32 kbps. Keep the extra knobs
	// out of the strictly validated client schema.
	if b.Req.Audio.Format == "mp3" {
		audio := map[string]any{"format": "mp3", "sample_rate": 24000, "bit_rate": 32000}
		out, err := json.Marshal(map[string]any{
			"user": b.User,
			"req_params": map[string]any{
				"text": b.Req.Text, "speaker": b.Req.Speaker,
				"audio_params": audio,
				"additions":    `{"disable_default_bit_rate":true}`,
			},
		})
		return out, n, err
	}
	data, e := json.Marshal(b)
	return data, n, e
}

// A random ID lives for one app process. It only allows waiting for the
// previous call to finish. It grants no access and cannot displace a caller.
type realtimeOwner struct {
	device, client string
	released       chan struct{}
	waiting        bool // protected by gateway.mu
}

func (g *gateway) takeSpeech(deviceID, clientID string) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.speechActive {
		return false
	}
	g.speechActive = true
	if clientID != "" {
		g.realtimeOwner = &realtimeOwner{device: deviceID, client: clientID, released: make(chan struct{})}
	}
	return true
}

func (g *gateway) releaseSpeech() {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.speechActive = false
	if owner := g.realtimeOwner; owner != nil {
		g.realtimeOwner = nil
		close(owner.released)
	}
}

// One waiter per active socket, never holding mu over the wait. The regular
// single-slot check still applies, including if another request wins the race.
func (g *gateway) waitForRedial(ctx context.Context, deviceID, clientID string, grace time.Duration) bool {
	g.mu.Lock()
	owner := g.realtimeOwner
	if owner == nil || owner.waiting || owner.device != deviceID || owner.client != clientID {
		g.mu.Unlock()
		return false
	}
	owner.waiting = true
	g.mu.Unlock()

	timer := time.NewTimer(grace)
	defer timer.Stop()
	select {
	case <-ctx.Done():
	case <-owner.released:
	case <-timer.C:
	}
	g.mu.Lock()
	owner.waiting = false
	g.mu.Unlock()
	return true
}

func (s *store) reserveSpeech(ctx context.Context, d device, cap string, n int, now time.Time) error {
	tx, e := s.db.BeginTx(ctx, nil)
	if e != nil {
		return e
	}
	defer tx.Rollback()
	var active int
	if e = tx.QueryRowContext(ctx, "SELECT COUNT(*) FROM devices WHERE id=? AND revoked=0", d.id).Scan(&active); e != nil {
		return e
	}
	if active != 1 {
		return errMissing
	}
	day := now.Unix() / 86400
	_, e = tx.ExecContext(ctx, "INSERT INTO speech_day(device,day) VALUES(?,?) ON CONFLICT(device,day) DO NOTHING", d.id, day)
	if e != nil {
		return e
	}
	var chars, seconds, tr, ar int
	if e = tx.QueryRowContext(ctx, "SELECT tts_chars,asr_seconds,tts_requests,asr_requests FROM speech_day WHERE device=? AND day=?", d.id, day).Scan(&chars, &seconds, &tr, &ar); e != nil {
		return e
	}
	if !d.unlimitedUsage() && tr+ar >= 120 {
		return errQuota
	}
	switch cap {
	case "tts":
		if n < 1 || n > ttsMaxChars || (!d.unlimitedUsage() && chars+n > ttsDailyChars) {
			return errQuota
		}
		_, e = tx.ExecContext(ctx, "UPDATE speech_day SET tts_chars=tts_chars+?,tts_requests=tts_requests+1 WHERE device=? AND day=?", n, d.id, day)
	case "asr":
		if n != asrMaxSeconds || (!d.unlimitedUsage() && seconds+n > asrDailySeconds) {
			return errQuota
		}
		_, e = tx.ExecContext(ctx, "UPDATE speech_day SET asr_seconds=asr_seconds+?,asr_requests=asr_requests+1 WHERE device=? AND day=?", n, d.id, day)
	default:
		return errors.New("unknown speech capability")
	}
	if e != nil {
		return e
	}
	_, e = tx.ExecContext(ctx, "DELETE FROM speech_day WHERE day<?", day-31)
	if e != nil {
		return e
	}
	return tx.Commit()
}
func (s *store) settleASR(d device, now time.Time, used int) {
	if used < 1 {
		used = 1
	}
	if used > asrMaxSeconds {
		used = asrMaxSeconds
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	_, _ = s.db.ExecContext(ctx, "UPDATE speech_day SET asr_seconds=MAX(0,asr_seconds-?) WHERE device=? AND day=?", asrMaxSeconds-used, d.id, now.Unix()/86400)
}
func (s *store) listSpeechUsage(ctx context.Context) ([][]string, error) {
	return s.queryRows(ctx, 9, `SELECT u.device,date(u.day*86400,'unixepoch'),COALESCE(d.tts_requests,0),COALESCE(d.tts_chars,0),COALESCE(d.asr_requests,0),COALESCE(d.asr_seconds,0),COALESCE(l.ast_requests,0),COALESCE(l.realtime_requests,0),COALESCE(l.reserved_seconds,0) FROM (SELECT device,day FROM speech_day UNION SELECT device,day FROM speech_live_day) u LEFT JOIN speech_day d ON d.device=u.device AND d.day=u.day LEFT JOIN speech_live_day l ON l.device=u.device AND l.day=u.day ORDER BY u.day DESC,u.device`, []string{"DEVICE", "UTC_DAY", "TTS_REQUESTS", "TTS_CHARS", "ASR_REQUESTS", "ASR_RESERVED_SECONDS", "AST_REQUESTS", "REALTIME_REQUESTS", "LIVE_RESERVED_SECONDS"})
}
func speechQuotaError(w http.ResponseWriter, e error) {
	if errors.Is(e, errQuota) {
		respondError(w, 429, "device speech daily allowance exceeded")
	} else {
		authError(w, e)
	}
}

func (g *gateway) serveSpeech(w http.ResponseWriter, r *http.Request) {
	if r.URL.RawPath != "" || r.URL.RawQuery != "" || strings.Contains(r.URL.Path, "//") {
		respondError(w, 404, "speech route not supported")
		return
	}
	var cap string
	switch {
	case r.URL.Path == speechStatusPath && r.Method == http.MethodGet:
		cap = "status"
	case r.URL.Path == speechTTSPath && r.Method == http.MethodPost:
		cap = "tts"
	case r.URL.Path == speechASRPath && r.Method == http.MethodGet && websocket.IsWebSocketUpgrade(r):
		cap = "asr"
	case r.URL.Path == speechASTPath && r.Method == http.MethodGet && websocket.IsWebSocketUpgrade(r):
		cap = "ast"
	case r.URL.Path == speechRealtimePath && r.Method == http.MethodGet && websocket.IsWebSocketUpgrade(r):
		cap = "realtime"
	default:
		respondError(w, 404, "speech route not supported")
		return
	}
	d, e := g.accounts.forInference(r.Context(), speechBearer(r))
	if e != nil {
		authError(w, e)
		return
	}
	clientID := ""
	if v := r.Header.Get("X-Lumo-Voice-Client"); cap == "realtime" && len(v) == 36 && nativeSpeechUpgrade(r) {
		if parsed, err := uuid.Parse(v); err == nil && parsed != uuid.Nil {
			clientID = parsed.String()
		}
	}
	if clientID != "" && g.waitForRedial(r.Context(), d.id, clientID, 5*time.Second) {
		if r.Context().Err() != nil {
			return
		}
		// Authorization, membership and provider selection may have changed.
		d, e = g.accounts.forInference(r.Context(), speechBearer(r))
		if e != nil {
			authError(w, e)
			return
		}
	}
	if !contains(d.providers, "speech") {
		respondError(w, 403, "speech not authorized for this device")
		return
	}
	p, e := g.s.provider(r.Context(), "speech")
	if e != nil || !validSpeechModels(p.models) {
		respondError(w, 503, "speech provider not configured")
		return
	}
	c, e := decodeSpeech(p.key)
	if e != nil {
		respondError(w, 503, "speech provider unavailable")
		return
	}
	allowed := func(cap string) bool { return p.allowsModel(cap) && c.supports(cap) && d.allowsModel("speech", cap) }
	if cap == "status" {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]bool{"tts": allowed("tts"), "asr": allowed("asr"), "ast": allowed("ast"), "realtime": allowed("realtime")})
		return
	}
	if !allowed(cap) {
		respondError(w, 403, "speech capability not authorized")
		return
	}
	if !g.takeSpeech(d.id, clientID) {
		w.Header().Set("Retry-After", "3")
		respondError(w, 429, "voice session limit")
		return
	}
	defer g.releaseSpeech()
	if cap == "tts" {
		g.handleTTS(w, r, d, c)
		return
	}
	if cap == "asr" {
		g.handleASR(w, r, d, c)
		return
	}
	if cap != "realtime" || !allowed("asr") {
		r.Header.Del(recoveryHeader)
	}
	g.handleLiveSpeech(w, r, d, c, cap)
}
func (g *gateway) handleTTS(w http.ResponseWriter, r *http.Request, d device, c speechCredentials) {
	started := time.Now()
	ct, _, e := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if e != nil || ct != "application/json" || r.Header.Get("Content-Encoding") != "" {
		respondError(w, 415, "speech JSON required")
		return
	}
	body, e := io.ReadAll(http.MaxBytesReader(w, r.Body, 16<<10))
	if e != nil {
		respondError(w, 413, "speech request too large")
		return
	}
	compact := r.Header.Get("X-Lumo-Clip") == "mp3"
	payload, n, e := prepareTTSFormat(body, compact)
	if e != nil {
		respondError(w, 400, "invalid speech text, speaker or audio format")
		return
	}
	now := time.Now()
	if e = g.s.reserveSpeech(r.Context(), d, "tts", n, now); e != nil {
		speechQuotaError(w, e)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
	defer cancel()
	req, e := http.NewRequestWithContext(ctx, http.MethodPost, speechTTSUpstream, bytes.NewReader(payload))
	if e != nil {
		respondError(w, 502, "speech upstream unavailable")
		return
	}
	req.Header = c.headers("tts")
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")
	var reused atomic.Bool
	var connected, sent atomic.Int64
	trace := &httptrace.ClientTrace{
		GotConn: func(info httptrace.GotConnInfo) {
			reused.Store(info.Reused)
			connected.Store(time.Since(started).Milliseconds())
		},
		WroteRequest: func(info httptrace.WroteRequestInfo) {
			sent.Store(time.Since(started).Milliseconds())
		},
	}
	req = req.WithContext(httptrace.WithClientTrace(req.Context(), trace))
	resp, e := g.http.Do(req)
	headers := time.Since(started).Milliseconds()
	var first, forwarded int64
	defer func() {
		log.Printf("tts_time utc_ms=%d reused=%t connected_ms=%d sent_ms=%d headers_ms=%d first_ms=%d flushed_ms=%d total_ms=%d", started.UnixMilli(), reused.Load(), connected.Load(), sent.Load(), headers, first, forwarded, time.Since(started).Milliseconds())
	}()
	if e != nil {
		respondError(w, 502, "speech upstream unavailable")
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		diag := g.speechFailure("tts", c, resp, 0)
		speechUpstreamError(w, diag)
		return
	}
	media, _, e := mime.ParseMediaType(resp.Header.Get("Content-Type"))
	if e != nil || !(media == "application/json" || media == "application/x-ndjson" || media == "text/plain" || media == "text/event-stream") || resp.ContentLength > speechMaxResponse {
		respondError(w, 502, "unexpected speech response")
		return
	}
	// Normalize upstream chunks into bounded newline-delimited JSON, stripping
	// untrusted error messages and metadata that could echo credentials.
	// The client decodes only complete clips. Coalesce bounded MP3 frames
	// into one response to avoid extra flushes and base64 on the long hop.
	binaryClip := compact && n <= 60 && r.Header.Get("X-Lumo-Transport") == "clip-v1"
	var audio bytes.Buffer
	if compact && n <= 60 {
		w.Header().Set("X-Lumo-Clip", "mp3")
	}
	w.Header().Set("Content-Type", "application/x-ndjson")
	w.Header().Set("X-Accel-Buffering", "no")
	controller := http.NewResponseController(w)
	if !binaryClip {
		w.WriteHeader(200)
		if e = controller.Flush(); e != nil {
			return
		}
	}
	scanner := bufio.NewScanner(io.LimitReader(resp.Body, speechMaxResponse+1))
	scanner.Buffer(make([]byte, 4096), 1<<20)
	var total int64
	for scanner.Scan() {
		line := strings.TrimSpace(scanner.Text())
		total += int64(len(scanner.Bytes()) + 1)
		if total > speechMaxResponse {
			panic(http.ErrAbortHandler)
		}
		if line == "" || strings.HasPrefix(line, "event:") {
			continue
		}
		line = strings.TrimSpace(strings.TrimPrefix(line, "data:"))
		var event struct {
			Code *int    `json:"code"`
			Data *string `json:"data"`
		}
		if json.Unmarshal([]byte(line), &event) != nil || event.Code == nil {
			panic(http.ErrAbortHandler)
		}
		code := *event.Code
		var data *string
		if code == 0 || code == 20000000 {
			data = event.Data
			if data != nil {
				pcm, decodeErr := base64.StdEncoding.DecodeString(*data)
				if decodeErr != nil {
					panic(http.ErrAbortHandler)
				}
				if binaryClip {
					if len(pcm) > 576000-audio.Len() {
						respondError(w, 502, "speech clip too large")
						return
					}
					audio.Write(pcm)
				}
			}
		}
		if data != nil && len(*data) > 0 && first == 0 {
			first = time.Since(started).Milliseconds()
		}
		sanitized := map[string]any{"code": code, "data": data}
		if code != 0 && code != 20000000 {
			g.speechFailure("tts", c, resp, code)
			sanitized["message"] = "speech upstream failed"
		}
		if binaryClip && code == 0 {
			continue
		}
		if binaryClip && code == 20000000 {
			if audio.Len() == 0 {
				respondError(w, 502, "empty speech clip")
				return
			}
			w.Header().Set("Content-Type", "audio/mpeg")
			w.Header().Set("Cache-Control", "no-store")
			w.Header().Set("X-Lumo-Transport", "clip-v1")
			w.Header().Set("X-Lumo-Upstream-Ms", strconv.FormatInt(time.Since(started).Milliseconds(), 10))
			w.Header().Set("Content-Length", strconv.Itoa(audio.Len()))
			_ = controller.SetWriteDeadline(time.Now().Add(15 * time.Second))
			defer controller.SetWriteDeadline(time.Time{})
			if _, err := w.Write(audio.Bytes()); err != nil || controller.Flush() != nil {
				panic(http.ErrAbortHandler)
			}
			forwarded = time.Since(started).Milliseconds()
			return
		}
		_ = controller.SetWriteDeadline(time.Now().Add(15 * time.Second))
		if e = json.NewEncoder(w).Encode(sanitized); e != nil || controller.Flush() != nil {
			panic(http.ErrAbortHandler)
		}
		if first > 0 && forwarded == 0 {
			forwarded = time.Since(started).Milliseconds()
		}
		_ = controller.SetWriteDeadline(time.Time{})
		if code == 20000000 || code != 0 {
			return
		}
	}
	// A stream that ends before the documented terminal success code is incomplete.
	panic(http.ErrAbortHandler)
}

type speechDialer func(context.Context, string, http.Header) (*websocket.Conn, *http.Response, error)

func defaultSpeechDial(ctx context.Context, target string, headers http.Header) (*websocket.Conn, *http.Response, error) {
	d := websocket.Dialer{NetDialContext: safeDial, HandshakeTimeout: 10 * time.Second, ReadBufferSize: 4096, WriteBufferSize: 4096}
	return d.DialContext(ctx, target, headers)
}

type asrStart struct {
	User struct {
		UID string `json:"uid"`
	} `json:"user"`
	Audio struct {
		Format   string `json:"format"`
		Codec    string `json:"codec"`
		Rate     int    `json:"rate"`
		Bits     int    `json:"bits"`
		Channel  int    `json:"channel"`
		Language string `json:"language,omitempty"`
	} `json:"audio"`
	Request struct {
		ModelName  string `json:"model_name"`
		ITN        bool   `json:"enable_itn"`
		Punc       bool   `json:"enable_punc"`
		Utterances bool   `json:"show_utterances"`
	} `json:"request"`
}

func unpackASR(frame []byte) (byte, []byte, error) {
	if len(frame) < 8 || len(frame) > speechMaxFrame || frame[0] != 0x11 || frame[3] != 0 ||
		int(binary.BigEndian.Uint32(frame[4:8])) != len(frame)-8 {
		return 0, nil, errors.New("invalid speech frame")
	}
	kind := frame[1]
	ser := frame[2]
	if (kind == 0x10 && ser != 0x11) || ((kind == 0x20 || kind == 0x22) && ser != 0x01) || !(kind == 0x10 || kind == 0x20 || kind == 0x22) {
		return 0, nil, errors.New("invalid speech frame type")
	}
	z, e := gzip.NewReader(bytes.NewReader(frame[8:]))
	if e != nil {
		return 0, nil, e
	}
	defer z.Close()
	limit := int64(64 << 10)
	if kind == 0x10 {
		limit = 4096
	}
	b, e := io.ReadAll(io.LimitReader(z, limit+1))
	if e != nil || int64(len(b)) > limit {
		return 0, nil, errors.New("speech frame expansion limit")
	}
	return kind, b, nil
}
func packASR(kind byte, payload []byte) ([]byte, error) {
	var buf bytes.Buffer
	z := gzip.NewWriter(&buf)
	if _, e := z.Write(payload); e != nil {
		return nil, e
	}
	if e := z.Close(); e != nil {
		return nil, e
	}
	frame := make([]byte, 8+buf.Len())
	frame[0] = 0x11
	frame[1] = kind
	frame[2] = 0x01
	if kind == 0x10 {
		frame[2] = 0x11
	}
	binary.BigEndian.PutUint32(frame[4:8], uint32(buf.Len()))
	copy(frame[8:], buf.Bytes())
	return frame, nil
}
func prepareASRStart(raw []byte) ([]byte, error) {
	var b asrStart
	if !decodeStrict(raw, &b) || b.Audio.Format != "wav" || b.Audio.Codec != "raw" || b.Audio.Rate != 16000 ||
		b.Audio.Bits != 16 || b.Audio.Channel != 1 || (b.Audio.Language != "" && !speechLanguage.MatchString(b.Audio.Language)) ||
		b.Request.ModelName != "bigmodel" {
		return nil, errors.New("invalid speech start")
	}
	b.User.UID = "lumo"
	b.Request.ITN = true
	b.Request.Punc = true
	b.Request.Utterances = false
	out, e := json.Marshal(b)
	if e != nil {
		return nil, e
	}
	return packASR(0x10, out)
}
func (g *gateway) handleASR(w http.ResponseWriter, r *http.Request, d device, c speechCredentials) {
	// Native application only; no browser cross-origin upgrades or client supplied subprotocol.
	if !nativeSpeechUpgrade(r) {
		respondError(w, 403, "invalid websocket origin or protocol")
		return
	}
	now := time.Now()
	if e := g.s.reserveSpeech(r.Context(), d, "asr", asrMaxSeconds, now); e != nil {
		speechQuotaError(w, e)
		return
	}
	var audio atomic.Int64
	defer func() { g.s.settleASR(d, now, int((audio.Load()+asrPCMBytesPerSecond-1)/asrPCMBytesPerSecond)) }()
	ctx, cancel := context.WithTimeout(r.Context(), 90*time.Second)
	defer cancel()
	up, resp, e := g.speechDial(ctx, speechASRUpstream, c.headers("asr"))
	if e != nil {
		diag := g.speechFailure("asr", c, resp, 0)
		if resp != nil && resp.Body != nil {
			resp.Body.Close()
		}
		speechUpstreamError(w, diag)
		return
	}
	defer up.Close()
	u := websocket.Upgrader{HandshakeTimeout: 5 * time.Second, ReadBufferSize: 4096, WriteBufferSize: 4096, CheckOrigin: func(r *http.Request) bool { return r.Header.Get("Origin") == "" }}
	down, e := u.Upgrade(w, r, nil)
	if e != nil {
		return
	}
	defer down.Close()
	up.SetReadLimit(speechMaxFrame)
	down.SetReadLimit(speechMaxFrame)
	end := now.Add(90 * time.Second)
	_ = up.SetReadDeadline(end)
	_ = down.SetReadDeadline(end)
	done := make(chan struct{}, 2)
	var workers sync.WaitGroup
	workers.Add(2)
	var terminal atomic.Bool
	go func() {
		defer workers.Done()
		defer func() { done <- struct{}{} }()
		started, finished := false, false
		for {
			typ, msg, e := down.ReadMessage()
			if e != nil || typ != websocket.BinaryMessage || finished {
				return
			}
			kind, raw, e := unpackASR(msg)
			if e != nil {
				return
			}
			if !started {
				if kind != 0x10 {
					return
				}
				msg, e = prepareASRStart(raw)
				if e != nil {
					return
				}
				started = true
			} else {
				if kind == 0x10 || len(raw) == 0 || audio.Load()+int64(len(raw)) > asrMaxBytes {
					return
				}
				audio.Add(int64(len(raw)))
				finished = kind == 0x22
			}
			_ = up.SetWriteDeadline(time.Now().Add(15 * time.Second))
			if up.WriteMessage(websocket.BinaryMessage, msg) != nil {
				return
			}
		}
	}()
	go func() {
		defer workers.Done()
		defer func() { done <- struct{}{} }()
		for {
			typ, msg, e := up.ReadMessage()
			if e != nil || typ != websocket.BinaryMessage || len(msg) < 4 {
				return
			}
			// Do not forward vendor error frames, which may echo sensitive request metadata.
			if msg[1]>>4 == 0x0f {
				var code int
				if len(msg) >= 8 {
					code = int(binary.BigEndian.Uint32(msg[4:8]))
				}
				diag := g.speechFailure("asr", c, resp, code)
				_ = down.SetWriteDeadline(time.Now().Add(time.Second))
				_ = down.WriteMessage(websocket.BinaryMessage, asrFailureFrame(diag))
				return
			}
			_ = down.SetWriteDeadline(time.Now().Add(15 * time.Second))
			if down.WriteMessage(websocket.BinaryMessage, msg) != nil {
				return
			}
			if msg[1]&0x02 != 0 {
				terminal.Store(true)
				return
			}
		}
	}()
	select {
	case <-ctx.Done():
	case <-done:
	}
	code := websocket.ClosePolicyViolation
	if terminal.Load() {
		code = websocket.CloseNormalClosure
	}
	_ = down.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, "speech session ended"), time.Now().Add(time.Second))
	_ = down.Close()
	_ = up.Close()
	workers.Wait()
}
