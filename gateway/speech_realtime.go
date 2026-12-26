package main

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"

	"github.com/google/uuid"
)

const realtimeModel = "1.2.6.1"

var realtimeVoices = map[string]bool{
	"zh_female_vv_uranus_bigtts":             true,
	"zh_male_jingqiangkanye_emo_mars_bigtts": true,
	"zh_female_vv_jupiter_bigtts":            true,
}
var realtimeEventID = regexp.MustCompile(`^[A-Za-z0-9_-]{1,64}$`)

type rtFormat struct {
	Type string `json:"type"`
	Rate int    `json:"rate"`
}
type rtAudioInput struct {
	Format rtFormat `json:"format"`
}
type rtAudioOutput struct {
	Format   rtFormat `json:"format"`
	Voice    string   `json:"voice"`
	Speed    int      `json:"speed"`
	Loudness int      `json:"loudness"`
}
type rtAudio struct {
	Input  rtAudioInput  `json:"input"`
	Output rtAudioOutput `json:"output"`
}
type rtSession struct {
	Model        string  `json:"model"`
	Instructions string  `json:"instructions,omitempty"`
	Audio        rtAudio `json:"audio"`
}

const (
	realtimeWireHeader = "X-Lumo-Voice-Frames"
	realtimeWirePCM    = "pcm16-v1"
)

func realtimePCMAppend(raw []byte) ([]byte, error) {
	encoded := base64.StdEncoding.EncodeToString(raw)
	return json.Marshal(rtEvent{
		Type: "input_audio_buffer.append", EventID: uuid.NewString(), Audio: &encoded,
	})
}

type rtEvent struct {
	Type    string     `json:"type"`
	EventID string     `json:"event_id,omitempty"`
	Session *rtSession `json:"session,omitempty"`
	Audio   *string    `json:"audio,omitempty"`
	Text    *string    `json:"text,omitempty"`
}

