package main

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }
func reply(status int, contentType, body string) *http.Response {
	return &http.Response{StatusCode: status, Header: http.Header{"Content-Type": []string{contentType}}, Body: io.NopCloser(strings.NewReader(body)), ContentLength: int64(len(body))}
}
func fixture(t *testing.T) (*store, string, string) {
	t.Helper()
	dir := t.TempDir()
	if err := os.Chmod(dir, 0700); err != nil {
		t.Fatal(err)
	}
	if e := createMaster(dir); e != nil {
		t.Fatal(e)
	}
	s, e := openStore(dir)
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { s.db.Close() })
	ctx := context.Background()
	for _, p := range []struct {
		id, root string
		ms       []string
	}{
		{"deepseek", "https://api.deepseek.com/v1", []string{"approved", "other"}},
		{"gemini", "https://generativelanguage.googleapis.com/v1", []string{"gemini-approved"}},
		{"doubao", "https://ark.cn-beijing.volces.com/api/v3", []string{"doubao-approved"}},
		{"custom", "https://example.com/v1", []string{"custom-approved"}},
	} {
		if e = s.setProvider(ctx, p.id, p.root, "server-only-secret-"+p.id, p.ms); e != nil {
			t.Fatal(e)
		}
	}
	token, e := s.newDevice(ctx, device{id: "phone", providers: []string{"deepseek", "gemini", "doubao"}, modelScopes: []string{"deepseek:approved", "gemini:gemini-approved", "doubao:doubao-approved"}, rpm: 100, daily: 100, parallel: 2})
	if e != nil {
		t.Fatal(e)
	}
	return s, token, dir
}
func req(method, path, token, body string) *http.Request {
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
	}
	if method == "POST" {
		r.Header.Set("Content-Type", "application/json")
	}
	return r
}
func TestGatewayRouteAndCredentials(t *testing.T) {
	s, token, _ := fixture(t)
	var calls int
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		if r.Header.Get("Cookie") != "" || r.Header.Get("X-Forwarded-For") != "" || r.Header.Get("X-Client-Secret") != "" || r.Header.Get("Authorization") == token {
			t.Fatal("client metadata crossed boundary")
		}
		b, _ := io.ReadAll(r.Body)
		switch calls {
		case 1:
			if r.URL.String() != "https://api.deepseek.com/v1/chat/completions" || r.Header.Get("Authorization") != "Bearer server-only-secret-deepseek" || r.Header.Get("X-Goog-Api-Key") != "" || string(b) != `{"model":"approved","stream":true}` {
				t.Fatalf("bad deepseek mapping: %s", r.URL)
			}
		case 2:
			if r.URL.String() != "https://generativelanguage.googleapis.com/v1/interactions?alt=sse" || r.Header.Get("X-Goog-Api-Key") != "server-only-secret-gemini" || r.Header.Get("Authorization") != "" {
				t.Fatalf("bad Gemini mapping: %s", r.URL)
			}
		case 3:
			if r.URL.String() != "https://ark.cn-beijing.volces.com/api/v3/responses" || r.Header.Get("Authorization") != "Bearer server-only-secret-doubao" {
				t.Fatalf("bad Ark mapping: %s", r.URL)
			}
		}
		return reply(200, "application/json", `{"ok":true}`), nil
	})}, 2)
	for _, x := range []struct {
		path, body string
		google     bool
	}{
		{"/providers/deepseek/v1/chat/completions", `{"model":"approved","stream":true}`, false},
		{"/providers/gemini/v1beta/interactions?alt=sse", `{"model":"gemini-approved","generation_config":{"max_output_tokens":1000},"store":false}`, true},
		{"/providers/doubao/v1/responses", `{"model":"doubao-approved","max_output_tokens":100}`, false},
	} {
		r := req("POST", x.path, token, x.body)
		r.Header.Set("Cookie", "never")
		r.Header.Set("X-Forwarded-For", "never")
		r.Header.Set("X-Client-Secret", "never")
		if x.google {
			r.Header.Del("Authorization")
			r.Header.Set("X-Goog-Api-Key", token)
		}
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		if w.Code != 200 || !strings.Contains(w.Body.String(), "ok") {
			t.Fatalf("%s: %d %s", x.path, w.Code, w.Body.String())
		}
	}
}
func TestRejectedBeforeUpstream(t *testing.T) {
	s, token, _ := fixture(t)
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		t.Fatal("rejected request forwarded")
		return nil, errors.New("unexpected")
	})}, 2)
	for _, x := range []struct {
		path, token, body, mutate string
		code                      int
	}{
		{"/providers/deepseek/v1/chat/completions", "", `{"model":"approved"}`, "", 401},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"approved"}`, "both", 401},
		{"/providers/custom/v1/chat/completions", token, `{"model":"custom-approved"}`, "", 403},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"other"}`, "", 403},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"approved","Model":"other"}`, "", 400},
		{"/providers/gemini/v1/interactions", token, `{"model":"gemini-approved","generation_config":{"max_output_tokens":20000}}`, "", 400},
		{"/providers/gemini/v1/interactions", token, `{"model":"gemini-approved","generation_config":{"maxOutputTokens":20000,"max_output_tokens":200}}`, "", 400},
		{"/providers/doubao/v1/images/generations", token, `{"model":"doubao-approved","n":2}`, "", 400},
		{"/providers/doubao/v1/images/generations", token, `{"model":"doubao-approved","sequential_image_generation_options":{"max_images":2}}`, "", 400},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"approved","max_tokens":20000}`, "", 400},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"approved"}`, "gzip", 415},
		{"/providers/deepseek/v1/chat/completions?key=other", token, `{"model":"approved"}`, "", 404},
		{"/providers/gemini/v1/interactions?alt=sse&alt=sse", token, `{"model":"gemini-approved"}`, "", 404},
		{"/providers/deepseek/v1/../chat/completions", token, `{"model":"approved"}`, "", 404},
		{"/providers/deepseek/v1/images/generations", token, `{"model":"approved"}`, "", 404},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"approved"} trailing`, "", 400},
		{"/providers/deepseek/v1/chat/completions", token, `{"model":"approved","input":"` + strings.Repeat("x", maxRequest) + `"}`, "", 413},
	} {
		r := req("POST", x.path, x.token, x.body)
		if x.mutate == "both" {
			r.Header.Set("X-Goog-Api-Key", token)
		} else if x.mutate == "gzip" {
			r.Header.Set("Content-Encoding", "gzip")
		}
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		if w.Code != x.code {
			t.Errorf("%s %s: got %d want %d", x.path, x.mutate, w.Code, x.code)
		}
	}
}
func TestActualCatalogFilteredAndUpstreamErrorsSanitized(t *testing.T) {
	s, token, _ := fixture(t)
	mode := 0
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		mode++
		switch mode {
		case 1:
			return reply(200, "application/json", `{"data":[{"id":"approved","name":"OK"},{"id":"other"},{"id":"secret-model"}]}`), nil
		case 2:
			return reply(200, "application/json", `{"models":[{"name":"models/gemini-approved"},{"name":"models/gemini-hidden"}],"nextPageToken":"hidden"}`), nil
		default:
			res := reply(403, "application/json", `{"error":"server-only-secret-deepseek"}`)
			res.Header.Set("X-Internal-Secret", "server-only-secret-deepseek")
			return res, nil
		}
	})}, 2)
	for _, r := range []*http.Request{req("GET", "/providers/deepseek/v1/models", token, ""), req("GET", "/providers/gemini/v1/models", token, "")} {
		w := httptest.NewRecorder()
		g.ServeHTTP(w, r)
		b := w.Body.String()
		if w.Code != 200 || !strings.Contains(b, "approved") || strings.Contains(b, "other") || strings.Contains(b, "hidden") || strings.Contains(b, "secret-model") {
			t.Fatalf("bad catalog %d %s", w.Code, b)
		}
	}
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("POST", "/providers/deepseek/v1/chat/completions", token, `{"model":"approved"}`))
	if w.Code != 403 || strings.Contains(w.Body.String(), "server-only-secret") || w.Header().Get("X-Internal-Secret") != "" {
		t.Fatal("upstream error leaked")
	}
}
func TestStoreEncryptionRevocationQuotaAndPersistence(t *testing.T) {
	s, token, dir := fixture(t)
	ctx := context.Background()
	p, e := s.provider(ctx, "deepseek")
	if e != nil || p.key != "server-only-secret-deepseek" {
		t.Fatal("cannot decrypt")
	}
	d, e := s.device(ctx, token)
	if e != nil {
		t.Fatal(e)
	}
	d.rpm = 2
	d.daily = 3
	now := time.Date(2026, 12, 26, 1, 0, 0, 0, time.UTC)
	for i := 0; i < 2; i++ {
		if e = s.reserve(ctx, d, now); e != nil {
			t.Fatal(e)
		}
	}
	if e = s.reserve(ctx, d, now); !errors.Is(e, errQuota) {
		t.Fatal("minute quota not enforced")
	}
	if e = s.reserve(ctx, d, now.Add(time.Minute)); e != nil {
		t.Fatal(e)
	}
	if e = s.reserve(ctx, d, now.Add(2*time.Minute)); !errors.Is(e, errQuota) {
		t.Fatal("daily quota not enforced")
	}
	if e = s.db.Close(); e != nil {
		t.Fatal(e)
	}
	for _, file := range []string{"gateway.db", "gateway.db-wal"} {
		data, e := os.ReadFile(filepath.Join(dir, file))
		if os.IsNotExist(e) {
			continue
		}
		if e != nil {
			t.Fatal(e)
		}
		if strings.Contains(string(data), "server-only-secret") || strings.Contains(string(data), token) {
			t.Fatal("plaintext credential persisted")
		}
	}
	again, e := openStore(dir)
	if e != nil {
		t.Fatal(e)
	}
	defer again.db.Close()
	if e = again.reserve(ctx, d, now.Add(3*time.Minute)); !errors.Is(e, errQuota) {
		t.Fatal("quota reset by restart")
	}
	if e = again.reserve(ctx, d, now.Add(25*time.Hour)); e != nil {
		t.Fatal("UTC day should reset")
	}
	if e = again.revoke(ctx, "phone"); e != nil {
		t.Fatal(e)
	}
	if _, e = again.device(ctx, token); !errors.Is(e, errMissing) {
		t.Fatal("revoked token accepted")
	}
	if e = again.reserve(ctx, d, now.Add(25*time.Hour)); !errors.Is(e, errMissing) {
		t.Fatal("revoked device reserved")
	}
}
func TestConcurrencyAndClientCancellationAndStreaming(t *testing.T) {
	s, token, _ := fixture(t)
	canceled := make(chan struct{})
	var calls atomic.Int32
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		calls.Add(1)
		reader, writer := io.Pipe()
		go func() {
			defer close(canceled)
			defer writer.Close()
			_, _ = io.WriteString(writer, "data: first\n\n")
			<-r.Context().Done()
		}()
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": []string{"text/event-stream"}}, Body: reader, ContentLength: -1}, nil
	})}, 1)
	server := httptest.NewServer(g)
	defer server.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	request, e := http.NewRequestWithContext(ctx, "POST", server.URL+"/providers/deepseek/v1/chat/completions", strings.NewReader(`{"model":"approved","stream":true}`))
	if e != nil {
		t.Fatal(e)
	}
	request.Header.Set("Authorization", "Bearer "+token)
	request.Header.Set("Content-Type", "application/json")
	client := &http.Client{Timeout: 3 * time.Second}
	resp, e := client.Do(request)
	if e != nil {
		t.Fatal(e)
	}
	defer resp.Body.Close()
	line, e := bufio.NewReader(resp.Body).ReadString('\n')
	if e != nil || line != "data: first\n" || resp.Header.Get("X-Accel-Buffering") != "no" {
		t.Fatalf("first SSE chunk not flushed: %q %v", line, e)
	}
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("POST", "/providers/deepseek/v1/chat/completions", token, `{"model":"approved"}`))
	if w.Code != 429 || calls.Load() != 1 {
		t.Fatal("global concurrency limit not enforced")
	}
	cancel()
	select {
	case <-canceled:
	case <-time.After(2 * time.Second):
		t.Fatal("client cancellation not propagated")
	}
}
func TestUpstreamRedirectAndSSRFPolicy(t *testing.T) {
	c := newHTTPClient()
	if c.CheckRedirect(nil, nil) != http.ErrUseLastResponse {
		t.Fatal("redirect must stop")
	}
	for _, x := range []string{"127.0.0.1", "10.0.0.1", "169.254.169.254", "192.168.0.1", "100.64.0.1", "::1", "fc00::1", "::ffff:127.0.0.1", "64:ff9b::a00:1"} {
		if publicIP(net.ParseIP(x)) {
			t.Errorf("private/special IP allowed: %s", x)
		}
	}
	for _, x := range []string{"8.8.8.8", "2001:4860:4860::8888"} {
		if !publicIP(net.ParseIP(x)) {
			t.Errorf("public IP rejected: %s", x)
		}
	}
	for _, raw := range []string{"http://api.example.com", "https://user:key@api.example.com", "https://127.0.0.1", "https://api.example.com:444", "https://api.example.com?key=x", "https://api.example.com/path/../x", "https://api.example.com/a%2fb"} {
		if _, e := normalizeBase(raw); e == nil {
			t.Errorf("invalid root accepted: %s", raw)
		}
	}
}
func TestAdminAuthCSRFAndNoSecrets(t *testing.T) {
	s, token, _ := fixture(t)
	a := &adminHandler{s: s, host: "127.0.0.1:8788", pass: "password", csrf: "nonce"}
	run := func(method, path, host, origin, pw string, form url.Values) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, "http://"+host+path, strings.NewReader(form.Encode()))
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		if pw != "" {
			r.SetBasicAuth("admin", pw)
		}
		if origin != "" {
			r.Header.Set("Origin", origin)
		}
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		return w
	}
	for _, x := range []struct {
		host, origin, pw, csrf string
		want                   int
	}{
		{"attacker.example", "http://attacker.example", "password", "nonce", 404},
		{"127.0.0.1:8788", "", "", "nonce", 401},
		{"127.0.0.1:8788", "http://evil.example", "password", "nonce", 403},
		{"127.0.0.1:8788", "http://127.0.0.1:8788", "password", "bad", 403},
	} {
		w := run("POST", "/revoke", x.host, x.origin, x.pw, url.Values{"id": {"phone"}, "csrf": {x.csrf}})
		if w.Code != x.want {
			t.Fatalf("admin boundary: wanted %d got %d", x.want, w.Code)
		}
	}
	w := run("GET", "/", "127.0.0.1:8788", "", "password", nil)
	if w.Code != 200 || strings.Contains(w.Body.String(), token) || strings.Contains(w.Body.String(), "server-only-secret") || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("private admin leaks stored secrets")
	}
	w = run("POST", "/revoke", "127.0.0.1:8788", "http://127.0.0.1:8788", "password", url.Values{"csrf": {"nonce"}, "id": {"phone"}})
	if w.Code != 200 {
		t.Fatal(fmt.Sprint(w.Code))
	}
	if _, e := s.device(context.Background(), token); !errors.Is(e, errMissing) {
		t.Fatal("admin revoke not effective")
	}
}

