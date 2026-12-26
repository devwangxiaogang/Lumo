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
			if r.URL.Query().Get("pageSize") != "1000" {
				t.Fatal("missing bounded page size")
			}
			return reply(200, "application/json", `{"models":[{"name":"models/gemini-approved"},{"name":"models/gemini-hidden"}],"nextPageToken":"hidden"}`), nil
		case 3:
			if r.URL.Query().Get("pageToken") != "hidden" || r.URL.Host != "generativelanguage.googleapis.com" {
				t.Fatal("unsafe or missing pagination")
			}
			return reply(200, "application/json", `{"models":[{"name":"models/gemini-approved"},{"name":"models/gemini-hidden-page2"}]}`), nil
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
		{"127.0.0.1:8788", "null", "password", "nonce", 403},
		{"127.0.0.1:8788", "", "password", "nonce", 403},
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
	if w.Code != http.StatusSeeOther || w.Header().Get("Location") != "/" {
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

func TestProviderDefaultsAndKeyRotationPreserveExplicitSettings(t *testing.T) {
	s, _, dir := fixture(t)
	ctx := context.Background()
	// Existing explicit roots and policies survive omission during key rotation.
	if e := s.setProvider(ctx, "deepseek", "https://trusted.example.com/v2", "rotation-one", []string{"approved"}); e != nil {
		t.Fatal(e)
	}
	if e := s.setProvider(ctx, "deepseek", "", "rotation-two", nil); e != nil {
		t.Fatal(e)
	}
	p, e := s.provider(ctx, "deepseek")
	if e != nil || p.base != "https://trusted.example.com/v2" || p.key != "rotation-two" || !p.allowsModel("approved") || p.allowsModel("other") {
		t.Fatal("rotation widened explicit policy or changed root")
	}
	// Missing provider works without base/model on first setup, via the actual CLI.
	t.Setenv("LUMO_GATEWAY_DATA_DIR", dir)
	if e = run([]string{"provider-set", "--id", "openai"}, strings.NewReader("openai-only-key"), io.Discard, io.Discard); e != nil {
		t.Fatal(e)
	}
	p, e = s.provider(ctx, "openai")
	if e != nil || p.base != "https://api.openai.com/v1" || p.key != "openai-only-key" || len(p.models) != 1 || p.models[0] != "*" || !p.allowsModel("gpt-new") || p.allowsModel("*") || p.allowsModel("not valid") {
		t.Fatal("incorrect new OpenAI defaults")
	}
	// Check all known roots even if no provider existed in a pre-upgrade DB.
	for id, root := range map[string]string{"deepseek": "https://api.deepseek.com/v1", "gemini": "https://generativelanguage.googleapis.com/v1", "doubao": "https://ark.cn-beijing.volces.com/api/v3"} {
		if _, e = s.db.ExecContext(ctx, `DELETE FROM providers WHERE id=?`, id); e != nil {
			t.Fatal(e)
		}
		if e = s.setProvider(ctx, id, "", "synthetic-key", nil); e != nil {
			t.Fatal(e)
		}
		p, e = s.provider(ctx, id)
		if e != nil || p.base != root || !p.allowsModel("model-new") {
			t.Fatalf("bad defaults for %s", id)
		}
	}
	// The custom slot has no implicit remote root. Once configured, omitted base stays put.
	if _, e = s.db.ExecContext(ctx, `DELETE FROM providers WHERE id='custom'`); e != nil {
		t.Fatal(e)
	}
	if e = s.setProvider(ctx, "custom", "", "synthetic-key", nil); e == nil {
		t.Fatal("custom without explicit root accepted")
	}
	if e = s.setProvider(ctx, "custom", "https://openrouter.ai/api/v1", "synthetic-key", nil); e != nil {
		t.Fatal(e)
	}
	if e = s.setProvider(ctx, "custom", "", "rotated", nil); e != nil {
		t.Fatal(e)
	}
	p, e = s.provider(ctx, "custom")
	if e != nil || p.base != "https://openrouter.ai/api/v1" || !p.allowsModel("provider/new-model") {
		t.Fatal("custom root/policy lost")
	}
	// Only explicit wildcard widens an existing restricted policy; rejecting malformed mixed lists is fail-closed.
	if e = s.setProvider(ctx, "openai", "", "one", []string{"gpt-approved"}); e != nil {
		t.Fatal(e)
	}
	if e = run([]string{"provider-set", "--id", "openai"}, strings.NewReader("two"), io.Discard, io.Discard); e != nil {
		t.Fatal(e)
	}
	p, e = s.provider(ctx, "openai")
	if e != nil || p.allowsModel("gpt-new") {
		t.Fatal("omitted CLI flag widened existing policy")
	}
	if e = s.setProvider(ctx, "openai", "", "three", []string{"*", "gpt-approved"}); e == nil {
		t.Fatal("mixed wildcard accepted")
	}
	if e = run([]string{"provider-set", "--id", "openai", "--models", "*"}, strings.NewReader("four"), io.Discard, io.Discard); e != nil {
		t.Fatal(e)
	}
	p, e = s.provider(ctx, "openai")
	if e != nil || !p.allowsModel("gpt-new") {
		t.Fatal("explicit wildcard not applied")
	}
	for _, corrupt := range []string{"", "*,gpt-approved", " gpt-approved", "??"} {
		if _, e = s.db.ExecContext(ctx, `UPDATE providers SET models=? WHERE id='openai'`, corrupt); e != nil {
			t.Fatal(e)
		}
		if _, e = s.provider(ctx, "openai"); e == nil {
			t.Fatalf("corrupt stored policy accepted: %q", corrupt)
		}
		if e = s.setProvider(ctx, "openai", "", "rotation", nil); e == nil {
			t.Fatal("omission repaired malformed config by widening it")
		}
	}
}
func TestWildcardOpenAICatalogAndIndependentDeviceScopes(t *testing.T) {
	s, oldToken, _ := fixture(t)
	ctx := context.Background()
	if e := s.setProvider(ctx, "openai", "", "openai-only-key", nil); e != nil {
		t.Fatal(e)
	}
	unlimited, e := s.newDevice(ctx, device{id: "openai-device", providers: []string{"openai"}, rpm: 100, daily: 100, parallel: 2})
	if e != nil {
		t.Fatal(e)
	}
	scoped, e := s.newDevice(ctx, device{id: "openai-restricted-device", providers: []string{"openai"}, modelScopes: []string{"openai:gpt-approved"}, rpm: 100, daily: 100, parallel: 2})
	if e != nil {
		t.Fatal(e)
	}
	if _, e = s.newDevice(ctx, device{id: "invalid-wildcard-device", providers: []string{"openai"}, modelScopes: []string{"openai:*"}, rpm: 100, daily: 100, parallel: 2}); e == nil {
		t.Fatal("implicit device wildcard accepted")
	}
	var calls int
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		if r.URL.Scheme != "https" || r.URL.Host != "api.openai.com" || r.Header.Get("Authorization") != "Bearer openai-only-key" || r.Header.Get("X-Goog-Api-Key") != "" {
			t.Fatal("OpenAI route used wrong upstream or credentials")
		}
		switch r.URL.Path {
		case "/v1/models":
			return reply(200, "application/json", `{"data":[{"id":"gpt-approved"},{"id":"gpt-new"},{"id":"gpt-new"},{"id":"gpt invalid"},{"id":"*"},{"id":5}]}`), nil
		case "/v1/responses":
			raw, _ := io.ReadAll(r.Body)
			if strings.Contains(string(raw), "gpt-upstream-denied") {
				return reply(403, "application/json", `{"error":"openai-only-key"}`), nil
			}
			return reply(200, "application/json", `{"status":"completed"}`), nil
		case "/v1/chat/completions", "/v1/images/generations":
			return reply(200, "application/json", `{"ok":true}`), nil
		default:
			t.Fatalf("unexpected route %s", r.URL.Path)
			return nil, errors.New("unexpected")
		}
	})}, 2)
	get := func(token string) *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		g.ServeHTTP(w, req("GET", "/providers/openai/v1/models", token, ""))
		return w
	}
	w := get(unlimited)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "gpt-approved") || strings.Count(w.Body.String(), "gpt-new") != 1 || strings.Contains(w.Body.String(), "gpt invalid") || strings.Contains(w.Body.String(), `"*"`) {
		t.Fatalf("wildcard catalog wrong: %d %s", w.Code, w.Body.String())
	}
	w = get(scoped)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "gpt-approved") || strings.Contains(w.Body.String(), "gpt-new") {
		t.Fatalf("device scope not applied: %d %s", w.Code, w.Body.String())
	}
	post := func(token, path, model string) *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		g.ServeHTTP(w, req("POST", path, token, fmt.Sprintf(`{"model":%q}`, model)))
		return w
	}
	for _, path := range []string{"responses", "chat/completions", "images/generations"} {
		if w = post(unlimited, "/providers/openai/v1/"+path, "gpt-new"); w.Code != 200 {
			t.Fatalf("allowed route %s returned %d", path, w.Code)
		}
	}
	if w = post(unlimited, "/providers/openai/v1/responses", "gpt-upstream-denied"); w.Code != 403 || strings.Contains(w.Body.String(), "openai-only-key") {
		t.Fatal("upstream account denial not respected/redacted")
	}
	before := calls
	for _, x := range []struct {
		token, path, model string
		status             int
	}{
		{scoped, "/providers/openai/v1/responses", "gpt-new", 403},
		{unlimited, "/providers/custom/v1/chat/completions", "custom-approved", 403},
		{oldToken, "/providers/openai/v1/responses", "gpt-approved", 403},
		{unlimited, "/providers/openai/v1/responses?url=https://evil.example", "gpt-new", 404},
		{unlimited, "/providers/openai/v1/responses", "*", 400},
	} {
		if w = post(x.token, x.path, x.model); w.Code != x.status {
			t.Fatalf("authorization boundary %s: got %d expected %d", x.path, w.Code, x.status)
		}
	}
	if calls != before {
		t.Fatal("denied request contacted upstream")
	}
}

