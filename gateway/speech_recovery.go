package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/gorilla/websocket"
)

const (
	recoveryHeader  = "X-Lumo-Voice-Recovery"
	recoveryVersion = "one-shot-v1"
	recoveryRequest = `{"type":"lumo.recover"}`
	recoveryLimit   = 12 * asrPCMBytesPerSecond
	maxRecoveries   = 6
)

// Only explicitly opted-in, authenticated compact-PCM calls own this buffer.
// Never persist it. A new press invalidates both the clip and in-flight work.
type voiceRecovery struct {
	mu                                        sync.Mutex
	turn, used, voiced, frames                int
	pcm                                       []byte
	pending, committed, ack, ended, requested bool
	abort                                     context.CancelFunc
}

func (r *voiceRecovery) discardLocked() {
	clear(r.pcm)
	r.pcm = nil
	r.pending = false
	if r.abort != nil {
		r.abort()
		r.abort = nil
	}
}

func (r *voiceRecovery) discard() {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.discardLocked()
}

func (r *voiceRecovery) input(kind int, raw []byte) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if kind == websocket.BinaryMessage {
		if !r.pending || r.committed {
			return
		}
		if len(raw) != realtimePCMBytes || len(r.pcm)+len(raw) > recoveryLimit {
			r.discardLocked()
			return
		}
		var sum int64
		for i := 0; i < len(raw); i += 2 {
			v := int64(int16(binary.LittleEndian.Uint16(raw[i:])))
			sum += v * v
		}
		r.frames++
		if sum >= int64(len(raw)/2)*600*600 {
			r.voiced++
		}
		r.pcm = append(r.pcm, raw...)
		return
	}
	var e struct {
		Type string `json:"type"`
	}
	if json.Unmarshal(raw, &e) != nil {
		return
	}
	switch e.Type {
	case "input_audio_unmute.commit":
		r.discardLocked()
		r.turn++
		r.frames, r.voiced = 0, 0
		r.committed, r.ack, r.ended, r.requested = false, false, false, false
		r.pending = r.used < maxRecoveries
	case "input_audio_buffer.commit":
		r.committed = true
	case "input_audio_mute.commit":
		if !r.committed {
			r.discardLocked()
		}
	case "input_audio_buffer.append", "speech_text_buffer.commit", "response.cancel", "session.close":
		// No mixing of binary and JSON audio, cancelled inputs or typed prompts.
		r.discardLocked()
	}
}

func (r *voiceRecovery) output(raw []byte) {
	var event struct {
		Type       string `json:"type"`
		Transcript string `json:"transcript"`
	}
	if json.Unmarshal(raw, &event) != nil {
		return
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	switch event.Type {
	case "input_audio_buffer.committed":
		if r.committed {
			r.ack = true
		}
	case "response.done":
		r.ended = true
	case "conversation.item.input_audio_transcription.started":
		r.ended = false
	case "conversation.item.input_audio_transcription.completed":
		if strings.TrimSpace(event.Transcript) != "" {
			r.discardLocked()
		}
	case "conversation.item.input_audio_transcription.delta", "response.output_text.delta", "response.output_audio.delta", "session.closed", "error":
		r.discardLocked()
	}
}

// Return at most one result per press, including a negative result for a
// quiet or oversized clip. Only qualifying data may open a metered ASR call.
func (r *voiceRecovery) take(parent context.Context) (int, []byte, context.Context, context.CancelFunc) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.turn == 0 || r.requested {
		return 0, nil, nil, nil
	}
	r.requested = true
	ctx, cancel := context.WithTimeout(parent, 7*time.Second)
	r.abort = cancel
	var pcm []byte
	if r.pending && r.committed && r.ack && r.ended && r.voiced >= 14 && r.voiced*20 >= r.frames && r.used < maxRecoveries {
		pcm = r.pcm
		r.used++
	} else {
		clear(r.pcm)
	}
	r.pcm = nil
	r.pending = false
	return r.turn, pcm, ctx, cancel
}

func recoveryWAV(pcm []byte) []byte {
	wav := make([]byte, 44+len(pcm))
	copy(wav, "RIFF")
	binary.LittleEndian.PutUint32(wav[4:], uint32(36+len(pcm)))
	copy(wav[8:], "WAVEfmt ")
	binary.LittleEndian.PutUint32(wav[16:], 16)
	binary.LittleEndian.PutUint16(wav[20:], 1)
	binary.LittleEndian.PutUint16(wav[22:], 1)
	binary.LittleEndian.PutUint32(wav[24:], 16000)
	binary.LittleEndian.PutUint32(wav[28:], asrPCMBytesPerSecond)
	binary.LittleEndian.PutUint16(wav[32:], 2)
	binary.LittleEndian.PutUint16(wav[34:], 16)
	copy(wav[36:], "data")
	binary.LittleEndian.PutUint32(wav[40:], uint32(len(pcm)))
	copy(wav[44:], pcm)
	return wav
}