func TestTwoStreamsCancelOneFreesExactlyOneSlot(t *testing.T) {
	s, token, _ := fixture(t)
	var calls atomic.Int32
	ended := make(chan int32, 3)
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		id := calls.Add(1)
		reader, writer := io.Pipe()
		go func() {
			defer writer.Close()
			_, _ = io.WriteString(writer, fmt.Sprintf("data: %d\n\n", id))
			<-r.Context().Done()
			ended <- id
		}()
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": {"text/event-stream"}}, Body: reader, ContentLength: -1}, nil
	})}, 2)
	server := httptest.NewServer(g)
	defer server.Close()
	open := func(want string) (func(), *http.Response) {
		ctx, cancel := context.WithCancel(context.Background())
		request, _ := http.NewRequestWithContext(ctx, "POST", server.URL+"/providers/deepseek/v1/chat/completions", strings.NewReader(`{"model":"approved","stream":true}`))
		request.Header.Set("Authorization", "Bearer "+token)
		request.Header.Set("Content-Type", "application/json")
		resp, e := (&http.Client{Timeout: 3 * time.Second}).Do(request)
		if e != nil {
			cancel()
			t.Fatal(e)
		}
		cleanup := func() { cancel(); resp.Body.Close() }
		line, e := bufio.NewReader(resp.Body).ReadString('\n')
		if e != nil || line != want {
			cleanup()
			t.Fatalf("first event not flushed: %q %v", line, e)
		}
		return cleanup, resp
	}
	c1, _ := open("data: 1\n")
	defer c1()
	c2, _ := open("data: 2\n")
	defer c2()
	select {
	case got := <-ended:
		t.Fatalf("upstream %d ended before client saw first event", got)
	default:
	}
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("POST", "/providers/deepseek/v1/chat/completions", token, `{"model":"approved"}`))
	if w.Code != 429 || calls.Load() != 2 {
		t.Fatal("third request should be rejected at two active streams")
	}
	c1()
	select {
	case got := <-ended:
		if got != 1 {
			t.Fatalf("wrong stream canceled: %d", got)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("cancel didn't close upstream")
	}
	deadline := time.Now().Add(2 * time.Second)
	for {
		g.mu.Lock()
		active := g.total
		g.mu.Unlock()
		if active == 1 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("canceled request failed to free one slot")
		}
		time.Sleep(5 * time.Millisecond)
	}
	c3, _ := open("data: 3\n")
	defer c3()
	g.mu.Lock()
	active := g.total
	g.mu.Unlock()
	if active != 2 || calls.Load() != 3 {
		t.Fatal("replacement did not reuse freed slot")
	}
	select {
	case got := <-ended:
		t.Fatalf("another active stream ended unexpectedly: %d", got)
	default:
	}
}
func TestOversizedUpstreamResponseRejected(t *testing.T) {
	s, token, _ := fixture(t)
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		response := reply(200, "application/json", `{"unused":true}`)
		response.ContentLength = maxResponse + 1
		return response, nil
	})}, 2)
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("POST", "/providers/deepseek/v1/chat/completions", token, `{"model":"approved"}`))
	if w.Code != 502 || strings.Contains(w.Body.String(), "unused") {
		t.Fatal("oversize response was not rejected")
	}
}