func TestAdminProviderPrefillsAndExplicitPolicyPreservation(t *testing.T) {
	s, _, _ := fixture(t)
	ctx := context.Background()
	if e := s.setProvider(ctx, "deepseek", "https://trusted.example.com/v2", "prior-secret", []string{"approved"}); e != nil {
		t.Fatal(e)
	}
	rows, e := s.listProviders(ctx)
	if e != nil {
		t.Fatal(e)
	}
	forms := providerForms(rows)
	for _, f := range forms {
		switch f.ID {
		case "openai":
			if f.Configured || f.Base != "https://api.openai.com/v1" || f.Models != "*" {
				t.Fatal("new OpenAI prefill invalid")
			}
		case "deepseek":
			if !f.Configured || f.Base != "https://trusted.example.com/v2" || f.Models != "approved" {
				t.Fatal("configured provider prefill reset")
			}
		}
	}
	a := &adminHandler{s: s, host: "127.0.0.1:8788", pass: "password", csrf: "nonce"}
	web := func(method, path string, values url.Values) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, "http://127.0.0.1:8788"+path, strings.NewReader(values.Encode()))
		r.SetBasicAuth("admin", "password")
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		r.Header.Set("Origin", "http://127.0.0.1:8788")
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		return w
	}
	w := web("GET", "/", nil)
	if w.Code != 200 || !strings.Contains(w.Body.String(), `name="id" value="openai"`) || !strings.Contains(w.Body.String(), `value="https://api.openai.com/v1"`) || !strings.Contains(w.Body.String(), `value="https://trusted.example.com/v2"`) || strings.Contains(w.Body.String(), "prior-secret") {
		t.Fatal("admin prefilled HTML incorrect or credential exposed")
	}
	w = web("POST", "/provider", url.Values{"csrf": {"nonce"}, "id": {"openai"}, "base": {""}, "models": {""}, "key": {"new-openai-secret"}})
	if w.Code != http.StatusSeeOther || w.Header().Get("Location") != "/" || strings.Contains(w.Body.String(), "new-openai-secret") {
		t.Fatal("admin new provider default save failed or exposed secret")
	}
	p, e := s.provider(ctx, "openai")
	if e != nil || p.base != "https://api.openai.com/v1" || !p.allowsModel("gpt-new") {
		t.Fatal("admin defaults not saved")
	}
	w = web("POST", "/provider", url.Values{"csrf": {"nonce"}, "id": {"deepseek"}, "base": {""}, "models": {""}, "key": {"rotated-secret"}})
	if w.Code != http.StatusSeeOther || w.Header().Get("Location") != "/" {
		t.Fatal("admin rotation failed")
	}
	p, e = s.provider(ctx, "deepseek")
	if e != nil || p.base != "https://trusted.example.com/v2" || p.allowsModel("other") {
		t.Fatal("admin omitted fields widened existing policy")
	}
}
func TestGeminiWildcardCatalogPaginatedAndBounded(t *testing.T) {
	s, _, _ := fixture(t)
	ctx := context.Background()
	if e := s.setProvider(ctx, "gemini", "", "rotated-gemini", []string{"*"}); e != nil {
		t.Fatal(e)
	}
	token, e := s.newDevice(ctx, device{id: "gemini-all", providers: []string{"gemini"}, rpm: 100, daily: 100, parallel: 2})
	if e != nil {
		t.Fatal(e)
	}
	mode := 0
	calls := 0
	g := newGateway(s, &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
		calls++
		if r.URL.Host != "generativelanguage.googleapis.com" || r.URL.Path != "/v1/models" || r.Header.Get("X-Goog-Api-Key") != "rotated-gemini" {
			t.Fatal("catalog pagination not bound to configured upstream")
		}
		if mode == 1 {
			return reply(200, "application/json", `{"models":[{"name":"models/gemini-loop"}],"nextPageToken":"repeated"}`), nil
		}
		switch r.URL.Query().Get("pageToken") {
		case "":
			return reply(200, "application/json", `{"models":[{"name":"models/gemini-first"}],"nextPageToken":"opaque/+&?"}`), nil
		case "opaque/+&?":
			return reply(200, "application/json", `{"models":[{"name":"models/gemini-first"},{"name":"models/gemini-second"},{"name":"models/*"}]}`), nil
		default:
			return nil, errors.New("unexpected page")
		}
	})}, 2)
	w := httptest.NewRecorder()
	g.ServeHTTP(w, req("GET", "/providers/gemini/v1/models", token, ""))
	if w.Code != 200 || calls != 2 || strings.Count(w.Body.String(), "gemini-first") != 1 || !strings.Contains(w.Body.String(), "gemini-second") || strings.Contains(w.Body.String(), "opaque") || strings.Contains(w.Body.String(), "models/*") {
		t.Fatalf("Gemini wildcard paging wrong %d %s", w.Code, w.Body.String())
	}
	mode = 1
	calls = 0
	w = httptest.NewRecorder()
	g.ServeHTTP(w, req("GET", "/providers/gemini/v1/models", token, ""))
	if w.Code != 502 || calls != 2 || strings.Contains(w.Body.String(), "gemini-loop") {
		t.Fatal("repeated page token did not fail closed")
	}
}

