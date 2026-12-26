package main

import (
	"context"
	"errors"
	"log"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

const (
	liveMaxSeconds      = 300
	liveDailySeconds    = 1200
	liveDailyRequests   = 24
	liveMaxFrames       = 20000
	liveMaxTextRunes    = 5000
	liveMaxRequestFrame = 16 << 10
	liveMaxOutputBytes  = 32 << 20
)

func (s *store) reserveLive(ctx context.Context, d device, cap string, now time.Time) error {
	if cap != "ast" && cap != "realtime" {
		return errors.New("invalid live capability")
	}
	tx, e := s.db.BeginTx(ctx, nil)
	if e != nil {
		return e
	}
	defer tx.Rollback()
	var active int
	if e = tx.QueryRowContext(ctx, `SELECT COUNT(*) FROM devices WHERE id=? AND revoked=0`, d.id).Scan(&active); e != nil {
		return e
	}
	if active != 1 {
		return errMissing
	}
	day := now.Unix() / 86400
	if _, e = tx.ExecContext(ctx, `INSERT INTO speech_live_day(device,day) VALUES(?,?) ON CONFLICT(device,day) DO NOTHING`, d.id, day); e != nil {
		return e
	}
	var seconds, ast, rt int
	if e = tx.QueryRowContext(ctx, `SELECT reserved_seconds,ast_requests,realtime_requests FROM speech_live_day WHERE device=? AND day=?`, d.id, day).Scan(&seconds, &ast, &rt); e != nil {
		return e
	}
	if !d.unlimitedUsage() && (seconds+liveMaxSeconds > liveDailySeconds || ast+rt >= liveDailyRequests) {
		return errQuota
	}
	ai, ri := 0, 0
	if cap == "ast" {
		ai = 1
	} else {
		ri = 1
	}
	if _, e = tx.ExecContext(ctx, `UPDATE speech_live_day SET reserved_seconds=reserved_seconds+?,ast_requests=ast_requests+?,realtime_requests=realtime_requests+? WHERE device=? AND day=?`, liveMaxSeconds, ai, ri, d.id, day); e != nil {
		return e
	}
	if _, e = tx.ExecContext(ctx, `DELETE FROM speech_live_day WHERE day<?`, day-31); e != nil {
		return e
	}
	return tx.Commit()
}
func (s *store) settleLive(d device, now time.Time, used time.Duration) {
	seconds := int((used + time.Second - 1) / time.Second)
	if seconds < 1 {
		seconds = 1
	}
	if seconds > liveMaxSeconds {
		seconds = liveMaxSeconds
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	_, _ = s.db.ExecContext(ctx, `UPDATE speech_live_day SET reserved_seconds=MAX(0,reserved_seconds-?) WHERE device=? AND day=?`, liveMaxSeconds-seconds, d.id, now.Unix()/86400)
}
func (s *store) liveAllowed(ctx context.Context, d device, cap string) bool {
	var providers, scopes string
	var revoked int
	if e := s.db.QueryRowContext(ctx, `SELECT providers,model_scopes,revoked FROM devices WHERE id=?`, d.id).Scan(&providers, &scopes, &revoked); e != nil || revoked != 0 || !contains(strings.Split(providers, ","), "speech") {
		return false
	}
	if scopes != "" && !contains(strings.Split(scopes, ","), "speech:"+cap) {
		return false
	}
	p, e := s.provider(ctx, "speech")
	if e != nil || !validSpeechModels(p.models) || !p.allowsModel(cap) {
		return false
	}
	c, e := decodeSpeech(p.key)
	return e == nil && c.supports(cap)
}

type liveBucket struct {
	last                      time.Time
	available, rate, capacity float64
}

func newLiveBucket(now time.Time, rate, capacity int) liveBucket {
	return liveBucket{now, float64(capacity), float64(rate), float64(capacity)}
}
func (b *liveBucket) take(now time.Time, n int) bool {
	elapsed := now.Sub(b.last).Seconds()
	if elapsed > 0 {
		b.available += elapsed * b.rate
		if b.available > b.capacity {
			b.available = b.capacity
		}
		b.last = now
	}
	if n < 1 || float64(n) > b.available {
		return false
	}
	b.available -= float64(n)
	return true
}

type liveInput struct {
	cap                           string
	ready                         *atomic.Bool
	frames, audioBytes, textRunes int
	audioRate, frameRate          liveBucket
	finished                      bool
}

func newLiveInput(cap string, ready *atomic.Bool, now time.Time) *liveInput {
	return &liveInput{cap: cap, ready: ready, audioRate: newLiveBucket(now, asrPCMBytesPerSecond, 2*asrPCMBytesPerSecond), frameRate: newLiveBucket(now, 120, 240)}
}

func (v *liveInput) start(raw []byte, sessionID string) ([]byte, error) {
	if v.cap == "ast" {
		return prepareASTStart(raw, sessionID)
	}
	out, _, text, _, err := prepareRealtimeEvent(raw, true)
	if err != nil {
		return nil, err
	}
	v.textRunes = text
	return out, nil
}

func (v *liveInput) next(typ int, raw []byte, now time.Time) ([]byte, error) {
	if v.finished || !v.ready.Load() || len(raw) == 0 || len(raw) > liveMaxRequestFrame || v.frames >= liveMaxFrames || !v.frameRate.take(now, 1) {
		return nil, errors.New("speech frame rejected")
	}
	v.frames++
	var out []byte
	var audio, text int
	var finished bool
	var e error
	if v.cap == "ast" {
		if typ != websocket.BinaryMessage {
			return nil, errors.New("binary AST frame required")
		}
		out, audio, finished, e = prepareASTEvent(raw)
	} else {
		if typ != websocket.TextMessage {
			return nil, errors.New("JSON realtime frame required")
		}
		out, audio, text, finished, e = prepareRealtimeEvent(raw, false)
	}
	if e != nil {
		return nil, e
	}
	if audio > 0 {
		if audio%2 != 0 || v.audioBytes+audio > liveMaxSeconds*asrPCMBytesPerSecond || !v.audioRate.take(now, audio) {
			return nil, errAudioAllowance
		}
		v.audioBytes += audio
	}
	if v.textRunes+text > liveMaxTextRunes {
		return nil, errors.New("speech text allowance exceeded")
	}
	v.textRunes += text
	v.finished = finished
	return out, nil
}

var (
	errAudioAllowance      = errors.New("speech audio allowance exceeded")
	errDuplicateStart      = errors.New("duplicate session start")
	errRealtimeResponse    = errors.New("invalid realtime response")
	errRealtimeTextDelta   = errors.New("invalid realtime text delta")
	errRealtimeTranscript  = errors.New("invalid realtime transcript")
	errRealtimeAudio       = errors.New("invalid realtime audio")
	errRealtimePCM         = errors.New("invalid realtime PCM")
	errRealtimeAudioDelta  = errors.New("invalid realtime audio delta")
	errASTTranscript       = errors.New("invalid AST transcript")
	errASTPCMResponse      = errors.New("invalid AST PCM response")
)

func liveErrorStage(e error) string {
	switch {
	case errors.Is(e, errRealtimeTranscript):
		return "provider_transcript"
	case errors.Is(e, errRealtimeTextDelta):
		return "provider_text"
	case errors.Is(e, errRealtimePCM), errors.Is(e, errRealtimeAudio), errors.Is(e, errRealtimeAudioDelta):
		return "provider_audio"
	case errors.Is(e, errASTTranscript):
		return "ast_transcript"
	case errors.Is(e, errASTPCMResponse):
		return "ast_audio"
	case errors.Is(e, errDuplicateStart):
		return "duplicate_start"
	case errors.Is(e, errRealtimeResponse):
		return "provider_json"
	default:
		return "provider_frame"
	}
}

type liveOutput struct {
	cap           string
	ready         *atomic.Bool
	frames, audio int
}

func (v *liveOutput) next(typ int, raw []byte) ([]byte, bool, bool, int, error) {
	if len(raw) == 0 || len(raw) > speechMaxFrame || v.frames >= liveMaxFrames {
		return nil, false, false, 0, errors.New("speech response limit")
	}
	v.frames++
	var out []byte
	var audio, code int
	var ready, terminal, failed bool
	var e error
	if v.cap == "ast" {
		if typ != websocket.BinaryMessage {
			return nil, false, false, 0, errors.New("invalid AST response type")
		}
		out, audio, ready, terminal, failed, code, e = sanitizeASTResponse(raw)
	} else {
		if typ != websocket.TextMessage {
			return nil, false, false, 0, errors.New("invalid realtime response type")
		}
		out, audio, ready, terminal, failed, code, e = sanitizeRealtimeResponse(raw)
	}
	if e != nil {
		return nil, false, false, 0, e
	}
	if ready {
		if !v.ready.CompareAndSwap(false, true) {
			return nil, false, false, 0, errDuplicateStart
		}
	}
	if failed && !v.ready.Load() {
		terminal = true
	}
	// A provider cannot emit audio or transcripts before creating the session.
	if len(out) > 0 && !v.ready.Load() && !failed {
		return nil, false, false, 0, errors.New("response before session start")
	}
	maxAudio := liveMaxSeconds * 48000
	if v.cap == "ast" {
		maxAudio = liveMaxSeconds * asrPCMBytesPerSecond
	}
	if v.audio+audio > maxAudio {
		return nil, false, false, 0, errors.New("speech response allowance exceeded")
	}
	v.audio += audio
	return out, terminal, failed, code, nil
}

func liveFailurePayload(cap string, d speechDiagnostic) []byte {
	if cap == "ast" {
		return astFailureFrame(d.providerCode, d.message())
	}
	return realtimeFailureEvent(d.providerCode, d.message())
}

func (g *gateway) handleLiveSpeech(w http.ResponseWriter, r *http.Request, d device, c speechCredentials, cap string) {
	if !nativeSpeechUpgrade(r) {
		respondError(w, 403, "invalid websocket origin or protocol")
		return
	}
	now := time.Now()
	if e := g.s.reserveLive(r.Context(), d, cap, now); e != nil {
		speechQuotaError(w, e)
		return
	}
	defer func() { g.s.settleLive(d, now, time.Since(now)) }()
	end := now.Add(liveMaxSeconds * time.Second)
	ctx, cancel := context.WithDeadline(r.Context(), end)
	defer cancel()
	u := websocket.Upgrader{HandshakeTimeout: 5 * time.Second, ReadBufferSize: 4096, WriteBufferSize: 4096, CheckOrigin: func(r *http.Request) bool { return nativeSpeechUpgrade(r) }}
	down, e := u.Upgrade(w, r, nil)
	if e != nil {
		return
	}
	defer down.Close()
	down.SetReadLimit(liveMaxRequestFrame)
	_ = down.SetReadDeadline(now.Add(12 * time.Second))
	typ, first, e := down.ReadMessage()
	sessionID := uuid.NewString()
	expectedType := websocket.BinaryMessage
	target := speechASTUpstream
	if cap == "realtime" {
		expectedType = websocket.TextMessage
		target = speechRealtimeUpstream
	}
	var ready, terminal atomic.Bool
	input := newLiveInput(cap, &ready, time.Now())
	if e == nil && typ == expectedType && len(first) <= liveMaxRequestFrame {
		first, e = input.start(first, sessionID)
	} else if e == nil {
		e = errors.New("speech start frame rejected")
	}
	if e != nil || !g.s.liveAllowed(ctx, d, cap) {
		_ = down.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.ClosePolicyViolation, "speech start rejected"), time.Now().Add(time.Second))
		return
	}
	// First frame is validated before any paid upstream connection.
	headers := c.headers(cap)
	headers.Set("X-Api-Connect-Id", sessionID)
	up, resp, e := g.speechDial(ctx, target, headers)
	if e != nil {
		diag := g.speechFailure(cap, c, resp, 0)
		if resp != nil && resp.Body != nil {
			resp.Body.Close()
		}
		_ = down.SetWriteDeadline(time.Now().Add(time.Second))
		_ = down.WriteMessage(expectedType, liveFailurePayload(cap, diag))
		_ = down.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseInternalServerErr, "speech upstream unavailable"), time.Now().Add(time.Second))
		return
	}
	defer up.Close()
	up.SetReadLimit(speechMaxFrame)
	_ = up.SetReadDeadline(end)
	_ = down.SetReadDeadline(end)
	_ = up.SetWriteDeadline(time.Now().Add(10 * time.Second))
	if up.WriteMessage(expectedType, first) != nil {
		return
	}
	output := liveOutput{cap: cap, ready: &ready}
	// Record the first failed boundary only. Never log payloads, URLs or vendor errors.
	var once sync.Once
	report := func(stage string, frames int) {
		once.Do(func() {
			log.Printf("live_end route=%s stage=%s frames=%d elapsed_ms=%d", cap, stage, frames, time.Since(now).Milliseconds())
		})
	}
	done := make(chan struct{}, 2)
	var workers sync.WaitGroup
	workers.Add(2)
	go func() {
		defer workers.Done()
		defer func() { done <- struct{}{} }()
		for {
			typ, raw, e := down.ReadMessage()
			if e != nil {
				report("client_read", input.frames)
				return
			}
			normalized, e := input.next(typ, raw, time.Now())
			if e != nil {
				if errors.Is(e, errAudioAllowance) {
					report("audio_rate", input.frames)
				} else {
					report("client_frame", input.frames)
				}
				return
			}
			_ = up.SetWriteDeadline(time.Now().Add(15 * time.Second))
			if up.WriteMessage(expectedType, normalized) != nil {
				report("provider_write", input.frames)
				return
			}
		}
	}()
	go func() {
		defer workers.Done()
		defer func() { done <- struct{}{} }()
		// An upstream with repeated recoverable errors cannot amplify SQLite writes.
		// Persist the first failure, at most once per five seconds, and the last
		// pending failure at session shutdown.
		var lastSaved time.Time
		var pending *speechDiagnostic
		var sentBytes int
		defer func() {
			if pending != nil {
				g.recordSpeechDiagnostic(*pending)
			}
		}()
		for {
			typ, raw, e := up.ReadMessage()
			if e != nil {
				report("provider_read", output.frames)
				return
			}
			normalized, finished, failed, code, e := output.next(typ, raw)
			if e != nil {
				report(liveErrorStage(e), output.frames)
				return
			}
			if failed {
				diag := makeSpeechDiagnostic(cap, c, resp, code)
				if lastSaved.IsZero() || time.Since(lastSaved) >= 5*time.Second || finished {
					g.recordSpeechDiagnostic(diag)
					lastSaved = time.Now()
					pending = nil
				} else {
					pending = &diag
				}
				// Preserve a sanitized per-turn error only after session creation.
				// Opening failures and session errors use the fatal protocol event.
				if finished || len(normalized) == 0 {
					normalized = liveFailurePayload(cap, diag)
				}
			}
			if len(normalized) > 0 {
				// Count the actual payload, including any rebuilt error details.
				sentBytes += len(normalized)
				if sentBytes > liveMaxOutputBytes {
					return
				}
				_ = down.SetWriteDeadline(time.Now().Add(15 * time.Second))
				if down.WriteMessage(expectedType, normalized) != nil {
					report("client_write", output.frames)
					return
				}
			}
			if finished {
				if !failed {
					terminal.Store(true)
				}
				return
			}
		}
	}()
	ticker := time.NewTicker(3 * time.Second)
	defer ticker.Stop()
wait:
	for {
		select {
		case <-ctx.Done():
			break wait
		case <-done:
			break wait
		case <-ticker.C:
			check, cancel := context.WithTimeout(ctx, time.Second)
			allowed := g.s.liveAllowed(check, d, cap)
			cancel()
			if !allowed {
				report("admission", 0)
				break wait
			}
		}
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
