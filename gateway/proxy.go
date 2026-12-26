package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"mime"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	maxRequest      = 8 << 20
	maxResponse     = 32 << 20
	maxCatalog      = 2 << 20
	maxCatalogPages = 5
	maxCatalogItems = 10000
	maxOutput       = 16384
)

type route struct {
	provider, operation string
	query               string
}

var providerRoutes = map[string]map[string]string{
	"deepseek": {"models": http.MethodGet, "chat/completions": http.MethodPost},
	"gemini":   {"models": http.MethodGet, "interactions": http.MethodPost},
	"doubao":   {"models": http.MethodGet, "chat/completions": http.MethodPost, "images/generations": http.MethodPost, "responses": http.MethodPost},
	"openai":   {"models": http.MethodGet, "chat/completions": http.MethodPost, "images/generations": http.MethodPost, "responses": http.MethodPost},
	"custom":   {"models": http.MethodGet, "chat/completions": http.MethodPost, "images/generations": http.MethodPost, "responses": http.MethodPost},
	"free":     {"models": http.MethodGet, "chat/completions": http.MethodPost},
}

func parseRoute(r *http.Request) (route, bool) {
	if r.URL.RawPath != "" || strings.Contains(r.URL.Path, "//") {
		return route{}, false
	}
	parts := strings.Split(strings.TrimPrefix(r.URL.Path, "/"), "/")
	if len(parts) < 4 || parts[0] != "providers" || !providerIDs[parts[1]] ||
		(parts[2] != "v1" && !(parts[1] == "gemini" && parts[2] == "v1beta")) {
		return route{}, false
	}
	p, op := parts[1], strings.Join(parts[3:], "/")
	if providerRoutes[p][op] != r.Method {
		return route{}, false
	}
	query := ""
	if r.URL.RawQuery != "" {
		q, err := url.ParseQuery(r.URL.RawQuery)
		if err != nil || p != "gemini" || op != "interactions" || len(q) != 1 || len(q["alt"]) != 1 || q.Get("alt") != "sse" {
			return route{}, false
		}
		query = "alt=sse"
	}
	return route{p, op, query}, true
}
func tokenFrom(r *http.Request) string {
	bearer, google := r.Header.Values("Authorization"), r.Header.Values("X-Goog-Api-Key")
	if len(bearer) > 1 || len(google) > 1 || (len(bearer) > 0 && len(google) > 0) {
		return ""
	}
	if len(google) == 1 {
		return google[0]
	}
	if len(bearer) == 1 && strings.HasPrefix(bearer[0], "Bearer ") {
		return strings.TrimPrefix(bearer[0], "Bearer ")
	}
	return ""
}

