package main

import (
	"context"
	"encoding/json"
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
	compactPCM                    bool
	compactAST                    bool
	muteDownlink                  *atomic.Bool
	ast                           *astRelay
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
	if v.finished || !v.ready.Load() || len(raw) == 0 || len(raw) > liveMaxRequestFrame {
		return nil, errors.New("speech frame rejected")
	}
	if v.frames >= liveMaxFrames || !v.frameRate.take(now, 1) {
		if v.ast != nil {
			return nil, errASTFrameRate
		}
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
		if v.compactAST && raw[0] == astWireOpAudio {
			out, audio, e = prepareASTCompactAudio(raw[1:])
		} else if v.compactAST && raw[0] == astWireOpMute {
			if len(raw) != 2 || (raw[1] != 0 && raw[1] != 1) {
				return nil, errors.New("invalid AST mute frame")
			}
			if v.muteDownlink != nil {
				v.muteDownlink.Store(raw[1] == 0)
			}
			return nil, nil
		} else {
			out, audio, finished, e = prepareASTEvent(raw)
		}
	} else if v.compactPCM && v.cap == "realtime" && typ == websocket.BinaryMessage {
		// Only an exact 20 ms frame is valid here. Use the same byte/rate
		// budget as JSON and reconstruct the event with a server-owned ID.
		if len(raw) != realtimePCMBytes {
			return nil, errors.New("invalid compact PCM frame")
		}
		out, e = realtimePCMAppend(raw)
		audio = len(raw)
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
		if v.ast != nil && v.audioBytes+audio > liveMaxSeconds*asrPCMBytesPerSecond {
			return nil, errASTDuration
		}
		if audio%2 != 0 || v.audioBytes+audio > liveMaxSeconds*asrPCMBytesPerSecond || !v.chargeAudio(now, audio) {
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
	errAudioAllowance     = errors.New("speech audio allowance exceeded")
	errASTFrameRate       = errors.New("AST frame allowance exceeded")
	errASTDuration        = errors.New("AST duration allowance exceeded")
	errDuplicateStart     = errors.New("duplicate session start")
	errRealtimeResponse   = errors.New("invalid realtime response")
	errRealtimeTextDelta  = errors.New("invalid realtime text delta")
	errRealtimeTranscript = errors.New("invalid realtime transcript")
	errRealtimeAudio      = errors.New("invalid realtime audio")
	errRealtimePCM        = errors.New("invalid realtime PCM")
	errRealtimeAudioDelta = errors.New("invalid realtime audio delta")
	errASTTranscript      = errors.New("invalid AST transcript")
	errASTPCMResponse     = errors.New("invalid AST PCM response")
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
	var ast *astRelay
	if cap == "ast" {
		ast = newASTRelay(now)
		ast.stage = "client_upgrade"
		defer ast.report()
	}
	end := now.Add(liveMaxSeconds * time.Second)
	ctx, cancel := context.WithDeadline(r.Context(), end)
	defer cancel()
	u := websocket.Upgrader{HandshakeTimeout: 5 * time.Second, ReadBufferSize: 4096, WriteBufferSize: 4096, CheckOrigin: func(r *http.Request) bool { return nativeSpeechUpgrade(r) }}
	var responseHeader http.Header
	compact := cap == "realtime" && r.Header.Get(realtimeWireHeader) == realtimeWirePCM
	compactAST := cap == "ast" && r.Header.Get(astWireHeader) == astWireADPCM
	if compact {
		responseHeader = make(http.Header)
		responseHeader.Set(realtimeWireHeader, realtimeWirePCM)
	} else if compactAST {
		responseHeader = make(http.Header)
		responseHeader.Set(astWireHeader, astWireADPCM)
		if ast != nil {
			ast.wire = astWireADPCM
		}
	}
	var assist *voiceRecovery
	if compact && r.Header.Get(recoveryHeader) == recoveryVersion {
		responseHeader.Set(recoveryHeader, recoveryVersion)
		assist = &voiceRecovery{}
		defer assist.discard()
	}
	down, e := u.Upgrade(w, r, responseHeader)
	if e != nil {
		return
	}
	defer down.Close()
	if ast != nil {
		ast.stage = "client_start"
	}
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
	var ready, terminal, muteDownlink atomic.Bool
	input := newLiveInput(cap, &ready, time.Now())
	input.compactPCM = compact
	input.compactAST = compactAST
	input.muteDownlink = &muteDownlink
	input.ast = ast
	if e == nil && typ == expectedType && len(first) <= liveMaxRequestFrame {
		first, e = input.start(first, sessionID)
	} else if e == nil {
		e = errors.New("speech start frame rejected")
	}
	if e != nil || !g.s.liveAllowed(ctx, d, cap) {
		if ast != nil && e == nil {
			ast.stage = "admission"
		}
		_ = down.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.ClosePolicyViolation, "speech start rejected"), time.Now().Add(time.Second))
		return
	}
	// First frame is validated before any paid upstream connection.
	headers := c.headers(cap)
	headers.Set("X-Api-Connect-Id", sessionID)
	if ast != nil {
		ast.startValidated = time.Now()
		ast.stage = "provider_dial"
	}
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
	if ast != nil {
		ast.connected = time.Now()
		ast.stage = "provider_start"
	}
	up.SetReadLimit(speechMaxFrame)
	_ = up.SetReadDeadline(end)
	_ = down.SetReadDeadline(end)
	_ = up.SetWriteDeadline(time.Now().Add(10 * time.Second))
	if up.WriteMessage(expectedType, first) != nil {
		return
	}
	if ast != nil {
		ast.opened = time.Now()
		ast.stage = ""
	}
	output := liveOutput{cap: cap, ready: &ready}
	// Record the first failed boundary only. Never log payloads, URLs or vendor errors.
	var once sync.Once
	report := func(stage string, frames int) {
		if ast != nil && (ctx.Err() != nil || terminal.Load()) {
			return
		}
		once.Do(func() {
			if ast != nil {
				ast.stage = stage
			}
			log.Printf("live_end route=%s stage=%s frames=%d elapsed_ms=%d", cap, stage, frames, time.Since(now).Milliseconds())
		})
	}
	// An idle push-to-talk client legitimately sends no microphone packets.
	// Probe only the phone websocket, never the paid upstream. If a carrier
	// loses the FIN, don't reserve the one live slot for a full five minutes.
	var heartbeat <-chan time.Time
	var lastSeen atomic.Int64
	if cap == "realtime" && g.realtimePing > 0 {
		pulse := time.NewTicker(g.realtimePing)
		defer pulse.Stop()
		heartbeat = pulse.C
		lastSeen.Store(int64(time.Since(now)))
		down.SetPongHandler(func(string) error {
			lastSeen.Store(int64(time.Since(now)))
			return nil
		})
	}
	// A short, optional recovery shares this admitted realtime session.
	// No independent ASR slot is exposed. Serialize only downstream writes.
	var downWriter sync.Mutex
	var sentBytes int
	writeDown := func(payload []byte) error {
		downWriter.Lock()
		defer downWriter.Unlock()
		if ctx.Err() != nil || sentBytes+len(payload) > liveMaxOutputBytes {
			return errRealtimeResponse
		}
		sentBytes += len(payload)
		_ = down.SetWriteDeadline(time.Now().Add(15 * time.Second))
		return down.WriteMessage(expectedType, payload)
	}
	done := make(chan struct{}, 3)
	var workers sync.WaitGroup
	var queue chan realtimeFrameWrite
	var closeWritten chan struct{}
	if ast != nil {
		workers.Add(1)
		go func() {
			defer workers.Done()
			defer func() { done <- struct{}{} }()
			stage, frame := ast.run(ctx, func(packet astPacket, limit time.Time) error {
				if err := up.SetWriteDeadline(limit); err != nil {
					return err
				}
				return up.WriteMessage(websocket.BinaryMessage, packet.data)
			})
			if stage != "" {
				report(stage, frame)
			}
		}()
	}
	if cap == "realtime" {
		queue = make(chan realtimeFrameWrite, 8)
		closeWritten = make(chan struct{})
		workers.Add(1)
		go func() {
			defer workers.Done()
			defer func() { done <- struct{}{} }()
			relayRealtimeFrames(ctx, queue, func(packet realtimeFrameWrite) bool {
				_ = up.SetWriteDeadline(time.Now().Add(15 * time.Second))
				if up.WriteMessage(expectedType, packet.data) != nil {
					report("provider_write", packet.index)
					return false
				}
				if packet.last {
					// session.close is a request, not the provider's final
					// session.closed. Keep the return path alive for that event.
					close(closeWritten)
					select {
					case <-ctx.Done():
					case <-time.After(2 * time.Second):
						report("provider_close_timeout", packet.index)
					}
				}
				return true
			})
		}()
	}
	workers.Add(2)
	go func() {
		defer workers.Done()
		defer func() { done <- struct{}{} }()
		var cadence realtimeCadence
		var repairs sync.WaitGroup
		defer repairs.Wait()
		if assist != nil {
			defer assist.discard()
		}
		for {
			typ, raw, e := down.ReadMessage()
			if e != nil {
				report("client_read", input.frames)
				return
			}
			if heartbeat != nil {
				lastSeen.Store(int64(time.Since(now)))
			}
			if assist != nil && typ == websocket.TextMessage && string(raw) == recoveryRequest {
				if input.finished || !ready.Load() || input.frames >= liveMaxFrames || !input.frameRate.take(time.Now(), 1) {
					report("recovery_frame", input.frames)
					return
				}
				input.frames++
				seq, pcm, work, stop := assist.take(ctx)
				if seq != 0 {
					repairs.Add(1)
					go func() {
						defer repairs.Done()
						defer stop()
						defer clear(pcm)
						text := g.recoverSpeech(work, speechBearer(r), d, pcm)
						if work.Err() != nil || ctx.Err() != nil {
							return
						}
						msg, _ := json.Marshal(map[string]any{"type": "lumo.recovery", "turn": seq, "text": text})
						if writeDown(msg) != nil {
							cancel()
						}
					}()
				}
				continue
			}
			arrived, before := time.Now(), input.audioBytes
			normalized, e := input.next(typ, raw, arrived)
			if e != nil {
				if errors.Is(e, errASTDuration) {
					report("ast_duration", input.frames)
				} else if errors.Is(e, errASTFrameRate) {
					report("ast_frame_rate", input.frames)
				} else if errors.Is(e, errAudioAllowance) {
					report("audio_rate", input.frames)
				} else {
					report("client_frame", input.frames)
				}
				return
			}
			if ast != nil {
				if len(normalized) == 0 {
					continue
				}
				if !ast.offer(astPacket{data: normalized, index: input.frames, pcm: input.audioBytes - before, arrived: arrived, finish: input.finished}) {
					report("ast_backlog", input.frames)
					return
				}
				continue
			}
			if assist != nil {
				assist.input(typ, raw)
			}
			if queue != nil {
				audioBytes := input.audioBytes - before
				packet := realtimeFrameWrite{
					data: normalized, index: input.frames, arrived: arrived,
					due: cadence.schedule(arrived, audioBytes), standard: audioBytes == realtimePCMBytes,
					last: input.finished,
				}
				select {
				case queue <- packet:
				case <-ctx.Done():
					return
				}
				if packet.last {
					select {
					case <-ctx.Done():
						return
					case <-closeWritten:
					}
				}
				continue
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
		var ttsStep int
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
			beforeAudio := output.audio
			normalized, finished, failed, code, e := output.next(typ, raw)
			if e != nil {
				report(liveErrorStage(e), output.frames)
				return
			}
			audioChunk := output.audio - beforeAudio
			if failed {
				if ast != nil {
					report("provider_rejected", output.frames)
				}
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
				if assist != nil {
					assist.output(normalized)
				}
				wire := normalized
				if compactAST && audioChunk > 0 {
					if muteDownlink.Load() {
						wire = nil
					} else {
						encoded, ce := encodeASTCompactTTS(normalized, &ttsStep)
						if ce != nil {
							report("ast_audio", output.frames)
							return
						}
						wire = encoded
					}
				}
				if len(wire) > 0 {
					if writeDown(wire) != nil {
						report("client_write", output.frames)
						return
					}
					if ast != nil {
						ast.delivered(normalized, time.Now())
					}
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
		case <-heartbeat:
			idle := time.Since(now) - time.Duration(lastSeen.Load())
			if idle >= 4*g.realtimePing {
				report("client_unresponsive", 0)
				break wait
			}
			if idle >= g.realtimePing {
				if e := down.WriteControl(websocket.PingMessage, nil, time.Now().Add(time.Second)); e != nil {
					report("client_ping", 0)
					break wait
				}
			}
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
	cancel()
	code := websocket.ClosePolicyViolation
	if terminal.Load() {
		code = websocket.CloseNormalClosure
	}
	_ = down.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, "speech session ended"), time.Now().Add(time.Second))
	_ = down.Close()
	_ = up.Close()
	workers.Wait()
	if ast != nil && ast.stage == "" && !terminal.Load() && !time.Now().Before(end) {
		ast.stage = "session_timeout"
	}
}