func TestAdminPostRedirectAndOneTimeDeviceToken(t *testing.T) {
	s, oldToken, _ := fixture(t)
	a := &adminHandler{s: s, host: "127.0.0.1:8788", pass: "password", csrf: "nonce"}
	request := func(method, path, origin, pw string, form url.Values, cookie *http.Cookie) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, "http://127.0.0.1:8788"+path, strings.NewReader(form.Encode()))
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		if origin != "" {
			r.Header.Set("Origin", origin)
		}
		if pw != "" {
			r.SetBasicAuth("admin", pw)
		}
		if cookie != nil {
			r.AddCookie(cookie)
		}
		w := httptest.NewRecorder()
		a.ServeHTTP(w, r)
		return w
	}
	w := request("GET", "/", "", "password", nil, nil)
	if w.Code != 200 || w.Header().Get("Referrer-Policy") != "same-origin" || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("browser origin policy or cache control wrong")
	}
	for _, path := range []string{"/provider", "/device", "/revoke"} {
		w = request("GET", path, "", "password", nil, nil)
		if w.Code != 303 || w.Header().Get("Location") != "/" {
			t.Fatalf("GET %s did not return home", path)
		}
	}
	if _, e := s.device(context.Background(), oldToken); e != nil {
		t.Fatal("safe GET unexpectedly mutated device")
	}
	form := url.Values{"csrf": {"nonce"}, "id": {"browser-device"}, "providers": {"deepseek"}, "rpm": {"12"}, "daily": {"120"}, "parallel": {"2"}}
	for _, origin := range []string{"null", "", "http://evil.example", "http://127.0.0.1:9999"} {
		w = request("POST", "/device", origin, "password", form, nil)
		if w.Code != 403 {
			t.Fatalf("bad origin %q accepted", origin)
		}
	}
	var created int
	if e := s.db.QueryRow(`SELECT COUNT(*) FROM devices WHERE id='browser-device'`).Scan(&created); e != nil || created != 0 {
		t.Fatal("bad origin created device")
	}
	w = request("POST", "/device", "http://127.0.0.1:8788", "password", form, nil)
	if w.Code != 303 || w.Header().Get("Location") != "/" || strings.Contains(w.Body.String(), "lumo_") {
		t.Fatal("valid same-origin form did not use safe redirect")
	}
	cookies := w.Result().Cookies()
	if len(cookies) != 1 || cookies[0].Name != flashCookie || !cookies[0].HttpOnly || cookies[0].SameSite != http.SameSiteStrictMode || cookies[0].MaxAge != 120 || strings.HasPrefix(cookies[0].Value, "lumo_") {
		t.Fatal("expected opaque HttpOnly one-time result pointer")
	}
	// An unauthenticated GET must not consume the pending token.
	w = request("GET", "/", "", "", nil, cookies[0])
	if w.Code != 401 {
		t.Fatal("flash without admin auth accepted")
	}
	w = request("GET", "/", "", "password", nil, cookies[0])
	if w.Code != 200 || !strings.Contains(w.Body.String(), "设备已创建") || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatal("device result missing")
	}
	body := w.Body.String()
	start := strings.Index(body, "<code>lumo_")
	if start < 0 {
		t.Fatal("one-time token absent")
	}
	token := strings.SplitN(body[start+len("<code>"):], "</code>", 2)[0]
	if !validToken(token) {
		t.Fatal("invalid delivered token")
	}
	d, e := s.device(context.Background(), token)
	if e != nil || d.id != "browser-device" {
		t.Fatal("returned token does not authenticate created device")
	}
	if strings.Contains(cookies[0].Value, token) || strings.Contains(w.Header().Get("Location"), token) {
		t.Fatal("token in cookie or URL")
	}
	deleted := w.Result().Cookies()
	if len(deleted) != 1 || deleted[0].MaxAge >= 0 {
		t.Fatal("flash cookie not cleared")
	}
	w = request("GET", "/", "", "password", nil, cookies[0])
	if strings.Contains(w.Body.String(), token) {
		t.Fatal("flash replay exposed device token")
	}
	w = request("GET", "/", "", "password", nil, nil)
	if strings.Contains(w.Body.String(), token) {
		t.Fatal("refresh exposed device token")
	}
}