// Validate a single top-level object without accepting ambiguous duplicate keys.
func extractModel(body []byte) (string, error) {
	dec := json.NewDecoder(bytes.NewReader(body))
	first, e := dec.Token()
	if e != nil || first != json.Delim('{') {
		return "", errors.New("JSON object required")
	}
	var model string
	seen := map[string]bool{}
	for dec.More() {
		tok, e := dec.Token()
		if e != nil {
			return "", e
		}
		key, ok := tok.(string)
		if !ok {
			return "", errors.New("invalid JSON member")
		}
		lower := strings.ToLower(key)
		canonical := strings.ReplaceAll(lower, "_", "")
		if seen[canonical] || len(seen) >= 128 {
			return "", errors.New("duplicate JSON member")
		}
		seen[canonical] = true
		var raw json.RawMessage
		if e = dec.Decode(&raw); e != nil {
			return "", e
		}
		switch lower {
		case "model":
			if key != "model" || json.Unmarshal(raw, &model) != nil || !modelID.MatchString(model) {
				return "", errors.New("invalid model")
			}
		case "max_tokens", "max_completion_tokens", "max_output_tokens", "maxtokens", "maxcompletiontokens", "maxoutputtokens":
			if !validNumberLimit(raw, maxOutput) {
				return "", errors.New("invalid output token limit")
			}
		case "n", "num_images", "image_count", "candidate_count", "candidatecount":
			if !validNumberLimit(raw, 1) {
				return "", errors.New("single image/candidate limit")
			}
		case "sequential_image_generation":
			var mode string
			if json.Unmarshal(raw, &mode) != nil || mode != "disabled" {
				return "", errors.New("sequential image generation disabled")
			}
		case "generation_config", "generationconfig", "sequential_image_generation_options":
			if !validateGenerationConfig(raw) {
				return "", errors.New("invalid generation limits")
			}
		}
	}
	last, e := dec.Token()
	if e != nil || last != json.Delim('}') {
		return "", errors.New("invalid JSON object")
	}
	if _, e = dec.Token(); !errors.Is(e, io.EOF) || model == "" {
		return "", errors.New("model required and no trailing data allowed")
	}
	return model, nil
}
func validNumberLimit(raw []byte, max int) bool {
	var limit int
	return json.Unmarshal(raw, &limit) == nil && limit >= 1 && limit <= max
}
func validateGenerationConfig(raw []byte) bool {
	dec := json.NewDecoder(bytes.NewReader(raw))
	first, e := dec.Token()
	if e != nil || first != json.Delim('{') {
		return false
	}
	seen := map[string]bool{}
	for dec.More() {
		token, e := dec.Token()
		if e != nil {
			return false
		}
		field, ok := token.(string)
		if !ok {
			return false
		}
		field = strings.ReplaceAll(strings.ToLower(field), "_", "")
		if seen[field] || len(seen) >= 64 {
			return false
		}
		seen[field] = true
		var value json.RawMessage
		if dec.Decode(&value) != nil {
			return false
		}
		switch field {
		case "maxtokens", "maxcompletiontokens", "maxoutputtokens":
			if !validNumberLimit(value, maxOutput) {
				return false
			}
		case "n", "numimages", "imagecount", "maximages", "candidatecount":
			if !validNumberLimit(value, 1) {
				return false
			}
		}
	}
	end, e := dec.Token()
	return e == nil && end == json.Delim('}')
}
func publicIP(ip net.IP) bool {
	if !ip.IsGlobalUnicast() || ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast() || ip.IsLinkLocalMulticast() || ip.IsUnspecified() {
		return false
	}
	// Carrier-grade NAT is not flagged private by net.IP; also reject special transition ranges.
	for _, prefix := range []string{"0.0.0.0/8", "100.64.0.0/10", "192.0.0.0/24", "192.0.2.0/24", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "240.0.0.0/4", "64:ff9b::/96", "64:ff9b:1::/48", "2001::/32", "2001:db8::/32", "2002::/16"} {
		_, block, _ := net.ParseCIDR(prefix)
		if block.Contains(ip) {
			return false
		}
	}
	return true
}
func safeDial(ctx context.Context, network, addr string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return nil, err
	}
	if port != "443" {
		return nil, errors.New("upstream port denied")
	}
	ips, err := net.DefaultResolver.LookupIPAddr(ctx, host)
	if err != nil {
		return nil, err
	}
	d := net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
	for _, ip := range ips {
		if !publicIP(ip.IP) {
			return nil, errors.New("private or special upstream address denied")
		}
	}
	for _, ip := range ips {
		conn, e := d.DialContext(ctx, network, net.JoinHostPort(ip.IP.String(), port))
		if e == nil {
			return conn, nil
		}
	}
	return nil, errors.New("upstream unavailable")
}
func newHTTPClient() *http.Client {
	transport := &http.Transport{DialContext: safeDial, ForceAttemptHTTP2: true, TLSHandshakeTimeout: 10 * time.Second,
		ResponseHeaderTimeout: 90 * time.Second, IdleConnTimeout: 60 * time.Second, MaxIdleConns: 8, MaxIdleConnsPerHost: 2,
		MaxConnsPerHost: 4, MaxResponseHeaderBytes: 64 << 10}
	return &http.Client{Transport: transport, Timeout: 5 * time.Minute, CheckRedirect: func(_ *http.Request, _ []*http.Request) error { return http.ErrUseLastResponse }}
}

type gateway struct {
	accounts      *accountService
	s             *store
	http          *http.Client
	mu            sync.Mutex
	active        map[string]int
	total, slots  int
	speechActive  bool
	realtimeOwner *realtimeOwner
	realtimePing  time.Duration
	speechDial    speechDialer
}

