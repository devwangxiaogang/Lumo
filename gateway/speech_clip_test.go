package main

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSpeechClipNegotiation(t *testing.T) {
	for _, tc := range []struct {
		size    int
		compact bool
		format  string
	}{{1, false, "pcm"}, {60, true, "mp3"}, {61, true, "pcm"}} {
		req := `{"req_params":{"text":"` + strings.Repeat("a", tc.size) + `","speaker":"zh_female_vv_uranus_bigtts","audio_params":{"format":"pcm","sample_rate":24000}}}`
		b, n, e := prepareTTSFormat([]byte(req), tc.compact)
		if e != nil || n != tc.size || !bytes.Contains(b, []byte(`"format":"`+tc.format+`"`)) {
			t.Fatal(tc, e)
		}
		if bytes.Contains(b, []byte(`"bit_rate":32000`)) != (tc.format == "mp3") {
			t.Fatal("unexpected bitrate")
		}
		if tc.format == "mp3" {
			var result struct {
				Req struct {
					Additions string `json:"additions"`
				} `json:"req_params"`
			}
			if json.Unmarshal(b, &result) != nil || result.Req.Additions != `{"disable_default_bit_rate":true}` {
				t.Fatal("bitrate override missing")
			}
		}
		if _, _, e = prepareTTSFormat([]byte(strings.Replace(req, "pcm", "unexpected", 1)), true); e == nil {
			t.Fatal("invalid format")
		}
	}
}

func TestSpeechBinaryClip(t *testing.T) {
	s, tok, _ := speechFixture(t)
	body := `{"req_params":{"text":"ok","speaker":"zh_female_vv_uranus_bigtts","audio_params":{"format":"pcm","sample_rate":24000}}}`
	if _, _, err := prepareTTSFormat([]byte(strings.Replace(body, `"sample_rate":24000`, `"sample_rate":24000,"bit_rate":32000`, 1)), true); err == nil {
		t.Fatal("client overrode bitrate")
	}
	response := `{"code":0,"data":"AQI=","debug":"secret"}` + "\n" + `{"code":20000000,"data":"AwQ="}` + "\n"
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		raw, _ := io.ReadAll(r.Body)
		if !bytes.Contains(raw, []byte(`"format":"mp3"`)) || r.Header.Get("X-Lumo-Transport") != "" {
			t.Fatal("unexpected upstream request")
		}
		return reply(200, "application/json", response), nil
	})}, 2)
	run := func() *httptest.ResponseRecorder {
		r := req("POST", speechTTSPath, tok, body)
		r.Header.Set("X-Lumo-Clip", "mp3")
		r.Header.Set("X-Lumo-Transport", "clip-v1")
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		return w
	}
	w := run()
	if w.Code != 200 || w.Header().Get("Content-Length") != "4" || w.Header().Get("Content-Type") != "audio/mpeg" || !bytes.Equal(w.Body.Bytes(), []byte{1, 2, 3, 4}) {
		t.Fatal(w.Code, w.Body)
	}
	response = `{"code":0,"data":"AQI="}` + "\n" + `{"code":45000001,"message":"secret"}` + "\n"
	w = run()
	if w.Header().Get("X-Lumo-Transport") != "" || strings.Contains(w.Body.String(), "secret") || strings.Contains(w.Body.String(), "AQI=") {
		t.Fatal("incomplete clip escaped")
	}
}
