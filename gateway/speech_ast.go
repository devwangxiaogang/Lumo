package main

import (
	"encoding/binary"
	"errors"
	"unicode/utf8"

	"github.com/google/uuid"
)

// Minimal protobuf wire reader for the existing Lumo AST binary protocol.
// We do not forward arbitrary protobuf fields; accepted requests and responses
// are rebuilt from the explicitly supported event schema.
type astField struct {
	wire   uint64
	number uint64
	data   []byte
}
type astFields map[uint64]astField

func readAST(raw []byte) (astFields, error) {
	fields := astFields{}
	for len(raw) > 0 {
		key, n := binary.Uvarint(raw)
		if n <= 0 {
			return nil, errors.New("invalid AST protobuf key")
		}
		raw = raw[n:]
		id, wire := key>>3, key&7
		if id == 0 || id > 536870911 || len(fields) >= 64 {
			return nil, errors.New("invalid AST protobuf field")
		}
		if _, exists := fields[id]; exists {
			return nil, errors.New("duplicate AST protobuf field")
		}
		var f astField
		f.wire = wire
		switch wire {
		case 0:
			v, n := binary.Uvarint(raw)
			if n <= 0 {
				return nil, errors.New("invalid AST varint")
			}
			f.number = v
			raw = raw[n:]
		case 2:
			l, n := binary.Uvarint(raw)
			if n <= 0 || l > uint64(len(raw)-n) {
				return nil, errors.New("invalid AST protobuf length")
			}
			raw = raw[n:]
			f.data = raw[:int(l)]
			raw = raw[int(l):]
		case 1:
			if len(raw) < 8 {
				return nil, errors.New("invalid AST fixed64")
			}
			f.data = raw[:8]
			raw = raw[8:]
		case 5:
			if len(raw) < 4 {
				return nil, errors.New("invalid AST fixed32")
			}
			f.data = raw[:4]
			raw = raw[4:]
		default:
			return nil, errors.New("unsupported AST protobuf wire type")
		}
		fields[id] = f
	}
	return fields, nil
}
func (f astFields) keys(ids ...uint64) bool {
	if len(f) != len(ids) {
		return false
	}
	for _, id := range ids {
		if _, ok := f[id]; !ok {
			return false
		}
	}
	return true
}
func (f astFields) numberIs(id, value uint64) bool {
	v, ok := f[id]
	return ok && v.wire == 0 && v.number == value
}
func (f astFields) bytes(id uint64) ([]byte, bool) { v, ok := f[id]; return v.data, ok && v.wire == 2 }
func (f astFields) str(id uint64, max int) (string, bool) {
	b, ok := f.bytes(id)
	return string(b), ok && len(b) <= max && utf8.Valid(b)
}
func (f astFields) nested(id uint64) (astFields, error) {
	b, ok := f.bytes(id)
	if !ok {
		return nil, errors.New("invalid AST protobuf message")
	}
	return readAST(b)
}
func astNum(raw []byte, id, value uint64) []byte {
	raw = binary.AppendUvarint(raw, id<<3)
	return binary.AppendUvarint(raw, value)
}
func astBytes(raw []byte, id uint64, value []byte) []byte {
	raw = binary.AppendUvarint(raw, id<<3|2)
	raw = binary.AppendUvarint(raw, uint64(len(value)))
	return append(raw, value...)
}
func astStr(raw []byte, id uint64, value string) []byte { return astBytes(raw, id, []byte(value)) }

var astNamedVoices = map[string]bool{"zh_female_vv_uranus_bigtts": true, "zh_male_jingqiangkanye_emo_mars_bigtts": true}
var astEight = map[string]bool{"zh": true, "en": true, "de": true, "fr": true, "es": true, "id": true, "ja": true, "pt": true}
var astExtra = map[string]bool{"ko": true, "ru": true, "it": true, "ar": true, "tr": true, "ms": true, "vi": true, "th": true, "nl": true, "ro": true, "pl": true, "cs": true, "yue-CN": true, "sh-CN": true}