func newGateway(s *store, c *http.Client, slots int) *gateway {
	return &gateway{accounts: newAccounts(s, nil), s: s, http: c, slots: slots, active: map[string]int{}, speechDial: defaultSpeechDial, realtimePing: 5 * time.Second}
}
func (g *gateway) acquire(d device) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.total >= g.slots || (!d.unlimitedUsage() && g.active[d.id] >= d.parallel) {
		return false
	}
	g.total++
	g.active[d.id]++
	return true
}
func (g *gateway) release(d device) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.total--
	g.active[d.id]--
	if g.active[d.id] == 0 {
		delete(g.active, d.id)
	}
}
func respondError(w http.ResponseWriter, code int, description string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(map[string]any{"error": map[string]any{"message": description, "code": code}})
}
func authError(w http.ResponseWriter, err error) {
	if errors.Is(err, errMissing) {
		respondError(w, http.StatusUnauthorized, "invalid or revoked device token")
	} else {
		respondError(w, http.StatusServiceUnavailable, "gateway store unavailable")
	}
}
func (g *gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	if r.Method == http.MethodGet && r.URL.Path == "/healthz" && r.URL.RawPath == "" && r.URL.RawQuery == "" {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"status":"ok"}`)
		return
	}
	if strings.HasPrefix(r.URL.Path, accountBase) {
		g.accounts.ServeHTTP(w, r)
		return
	}
	if strings.HasPrefix(r.URL.Path, "/providers/speech/") {
		g.serveSpeech(w, r)
		return
	}
	route, ok := parseRoute(r)
	if !ok {
		respondError(w, http.StatusNotFound, "route not supported")
		return
	}
	d, err := g.accounts.forInference(r.Context(), tokenFrom(r))
	if err != nil {
		authError(w, err)
		return
	}
	if !contains(d.providers, route.provider) {
		respondError(w, http.StatusForbidden, "provider not allowed for this device")
		return
	}
	if !g.acquire(d) {
		w.Header().Set("Retry-After", "3")
		respondError(w, http.StatusTooManyRequests, "gateway concurrency limit")
		return
	}
	defer g.release(d)
	p, err := g.s.provider(r.Context(), route.provider)
	if errors.Is(err, errMissing) {
		respondError(w, http.StatusServiceUnavailable, "provider not configured")
		return
	}
	if err != nil {
		respondError(w, http.StatusServiceUnavailable, "provider unavailable")
		return
	}
	var body []byte
	var requestedModel string
	if r.Method == http.MethodPost {
		contentType, _, e := mime.ParseMediaType(r.Header.Get("Content-Type"))
		if e != nil || contentType != "application/json" || r.Header.Get("Content-Encoding") != "" {
			respondError(w, http.StatusUnsupportedMediaType, "uncompressed application/json required")
			return
		}
		if r.ContentLength > maxRequest {
			respondError(w, http.StatusRequestEntityTooLarge, "request too large")
			return
		}
		limited := http.MaxBytesReader(w, r.Body, maxRequest)
		defer limited.Close()
		body, err = io.ReadAll(limited)
		if err != nil {
			var tooBig *http.MaxBytesError
			if errors.As(err, &tooBig) {
				respondError(w, http.StatusRequestEntityTooLarge, "request too large")
			} else {
				respondError(w, http.StatusBadRequest, "cannot read request")
			}
			return
		}
		model, e := extractModel(body)
		if e != nil {
			respondError(w, http.StatusBadRequest, "invalid JSON model request or output token limit")
			return
		}
		requestedModel = model
		if p.id == "free" && !validFreeRequest(body) {
			respondError(w, http.StatusBadRequest, "free route accepts only single-model chat parameters")
			return
		}
		if !p.allowsModel(model) || !d.allowsModel(p.id, model) {
			respondError(w, http.StatusForbidden, "model not allowed")
			return
		}
	}
	now := time.Now()
	if err = g.s.reserve(r.Context(), d, now, p.id); err != nil {
		if errors.Is(err, errQuota) {
			w.Header().Set("Retry-After", "60")
			respondError(w, http.StatusTooManyRequests, "device request quota exceeded")
		} else {
			authError(w, err)
		}
		return
	}
	var written int64
	success := false
	defer func() {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		g.s.record(ctx, d, now, written, success, p.id)
	}()
	// Verify current upstream zero pricing before inference; never trust a stale client catalog.
	if p.id == "free" && route.operation == "chat/completions" {
		ok, e := g.verifyFreeModel(r.Context(), p, d, requestedModel)
		if e != nil {
			respondError(w, http.StatusBadGateway, "free model catalog unavailable")
			return
		}
		if !ok {
			respondError(w, http.StatusForbidden, "model is not currently in the authorized free catalog")
			return
		}
	}
	target, err := url.Parse(p.base + "/" + route.operation)
	if err != nil {
		respondError(w, http.StatusServiceUnavailable, "provider unavailable")
		return
	}
	target.RawQuery = route.query
	if p.id == "gemini" && route.operation == "models" {
		target.RawQuery = url.Values{"pageSize": {"1000"}}.Encode()
	}
	ctx, cancel := context.WithTimeout(r.Context(), 5*time.Minute)
	defer cancel()
	var reader io.Reader
	if r.Method == http.MethodPost {
		reader = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, r.Method, target.String(), reader)
	if err != nil {
		respondError(w, http.StatusServiceUnavailable, "provider unavailable")
		return
	}
	// No client cookies/auth/forwarding headers or custom upstream URL may cross this boundary.
	req.Header.Set("Accept", "application/json, text/event-stream")
	if r.Method == http.MethodPost {
		req.Header.Set("Content-Type", "application/json")
	}
	if p.id == "gemini" {
		req.Header.Set("X-Goog-Api-Key", p.key)
	} else if p.id != "free" {
		req.Header.Set("Authorization", "Bearer "+p.key)
	}
	resp, err := g.http.Do(req)
	if err != nil {
		respondError(w, http.StatusBadGateway, "upstream connection failed")
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		code := resp.StatusCode
		if code >= 300 && code < 400 {
			code = http.StatusBadGateway
		}
		if code == 429 {
			if n, e := strconv.Atoi(resp.Header.Get("Retry-After")); e == nil && n > 0 && n <= 3600 {
				w.Header().Set("Retry-After", strconv.Itoa(n))
			}
		}
		// Upstream errors can echo credentials or user payloads. Do not return their raw body.
		respondError(w, code, fmt.Sprintf("upstream request failed (%d)", resp.StatusCode))
		return
	}
	if route.operation == "models" {
		filtered, e := g.fetchCatalog(resp, req, p, d)
		if e != nil {
			respondError(w, http.StatusBadGateway, "upstream catalog unavailable")
			return
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(resp.StatusCode)
		n, e := w.Write(filtered)
		written = int64(n)
		success = e == nil
		return
	}
	media, _, err := mime.ParseMediaType(resp.Header.Get("Content-Type"))
	if err != nil || (media != "application/json" && media != "text/event-stream") {
		respondError(w, http.StatusBadGateway, "unexpected upstream response type")
		return
	}
	if resp.ContentLength > maxResponse {
		respondError(w, http.StatusBadGateway, "upstream response too large")
		return
	}
	w.Header().Set("Content-Type", media)
	if media == "text/event-stream" {
		w.Header().Set("X-Accel-Buffering", "no")
	}
	w.WriteHeader(resp.StatusCode)
	controller := http.NewResponseController(w)
	// Write deadlines bound clients that stop reading while the provider is still producing output.
	if err = controller.SetWriteDeadline(time.Now().Add(20 * time.Second)); err != nil && !errors.Is(err, http.ErrNotSupported) {
		panic(http.ErrAbortHandler)
	}
	if media == "text/event-stream" {
		if err = controller.Flush(); err != nil {
			panic(http.ErrAbortHandler)
		}
	}
	_ = controller.SetWriteDeadline(time.Time{})
	buf := make([]byte, 32<<10)
	for {
		n, readErr := resp.Body.Read(buf)
		if n > 0 {
			if written+int64(n) > maxResponse {
				panic(http.ErrAbortHandler)
			}
			_ = controller.SetWriteDeadline(time.Now().Add(20 * time.Second))
			count, e := w.Write(buf[:n])
			written += int64(count)
			if e != nil || count != n {
				panic(http.ErrAbortHandler)
			}
			if media == "text/event-stream" {
				if e = controller.Flush(); e != nil {
					panic(http.ErrAbortHandler)
				}
			}
			_ = controller.SetWriteDeadline(time.Time{})
		}
		if errors.Is(readErr, io.EOF) {
			success = true
			return
		}
		if readErr != nil {
			panic(http.ErrAbortHandler)
		}
	}
}

type catalogItem struct {
	id  string
	raw json.RawMessage
}

func parseCatalog(raw []byte, p provider, d device) ([]catalogItem, string, error) {
	var obj map[string]json.RawMessage
	if json.Unmarshal(raw, &obj) != nil {
		return nil, "", errors.New("invalid catalog")
	}
	listKey, idKey := "data", "id"
	if p.id == "gemini" {
		listKey, idKey = "models", "name"
	}
	var items []json.RawMessage
	if len(obj[listKey]) == 0 || json.Unmarshal(obj[listKey], &items) != nil || items == nil || len(items) > maxCatalogItems {
		return nil, "", errors.New("invalid catalog list")
	}
	result := make([]catalogItem, 0, len(items))
	for _, item := range items {
		var entry map[string]json.RawMessage
		var id string
		if json.Unmarshal(item, &entry) != nil || json.Unmarshal(entry[idKey], &id) != nil {
			continue
		}
		if p.id == "gemini" {
			id = strings.TrimPrefix(id, "models/")
		}
		if p.allowsModel(id) && d.allowsModel(p.id, id) && (p.id != "free" || freeCatalogEntry(entry)) {
			result = append(result, catalogItem{id, item})
		}
	}
	next := ""
	if p.id == "gemini" && len(obj["nextPageToken"]) > 0 {
		if json.Unmarshal(obj["nextPageToken"], &next) != nil || len(next) > 2048 {
			return nil, "", errors.New("invalid catalog page token")
		}
	}
	return result, next, nil
}
func (g *gateway) fetchCatalog(first *http.Response, request *http.Request, p provider, d device) ([]byte, error) {
	remaining := int64(maxCatalog)
	seen := map[string]bool{}
	seenTokens := map[string]bool{}
	result := make([]json.RawMessage, 0)
	response := first
	for page := 1; page <= maxCatalogPages; page++ {
		if response.StatusCode < 200 || response.StatusCode >= 300 {
			response.Body.Close()
			return nil, errors.New("catalog page failed")
		}
		raw, e := io.ReadAll(io.LimitReader(response.Body, remaining+1))
		response.Body.Close()
		if e != nil || int64(len(raw)) > remaining {
			return nil, errors.New("catalog too large")
		}
		remaining -= int64(len(raw))
		items, next, e := parseCatalog(raw, p, d)
		if e != nil {
			return nil, e
		}
		for _, item := range items {
			if !seen[item.id] {
				seen[item.id] = true
				result = append(result, item.raw)
				if len(result) > maxCatalogItems {
					return nil, errors.New("catalog item limit")
				}
			}
		}
		if next == "" {
			payload := map[string]any{"data": result, "object": "list"}
			if p.id == "gemini" {
				payload = map[string]any{"models": result}
			}
			encoded, e := json.Marshal(payload)
			if e != nil || len(encoded) > maxCatalog {
				return nil, errors.New("catalog too large")
			}
			return encoded, nil
		}
		if seenTokens[next] || page == maxCatalogPages || remaining == 0 {
			return nil, errors.New("catalog pagination limit")
		}
		seenTokens[next] = true
		// Copy only the already-authenticated fixed upstream request. The client cannot supply pagination tokens.
		nextReq := request.Clone(request.Context())
		nextURL := *request.URL
		nextURL.RawQuery = url.Values{"pageSize": {"1000"}, "pageToken": {next}}.Encode()
		nextReq.URL = &nextURL
		response, e = g.http.Do(nextReq)
		if e != nil {
			return nil, e
		}
	}
	return nil, errors.New("catalog pagination limit")
}
func serve(s *store, listen string, slots int) error {
	host, _, err := net.SplitHostPort(listen)
	if err != nil || !net.ParseIP(host).IsLoopback() {
		return errors.New("listen must bind numeric loopback (reverse proxy terminates TLS)")
	}
	if slots < 1 || slots > 4 {
		return errors.New("parallel slots must be 1..4")
	}
	publisher, err := configuredPublisher()
	if err != nil {
		log.Print("Play unavailable: check service account configuration")
		publisher = nil
	}
	handler := newGateway(s, newHTTPClient(), slots)
	handler.accounts.play = publisher
	if err = handler.accounts.configureAccess(); err != nil {
		return err
	}
	server := &http.Server{Addr: listen, Handler: handler, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 40 * time.Second, IdleTimeout: 35 * time.Second, MaxHeaderBytes: 16 << 10,
		ErrorLog: log.New(io.Discard, "", 0)}
	log.Printf("gateway listening on %s", listen)
	return server.ListenAndServe()
}
