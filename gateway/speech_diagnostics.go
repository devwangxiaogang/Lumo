package main

import (
	"context"
	"encoding/base64"
	"encoding/binary"
	"fmt"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
)

type speechDiagnostic struct {
	capability, resource, auth, logID string
	status, providerCode              int
}

var speechLogID = regexp.MustCompile(`^[0-9]{14}[A-Fa-f0-9]{16,64}$`)

func safeSpeechCode(code int) int {
	if code < 1 || code > 99999999 {
		return 0
	}
	return code
}
func safeSpeechLogID(value string, c speechCredentials) string {
	if !speechLogID.MatchString(value) {
		return ""
	}
	for _, secret := range []string{c.APIKey, c.AppID, c.AccessToken, c.RealtimeAppID, c.RealtimeAccessToken} {
		if secret != "" && strings.Contains(value, secret) {
			return ""
		}
	}
	return value
}
func makeSpeechDiagnostic(cap string, c speechCredentials, resp *http.Response, code int) speechDiagnostic {
	d := speechDiagnostic{capability: cap, resource: c.resource(cap), auth: "legacy", providerCode: safeSpeechCode(code)}
	if c.APIKey != "" {
		d.auth = "api-key"
	}
	if resp != nil {
		if resp.StatusCode >= 100 && resp.StatusCode <= 599 {
			d.status = resp.StatusCode
		}
		if d.providerCode == 0 {
			if values := resp.Header.Values("X-Api-Status-Code"); len(values) == 1 {
				if value, e := strconv.Atoi(values[0]); e == nil {
					d.providerCode = safeSpeechCode(value)
				}
			}
		}
		if values := resp.Header.Values("X-Tt-Logid"); len(values) == 1 {
			d.logID = safeSpeechLogID(values[0], c)
		}
	}
	return d
}
func (g *gateway) speechFailure(cap string, c speechCredentials, resp *http.Response, code int) speechDiagnostic {
	d := makeSpeechDiagnostic(cap, c, resp, code)
	g.recordSpeechDiagnostic(d)
	return d
}
func (g *gateway) recordSpeechDiagnostic(d speechDiagnostic) {
	if speechCapability(d.capability) && d.resource != "" {
		// Last failure only, per fixed capability. Never persist arbitrary provider text,
		// user/device content, or response headers; only validated scalar diagnostics.
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		_, _ = g.s.db.ExecContext(ctx, `INSERT INTO speech_diagnostic(capability,at,resource,auth_mode,http_status,provider_code,log_id) VALUES(?,?,?,?,?,?,?) ON CONFLICT(capability) DO UPDATE SET at=excluded.at,resource=excluded.resource,auth_mode=excluded.auth_mode,http_status=excluded.http_status,provider_code=excluded.provider_code,log_id=excluded.log_id`, d.capability, time.Now().Unix(), d.resource, d.auth, d.status, d.providerCode, d.logID)
	}
}
func (s *store) listSpeechDiagnostics(ctx context.Context) ([][]string, error) {
	return s.queryRows(ctx, 7, `SELECT capability,datetime(at,'unixepoch'),resource,auth_mode,http_status,provider_code,log_id FROM speech_diagnostic ORDER BY capability`, []string{"CAPABILITY", "UTC", "RESOURCE", "AUTH_MODE", "HTTP_STATUS", "PROVIDER_CODE", "LOG_ID"})
}
func (d speechDiagnostic) message() string {
	msg := "speech upstream failed"
	if d.status != 0 {
		msg += fmt.Sprintf(" (HTTP %d)", d.status)
	}
	if d.providerCode != 0 {
		msg += fmt.Sprintf(" (code %d)", d.providerCode)
	}
	if d.logID != "" {
		msg += " (logid " + d.logID + ")"
	}
	return msg
}
func speechUpstreamError(w http.ResponseWriter, d speechDiagnostic) {
	if speechCapability(d.capability) {
		w.Header().Set("X-Lumo-Speech-Route", d.capability)
	}
	if d.resource != "" {
		w.Header().Set("X-Lumo-Speech-Resource", d.resource)
	}
	if d.status != 0 {
		w.Header().Set("X-Lumo-Speech-Upstream-Status", strconv.Itoa(d.status))
	}
	if d.providerCode != 0 {
		w.Header().Set("X-Api-Status-Code", strconv.Itoa(d.providerCode))
	}
	if d.logID != "" {
		w.Header().Set("X-Tt-Logid", d.logID)
	}
	switch d.status {
	case 401, 403, 429:
		respondError(w, d.status, "speech upstream rejected request")
	default:
		respondError(w, 502, "speech upstream unavailable")
	}
}
func asrFailureFrame(d speechDiagnostic) []byte {
	message := []byte(d.message())
	b := make([]byte, 12+len(message))
	b[0] = 0x11
	b[1] = 0xf0
	b[2] = 0x10
	code := d.providerCode
	if code == 0 {
		code = d.status
	}
	if code == 0 {
		code = 502
	}
	binary.BigEndian.PutUint32(b[4:8], uint32(code))
	binary.BigEndian.PutUint32(b[8:12], uint32(len(message)))
	copy(b[12:], message)
	return b
}
func speechBearer(r *http.Request) string {
	v := r.Header.Values("Authorization")
	if len(v) != 1 || !strings.HasPrefix(v[0], "Bearer ") {
		return ""
	}
	for _, name := range []string{"X-Goog-Api-Key", "X-Api-Key", "X-Api-App-Key", "X-Api-App-Id", "X-Api-Access-Key", "X-Api-Resource-Id", "X-Api-Request-Id", "X-Api-Connect-Id", "X-Api-Sequence"} {
		if len(r.Header.Values(name)) != 0 {
			return ""
		}
	}
	return strings.TrimPrefix(v[0], "Bearer ")
}
func nativeSpeechUpgrade(r *http.Request) bool {
	if len(r.Header.Values("Origin")) != 0 || len(r.Header.Values("Sec-WebSocket-Protocol")) != 0 {
		return false
	}
	keys := r.Header.Values("Sec-WebSocket-Key")
	versions := r.Header.Values("Sec-WebSocket-Version")
	if len(keys) != 1 || len(versions) != 1 || versions[0] != "13" {
		return false
	}
	raw, e := base64.StdEncoding.DecodeString(keys[0])
	return e == nil && len(raw) == 16
}
