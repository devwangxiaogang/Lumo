package main

import (
	"errors"
	"math"
)

// Negotiated compact AST wire format between Lumo Android and Lumo Gateway.
// Upstream Doubao AST always receives standard 16 kHz PCM16 protobuf frames.
const (
	astWireHeader  = "X-Lumo-Ast-Wire"
	astWireADPCM   = "adpcm-v1"
	astWireOpAudio = 0x01 // client -> gateway: 0x01 + ADPCM block (maps to protobuf 200)
	astWireOpTTS   = 0x02 // gateway -> client: 0x02 + ADPCM block (maps from protobuf 352)
	astWireOpMute  = 0x03 // client -> gateway: 0x03 + (0x00 mute | 0x01 unmute downlink TTS)
)

var (
	imaIndexTable = [16]int{-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8}
	imaStepTable  = [89]int{
		7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
		50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
		253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
		1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
		3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
		12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
	}
)

func imaClampSample(v int) int {
	if v > math.MaxInt16 {
		return math.MaxInt16
	}
	if v < math.MinInt16 {
		return math.MinInt16
	}
	return v
}

func imaClampIndex(i int) int {
	if i < 0 {
		return 0
	}
	if i > 88 {
		return 88
	}
	return i
}

// imaADPCMEncode compresses signed 16-bit LE mono PCM into a self-contained
// 4-bit IMA ADPCM block:
//   [0..1] first sample (int16 LE)
//   [2]    initial step index (0..88)
//   [3]    flags (bit 0 = 1 when the final byte's high nibble is unused)
//   [4..]  packed 4-bit nibbles (low nibble first, then high nibble)
// stepIndex is updated in place so consecutive frames retain smooth adaptation.
func imaADPCMEncode(pcm []byte, stepIndex *int) ([]byte, error) {
	if len(pcm) < 2 || len(pcm)%2 != 0 {
		return nil, errors.New("invalid PCM length for ADPCM")
	}
	samples := len(pcm) / 2
	idx := 0
	if stepIndex != nil {
		idx = imaClampIndex(*stepIndex)
	}
	predictor := int(int16(uint16(pcm[0]) | uint16(pcm[1])<<8))
	remaining := samples - 1
	packedLen := (remaining + 1) / 2
	out := make([]byte, 4+packedLen)
	out[0] = byte(predictor)
	out[1] = byte(predictor >> 8)
	out[2] = byte(idx)
	if remaining%2 == 1 {
		out[3] = 1
	}
	for s := 1; s < samples; s++ {
		sample := int(int16(uint16(pcm[s*2]) | uint16(pcm[s*2+1])<<8))
		step := imaStepTable[idx]
		diff := sample - predictor
		code := 0
		if diff < 0 {
			code = 8
			diff = -diff
		}
		delta := step >> 3
		if diff >= step {
			code |= 4
			diff -= step
			delta += step
		}
		if diff >= step>>1 {
			code |= 2
			diff -= step >> 1
			delta += step >> 1
		}
		if diff >= step>>2 {
			code |= 1
			delta += step >> 2
		}
		if code&8 != 0 {
			predictor = imaClampSample(predictor - delta)
		} else {
			predictor = imaClampSample(predictor + delta)
		}
		idx = imaClampIndex(idx + imaIndexTable[code])
		nibblePos := s - 1
		if nibblePos&1 == 0 {
			out[4+nibblePos/2] = byte(code)
		} else {
			out[4+nibblePos/2] |= byte(code << 4)
		}
	}
	if stepIndex != nil {
		*stepIndex = idx
	}
	return out, nil
}

// imaADPCMDecode expands a self-contained ADPCM block back to signed 16-bit LE PCM.
// maxPCMBytes bounds the output size before allocation.
func imaADPCMDecode(block []byte, maxPCMBytes int) ([]byte, error) {
	if len(block) < 4 {
		return nil, errors.New("short ADPCM block")
	}
	idx := int(block[2])
	if idx > 88 {
		return nil, errors.New("invalid ADPCM step index")
	}
	flags := block[3]
	if flags > 1 {
		return nil, errors.New("invalid ADPCM flags")
	}
	packed := block[4:]
	if len(packed) == 0 && flags != 0 {
		return nil, errors.New("invalid empty ADPCM tail")
	}
	samples := 1 + len(packed)*2 - int(flags)
	pcmLen := samples * 2
	if pcmLen < 2 || pcmLen > maxPCMBytes {
		return nil, errors.New("ADPCM decoded length out of range")
	}
	if flags == 1 && (packed[len(packed)-1]&0xf0) != 0 {
		return nil, errors.New("non-zero ADPCM padding nibble")
	}
	pcm := make([]byte, pcmLen)
	predictor := int(int16(uint16(block[0]) | uint16(block[1])<<8))
	pcm[0] = byte(predictor)
	pcm[1] = byte(predictor >> 8)
	for s := 1; s < samples; s++ {
		nibblePos := s - 1
		b := packed[nibblePos/2]
		var code int
		if nibblePos&1 == 0 {
			code = int(b & 0x0f)
		} else {
			code = int(b >> 4)
		}
		step := imaStepTable[idx]
		delta := step >> 3
		if code&4 != 0 {
			delta += step
		}
		if code&2 != 0 {
			delta += step >> 1
		}
		if code&1 != 0 {
			delta += step >> 2
		}
		if code&8 != 0 {
			predictor = imaClampSample(predictor - delta)
		} else {
			predictor = imaClampSample(predictor + delta)
		}
		idx = imaClampIndex(idx + imaIndexTable[code])
		pcm[s*2] = byte(predictor)
		pcm[s*2+1] = byte(predictor >> 8)
	}
	return pcm, nil
}