func astPairOK(source, target, speaker string) bool {
	if speaker != "" && !astNamedVoices[speaker] {
		return false
	}
	if source == "zhen" && target == "zhen" {
		return true
	}
	if source == target {
		return false
	}
	if speaker == "" {
		return astEight[source] && astEight[target] && (source == "zh" || source == "en" || target == "zh" || target == "en")
	}
	return (astEight[source] || astExtra[source]) && (target == "zh" || target == "en")
}
func astAudioConfigOK(f astFields, input bool) bool {
	if input {
		if !f.keys(4, 5, 7, 8, 9) {
			return false
		}
		codec, ok := f.str(5, 8)
		if !ok || codec != "raw" {
			return false
		}
	} else if !f.keys(4, 7, 8, 9) {
		return false
	}
	format, ok := f.str(4, 8)
	return ok && ((input && format == "wav") || (!input && format == "pcm")) && f.numberIs(7, 16000) && f.numberIs(8, 16) && f.numberIs(9, 1)
}
func astAudioConfig(input bool) []byte {
	var b []byte
	if input {
		b = astStr(b, 4, "wav")
		b = astStr(b, 5, "raw")
	} else {
		b = astStr(b, 4, "pcm")
	}
	b = astNum(b, 7, 16000)
	b = astNum(b, 8, 16)
	return astNum(b, 9, 1)
}
func prepareASTStart(raw []byte, sessionID string) ([]byte, error) {
	if len(raw) == 0 || len(raw) > 4096 {
		return nil, errors.New("invalid AST start length")
	}
	f, e := readAST(raw)
	if e != nil || !f.keys(1, 2, 3, 4, 5, 6) || !f.numberIs(2, 100) {
		return nil, errors.New("invalid AST start event")
	}
	meta, e := f.nested(1)
	if e != nil || !meta.keys(4, 5, 6) {
		return nil, errors.New("invalid AST request metadata")
	}
	resource, ok := meta.str(4, 64)
	if !ok || resource != astResource {
		return nil, errors.New("invalid AST resource")
	}
	one, ok := meta.str(5, 64)
	two, ok2 := meta.str(6, 64)
	if !ok || !ok2 || one != two || uuid.Validate(one) != nil || uuid.Validate(sessionID) != nil {
		return nil, errors.New("invalid AST session ID")
	}
	user, e := f.nested(3)
	if e != nil || !user.keys(1, 3) {
		return nil, errors.New("invalid AST user")
	}
	if _, ok = user.str(1, 128); !ok {
		return nil, errors.New("invalid AST user")
	}
	if _, ok = user.str(3, 32); !ok {
		return nil, errors.New("invalid AST platform")
	}
	sourceAudio, e := f.nested(4)
	if e != nil || !astAudioConfigOK(sourceAudio, true) {
		return nil, errors.New("invalid AST input audio")
	}
	targetAudio, e := f.nested(5)
	if e != nil || !astAudioConfigOK(targetAudio, false) {
		return nil, errors.New("invalid AST output audio")
	}
	request, e := f.nested(6)
	if e != nil || !(request.keys(1, 2, 3) || request.keys(1, 2, 3, 4)) {
		return nil, errors.New("unsupported AST request options")
	}
	mode, ok := request.str(1, 8)
	if !ok || mode != "s2s" {
		return nil, errors.New("invalid AST mode")
	}
	source, ok := request.str(2, 16)
	target, ok2 := request.str(3, 16)
	if !ok || !ok2 {
		return nil, errors.New("invalid AST languages")
	}
	speaker := ""
	if _, exists := request[4]; exists {
		speaker, ok = request.str(4, 128)
		if !ok || speaker == "" {
			return nil, errors.New("invalid AST speaker")
		}
	}
	if !astPairOK(source, target, speaker) {
		return nil, errors.New("unsupported AST language pair or speaker")
	}
	// Rebuild only the app's supported start event, with gateway-generated IDs.
	var m, u, q []byte
	m = astStr(m, 4, astResource)
	m = astStr(m, 5, sessionID)
	m = astStr(m, 6, sessionID)
	u = astStr(u, 1, "lumo")
	u = astStr(u, 3, "Android")
	q = astStr(q, 1, "s2s")
	q = astStr(q, 2, source)
	q = astStr(q, 3, target)
	if speaker != "" {
		q = astStr(q, 4, speaker)
	}
	out := astBytes(nil, 1, m)
	out = astNum(out, 2, 100)
	out = astBytes(out, 3, u)
	out = astBytes(out, 4, astAudioConfig(true))
	out = astBytes(out, 5, astAudioConfig(false))
	out = astBytes(out, 6, q)
	return out, nil
}
func prepareASTEvent(raw []byte) ([]byte, int, bool, error) {
	f, e := readAST(raw)
	if e != nil {
		return nil, 0, false, e
	}
	if f.keys(2) && f.numberIs(2, 102) {
		return astNum(nil, 2, 102), 0, true, nil
	}
	if !f.keys(2, 4) || !f.numberIs(2, 200) {
		return nil, 0, false, errors.New("unsupported AST event")
	}
	audio, e := f.nested(4)
	if e != nil || !audio.keys(14) {
		return nil, 0, false, errors.New("invalid AST audio event")
	}
	pcm, ok := audio.bytes(14)
	if !ok || len(pcm) == 0 || len(pcm) > 6400 || len(pcm)%2 != 0 {
		return nil, 0, false, errors.New("invalid AST PCM frame")
	}
	return astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, pcm)), len(pcm), false, nil
}
func prepareASTCompactAudio(raw []byte) ([]byte, int, error) {
	pcm, err := imaADPCMDecode(raw, 6400)
	if err != nil {
		return nil, 0, err
	}
	return astBytes(astNum(nil, 2, 200), 4, astBytes(nil, 14, pcm)), len(pcm), nil
}
func encodeASTCompactTTS(normalized []byte, stepIndex *int) ([]byte, error) {
	f, err := readAST(normalized)
	if err != nil || !f.numberIs(2, 352) {
		return nil, errors.New("invalid AST TTS frame")
	}
	pcm, ok := f.bytes(3)
	if !ok || len(pcm) < 2 || len(pcm)%2 != 0 {
		return nil, errors.New("invalid AST TTS PCM")
	}
	block, err := imaADPCMEncode(pcm, stepIndex)
	if err != nil {
		return nil, err
	}
	out := make([]byte, 1+len(block))
	out[0] = astWireOpTTS
	copy(out[1:], block)
	return out, nil
}
func astFailureFrame(code int, message string) []byte {
	// Lumo's AST decoder reads the numeric meta field and safe message on Event 153.
	meta := []byte{}
	if safeSpeechCode(code) != 0 {
		meta = astNum(meta, 1, uint64(code))
	}
	meta = astStr(meta, 2, message)
	return astNum(astBytes(nil, 1, meta), 2, 153)
}
func sanitizeASTResponse(raw []byte) (out []byte, audio int, ready, terminal, failed bool, code int, e error) {
	f, e := readAST(raw)
	if e != nil {
		return nil, 0, false, false, false, 0, e
	}
	event, ok := f[2]
	if !ok || event.wire != 0 {
		return nil, 0, false, false, false, 0, errors.New("invalid AST response event")
	}
	if _, exists := f[1]; exists {
		meta, e := f.nested(1)
		if e != nil {
			return nil, 0, false, false, false, 0, e
		}
		// AST vendor codes are in the documented 20/45/55-million ranges; never
		// relay the vendor's response metadata or error message.
		for _, v := range meta {
			if v.wire == 0 && v.number >= 20000000 && v.number <= 99999999 {
				if code != 0 && code != int(v.number) {
					return nil, 0, false, false, false, 0, errors.New("ambiguous AST status")
				}
				code = int(v.number)
			}
		}
	}
	if event.number == 153 || (code != 0 && code != 20000000) {
		return astFailureFrame(code, "speech upstream failed"), 0, false, true, true, code, nil
	}
	switch event.number {
	case 150:
		return astNum(nil, 2, 150), 0, true, false, false, 0, nil
	case 152:
		return astNum(nil, 2, 152), 0, false, true, false, 0, nil
	case 250:
		return astNum(nil, 2, 250), 0, false, false, false, 0, nil
	case 651, 652, 654, 655:
		// Protobuf omits the default empty string. A silent segment can end
		// without a caption. Never overwrite a previous translation with it.
		if _, present := f[4]; !present {
			return nil, 0, false, false, false, 0, nil
		}
		text, ok := f.str(4, 16<<10)
		if !ok {
			return nil, 0, false, false, false, 0, errASTTranscript
		}
		if text == "" {
			return nil, 0, false, false, false, 0, nil
		}
		return astStr(astNum(nil, 2, event.number), 4, text), 0, false, false, false, 0, nil
	case 352:
		if _, present := f[3]; !present {
			return nil, 0, false, false, false, 0, nil
		}
		pcm, ok := f.bytes(3)
		if !ok || len(pcm) > speechMaxFrame || len(pcm)%2 != 0 {
			return nil, 0, false, false, false, 0, errASTPCMResponse
		}
		return astBytes(astNum(nil, 2, 352), 3, pcm), len(pcm), false, false, false, 0, nil
	default:
		return nil, 0, false, false, false, 0, nil // no usage/session IDs or unrecognized metadata
	}
}