func (s *rtSession) valid() bool {
	return s != nil && s.Model == realtimeModel && len(s.Instructions) <= 12000 && utf8.RuneCountInString(s.Instructions) <= 4000 &&
		s.Audio.Input.Format.Type == "pcm" && s.Audio.Input.Format.Rate == 16000 &&
		s.Audio.Output.Format.Type == "pcm_s16le" && s.Audio.Output.Format.Rate == 24000 && realtimeVoices[s.Audio.Output.Voice] &&
		s.Audio.Output.Speed >= -50 && s.Audio.Output.Speed <= 100 && s.Audio.Output.Loudness == 0
}
func decodeRealtimePCM(encoded string, max int) ([]byte, error) {
	if encoded == "" || len(encoded) > base64.StdEncoding.EncodedLen(max) || strings.ContainsAny(encoded, "\r\n\t ") {
		return nil, errRealtimeAudio
	}
	b, e := base64.StdEncoding.Strict().DecodeString(encoded)
	if e != nil || len(b) == 0 || len(b) > max || len(b)%2 != 0 {
		return nil, errRealtimePCM
	}
	return b, nil
}
func prepareRealtimeEvent(raw []byte, first bool) (out []byte, audio, text int, finished bool, e error) {
	if len(raw) == 0 || len(raw) > liveMaxRequestFrame || !utf8.Valid(raw) {
		return nil, 0, 0, false, errors.New("invalid realtime frame")
	}
	var event rtEvent
	if !decodeStrict(raw, &event) || event.EventID != "" && !realtimeEventID.MatchString(event.EventID) {
		return nil, 0, 0, false, errors.New("unsupported realtime event fields")
	}
	if first && event.Type != "session.create" || !first && event.Type == "session.create" {
		return nil, 0, 0, false, errors.New("invalid realtime session order")
	}
	switch event.Type {
	case "session.create", "session.update":
		if event.Audio != nil || event.Text != nil || !event.Session.valid() {
			return nil, 0, 0, false, errors.New("unsupported realtime session settings")
		}
		text = utf8.RuneCountInString(event.Session.Instructions)
	case "input_audio_buffer.append":
		if event.Session != nil || event.Text != nil || event.Audio == nil {
			return nil, 0, 0, false, errors.New("invalid realtime audio event")
		}
		pcm, e := decodeRealtimePCM(*event.Audio, 6400)
		if e != nil {
			return nil, 0, 0, false, e
		}
		audio = len(pcm)
		normalized := base64.StdEncoding.EncodeToString(pcm)
		event.Audio = &normalized
	case "speech_text_buffer.commit":
		if event.Session != nil || event.Audio != nil || event.Text == nil || strings.TrimSpace(*event.Text) == "" || utf8.RuneCountInString(*event.Text) > 1000 {
			return nil, 0, 0, false, errors.New("invalid realtime text event")
		}
		text = utf8.RuneCountInString(*event.Text)
	case "input_audio_buffer.commit", "input_audio_mute.commit", "input_audio_unmute.commit", "response.cancel", "session.close":
		if event.Session != nil || event.Audio != nil || event.Text != nil {
			return nil, 0, 0, false, errors.New("invalid realtime control event")
		}
		finished = event.Type == "session.close"
	default:
		// Reject history/dialog IDs, tools, search/music, custom credentials and
		// arbitrary provider extensions, including additional paid operations.
		return nil, 0, 0, false, errors.New("unsupported realtime event")
	}
	if event.EventID != "" {
		event.EventID = uuid.NewString()
	}
	out, e = json.Marshal(event)
	return
}
func rtNumber(raw json.RawMessage) int {
	var n int
	if len(raw) > 0 && json.Unmarshal(raw, &n) == nil {
		return safeSpeechCode(n)
	}
	var s string
	if json.Unmarshal(raw, &s) == nil {
		if n, e := strconv.Atoi(s); e == nil {
			return safeSpeechCode(n)
		}
	}
	return 0
}
func rtErrorCode(obj map[string]json.RawMessage) int {
	for _, key := range []string{"status_code", "code"} {
		if n := rtNumber(obj[key]); n != 0 {
			return n
		}
	}
	var er map[string]json.RawMessage
	if json.Unmarshal(obj["error"], &er) == nil {
		for _, key := range []string{"status_code", "code"} {
			if n := rtNumber(er[key]); n != 0 {
				return n
			}
		}
	}
	return 0
}
func realtimeFailureEvent(code int, message string) []byte {
	failure := map[string]any{"message": message}
	if safeSpeechCode(code) != 0 {
		failure["code"] = code
	}
	raw, _ := json.Marshal(map[string]any{"type": "error", "error": failure})
	return raw
}
func sanitizeRealtimeResponse(raw []byte) (out []byte, audio int, ready, terminal, failed bool, code int, e error) {
	if !utf8.Valid(raw) {
		return nil, 0, false, false, false, 0, errors.New("invalid realtime response encoding")
	}
	var obj map[string]json.RawMessage
	var typ string
	if json.Unmarshal(raw, &obj) != nil || json.Unmarshal(obj["type"], &typ) != nil || typ == "" {
		return nil, 0, false, false, false, 0, errRealtimeResponse
	}
	// Streaming providers may send a boundary with no payload. Never forward
	// vendor metadata or turn an empty marker into a fatal session error.
	switch typ {
	case "conversation.item.input_audio_transcription.delta", "response.output_text.delta", "response.output_audio.delta":
		if len(obj["delta"]) == 0 || string(obj["delta"]) == "null" || string(obj["delta"]) == `""` {
			return nil, 0, false, false, false, 0, nil
		}
	}
	clean := map[string]any{"type": typ}
	switch typ {
	case "session.created":
		ready = true
	case "session.updated":
	case "session.closed":
		terminal = true
	case "conversation.item.input_audio_transcription.started", "input_audio_buffer.committed", "response.output_audio.done", "response.done", "response.canceled":
	case "conversation.item.input_audio_transcription.delta", "response.output_text.delta":
		var delta string
		if json.Unmarshal(obj["delta"], &delta) != nil || len(delta) > 16<<10 {
			return nil, 0, false, false, false, 0, errRealtimeTextDelta
		}
		clean["delta"] = delta
	case "conversation.item.input_audio_transcription.completed":
		var transcript string
		if (len(obj["transcript"]) != 0 && json.Unmarshal(obj["transcript"], &transcript) != nil) || len(transcript) > 16<<10 {
			return nil, 0, false, false, false, 0, errRealtimeTranscript
		}
		clean["transcript"] = transcript
	case "response.output_audio.delta":
		var delta string
		if json.Unmarshal(obj["delta"], &delta) != nil {
			return nil, 0, false, false, false, 0, errRealtimeAudioDelta
		}
		pcm, e := decodeRealtimePCM(delta, 192<<10)
		if e != nil {
			return nil, 0, false, false, false, 0, e
		}
		audio = len(pcm)
		clean["delta"] = base64.StdEncoding.EncodeToString(pcm)
	case "conversation.item.input_audio_transcription.failed":
		// Android treats this as a recoverable turn, but "error" ends the call.
		// Keep the event type without exposing the vendor's message or identifiers.
		failed = true
		code = rtErrorCode(obj)
		if code != 0 {
			clean["error"] = map[string]int{"code": code}
		}
	case "error":
		return nil, 0, false, false, true, rtErrorCode(obj), nil
	default:
		return nil, 0, false, false, false, 0, nil
	}
	// Only fields consumed by the app are forwarded, never provider error detail,
	// billing metadata, dialog identifiers, tool arguments or response extensions.
	out, e = json.Marshal(clean)
	return
}