// Accept only a bounded full server response. No provider identifiers or
// provider error bodies pass through to the phone.
func recoveryResult(frame []byte) (string, bool, error) {
	invalid := errors.New("invalid ASR result")
	if len(frame) < 8 || frame[0]>>4 != 1 || frame[1]>>4 != 9 || frame[2]>>4 != 1 {
		return "", false, invalid
	}
	offset := int(frame[0]&15) * 4
	if offset < 4 {
		return "", false, invalid
	}
	if frame[1]&1 != 0 {
		offset += 4
	}
	if offset+4 > len(frame) || int(binary.BigEndian.Uint32(frame[offset:])) != len(frame)-offset-4 {
		return "", false, invalid
	}
	raw := frame[offset+4:]
	switch frame[2] & 15 {
	case 0:
	case 1:
		z, err := gzip.NewReader(bytes.NewReader(raw))
		if err != nil {
			return "", false, invalid
		}
		defer z.Close()
		raw, err = io.ReadAll(io.LimitReader(z, 65537))
		if err != nil {
			return "", false, invalid
		}
	default:
		return "", false, invalid
	}
	if len(raw) > 65536 || !utf8.Valid(raw) {
		return "", false, invalid
	}
	var obj struct {
		Result json.RawMessage `json:"result"`
	}
	if json.Unmarshal(raw, &obj) != nil {
		return "", false, invalid
	}
	type piece struct {
		Text string `json:"text"`
	}
	var text string
	if len(obj.Result) > 0 {
		var single piece
		if json.Unmarshal(obj.Result, &single) == nil {
			text = single.Text
		} else {
			var all []piece
			if json.Unmarshal(obj.Result, &all) != nil {
				return "", false, invalid
			}
			var b strings.Builder
			for _, v := range all {
				b.WriteString(v.Text)
			}
			text = b.String()
		}
	}
	text = strings.TrimSpace(text)
	if utf8.RuneCountInString(text) > 600 {
		return "", false, invalid
	}
	return text, frame[1]&2 != 0, nil
}

func (g *gateway) recoverSpeech(ctx context.Context, token string, d device, pcm []byte) string {
	if len(pcm) == 0 || len(pcm) > recoveryLimit || ctx.Err() != nil {
		return ""
	}
	current, err := g.accounts.forInference(ctx, token)
	if err != nil || current.id != d.id || !contains(current.providers, "speech") ||
		!current.allowsModel("speech", "asr") || !current.allowsModel("speech", "realtime") ||
		!g.s.liveAllowed(ctx, current, "realtime") {
		return ""
	}
	p, err := g.s.provider(ctx, "speech")
	if err != nil || !p.allowsModel("asr") {
		return ""
	}
	c, err := decodeSpeech(p.key)
	if err != nil || !c.supports("asr") {
		return ""
	}
	start, err := prepareASRStart([]byte(`{"user":{"uid":"lumo"},"audio":{"format":"wav","codec":"raw","rate":16000,"bits":16,"channel":1},"request":{"model_name":"bigmodel","enable_itn":true,"enable_punc":true,"show_utterances":false}}`))
	if err != nil {
		return ""
	}
	now := time.Now()
	if g.s.reserveSpeech(ctx, current, "asr", asrMaxSeconds, now) != nil {
		return ""
	}
	sent := 0
	defer func() { g.s.settleASR(current, now, (sent+asrPCMBytesPerSecond-1)/asrPCMBytesPerSecond) }()
	up, resp, err := g.speechDial(ctx, speechASRUpstream, c.headers("asr"))
	if err != nil {
		if resp != nil && resp.Body != nil {
			resp.Body.Close()
		}
		return ""
	}
	defer up.Close()
	stop := context.AfterFunc(ctx, func() { _ = up.Close() })
	defer stop()
	end, _ := ctx.Deadline()
	up.SetReadLimit(speechMaxFrame)
	_ = up.SetReadDeadline(end)
	_ = up.SetWriteDeadline(end)
	if up.WriteMessage(websocket.BinaryMessage, start) != nil {
		return ""
	}
	wav := recoveryWAV(pcm)
	defer clear(wav)
	for i := 0; i < len(wav); {
		n := min(len(wav), i+6400)
		kind := byte(0x20)
		if n == len(wav) {
			kind = 0x22
		}
		packet, e := packASR(kind, wav[i:n])
		if e != nil || up.WriteMessage(websocket.BinaryMessage, packet) != nil {
			return ""
		}
		sent = max(0, n-44)
		i = n
	}
	var text string
	for i := 0; i < 128; i++ {
		typ, packet, e := up.ReadMessage()
		if e != nil || typ != websocket.BinaryMessage {
			return ""
		}
		content, last, e := recoveryResult(packet)
		if e != nil {
			return ""
		}
		if content != "" {
			text = content
		}
		if last && ctx.Err() == nil {
			return text
		}
	}
	return ""
}
