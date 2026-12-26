package main

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"html/template"
	"io"
	"net"
	"net/http"
	"strconv"
	"sync"
	"time"
)

const adminPage = `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Lumo 私有网关管理</title>
<style>body{font:16px system-ui;margin:24px auto;max-width:1000px;padding:0 16px}label{display:block;margin:.5em 0}input:not([type=submit]),select{width:min(95%,45em);padding:.4em}td,th{border:1px solid #ddd;padding:.4em;overflow-wrap:anywhere}table{border-collapse:collapse;width:100%}section{margin:30px 0}details{border:1px solid #ddd;border-radius:6px;margin:.7em 0;padding:.8em}summary{cursor:pointer;font-weight:600}small{display:block;color:#555;margin:.3em 0}code{overflow-wrap:anywhere}</style>
<h1>Lumo 私有网关管理</h1><p><a href="/">返回管理首页</a></p><p>临时私有管理会话。真实 API 密钥不显示，仅通过 SSH 隧道访问。</p>
{{if .Message}}<p role="status">{{.Message}}</p>{{end}}
{{if .Token}}<p>请立即复制设备令牌。刷新页面后不再显示，不会明文保存： <code>{{.Token}}</code></p>{{end}}
{{define "table"}}<table>{{range $i,$row:=.}}<tr>{{range $row}}{{if eq $i 0}}<th>{{.}}</th>{{else}}<td>{{.}}</td>{{end}}{{end}}</tr>{{end}}</table>{{end}}
<section><h2>供应商与密钥</h2>{{template "table" .Providers}}
<p>选择供应商即可使用默认官方 API 根地址及全部模型。已配置项自动显示现有设置，不会因轮换密钥而扩大权限。全部模型可能增加费用，请配置上游账单限制。</p>
<datalist id="custom-roots"><option value="https://api.openai.com/v1"><option value="https://openrouter.ai/api/v1"></datalist>
{{range .ProviderForms}}
<details name="provider-forms"><summary>{{.Label}} · {{if .Configured}}已配置{{else}}未配置{{end}}</summary>
<form method="post" action="/provider"><input type="hidden" name="csrf" value="{{$.CSRF}}"><input type="hidden" name="id" value="{{.ID}}">
<label>HTTPS API 根地址<input name="base" value="{{.Base}}" type="url" {{if eq .ID "free"}}readonly{{else if eq .ID "custom"}}list="custom-roots" {{if not .Configured}}required{{end}} placeholder="https://api.openai.com/v1"{{else}}placeholder="{{.Official}}"{{end}}></label>
{{if .Configured}}<small>留空时保留现有地址；如需改用官方地址，请明确填写。</small>{{else if eq .ID "custom"}}<small>自定义兼容接口请选择建议地址或填写可信 HTTPS 根地址。</small>{{else}}<small>已填官方地址，可按需修改。</small>{{end}}
<label>允许的模型（* 表示全部，指定模型用英文逗号分隔）<input name="models" value="{{.Models}}"></label>
<small>新供应商默认全部模型；已配置项留空保留原限制，明确填写 * 才改为全部。设备自己的模型限制仍有效。</small>
{{if eq .ID "free"}}<small>匿名免费线路不接受任何 API 密钥或付费回退；* 只包含目录中明确免费且全部价格为零的模型。免费配额由 VPS IP 共享，部分试用模型可能记录内容。</small><button>保存免费模型策略</button>{{else}}<label>新 API 密钥（不回显）<input name="key" type="password" autocomplete="new-password" required></label><button>保存或轮换密钥</button>{{end}}</form></details>
{{end}}</section>
<section><h2>豆包语音（独立凭证）</h2><p>{{if .SpeechConfigured}}已配置（{{.SpeechAuthMode}}），密钥不回显。{{else}}未配置。{{end}} 支持 TTS、ASR、AST 同传与 Seeduplex 实时语音，固定火山引擎官方语音端点，不使用方舟文字密钥。先在语音控制台开通对应能力。</p>
<form method="post" action="/speech"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label>新版语音 API Key<input name="api_key" type="password" autocomplete="new-password"></label>
<small>或者填写旧版 App ID 与 Access Token；二选一，不同时提供。首次配置或轮换时填写，已保存凭证可以留空，只修改能力权限。</small>
<label>旧版 App ID<input name="app_id"></label><label>旧版 Access Token<input name="access_token" type="password" autocomplete="new-password"></label>
<small>已有主凭证留空保留，明确勾选新能力才启用。新版 API Key 可用于四项能力（仍需厂商开通）；旧版实时语音需显式配置独立的 App ID / Access Token，不会自动复用旧版语音凭证。</small>
<label>旧版实时语音 App ID<input name="realtime_app_id" autocomplete="off"></label><label>旧版实时语音 Access Token<input name="realtime_access_token" type="password" autocomplete="new-password"></label>
<label>ASR 资源 ID<select name="asr_resource"><option value="volc.seedasr.sauc.duration" {{if eq .SpeechResource "volc.seedasr.sauc.duration"}}selected{{end}}>2.0 按时长</option><option value="volc.seedasr.sauc.concurrent" {{if eq .SpeechResource "volc.seedasr.sauc.concurrent"}}selected{{end}}>2.0 并发版</option><option value="volc.bigasr.sauc.duration" {{if eq .SpeechResource "volc.bigasr.sauc.duration"}}selected{{end}}>1.0 按时长</option><option value="volc.bigasr.sauc.concurrent" {{if eq .SpeechResource "volc.bigasr.sauc.concurrent"}}selected{{end}}>1.0 并发版</option></select></label>
<label><input type="checkbox" name="capability" value="tts" {{if .SpeechTTS}}checked{{end}}>TTS 朗读</label><label><input type="checkbox" name="capability" value="asr" {{if .SpeechASR}}checked{{end}}>ASR 语音输入</label><label><input type="checkbox" name="capability" value="ast" {{if .SpeechAST}}checked{{end}}>AST 同声传译</label><label><input type="checkbox" name="capability" value="realtime" {{if .SpeechRealtime}}checked{{end}}>Seeduplex 实时语音对话</label><button>保存语音凭证及权限</button></form>
<small>每设备每天最多 5000 朗读字符、600 秒 ASR、120 次语音请求；全局 1 路语音会话，与文字并发分开。实际费用遵循豆包计费。</small>
<form method="post" action="/grant-speech"><input type="hidden" name="csrf" value="{{.CSRF}}"><label>给无模型细分限制的已有设备授权语音（令牌不变）<input name="id" required></label><button>授权语音</button></form>
<small>同传及实时语音共享每设备每天最多 1200 秒在线时间，单次最多 300 秒，全局四类语音共用 1 路会话。</small>
{{template "table" .SpeechUsage}}
<h3>最近一次上游故障（安全诊断）</h3><p>仅展示固定能力、资源、鉴权类型、HTTP 状态、数字错误码及符合格式的上游 Log ID；不记录密钥、原文、音频或响应正文。</p>{{template "table" .SpeechDiagnostics}}</section>
<section><h2>设备与令牌</h2>{{template "table" .Devices}}
<form method="post" action="/device"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label>唯一设备名称<input name="id" required></label>
<label>允许的供应商<input name="providers" placeholder="deepseek,gemini,openai,free,speech" required></label>
<label>可选模型权限（供应商:模型）<input name="models" placeholder="deepseek:deepseek-chat,gemini:gemini-example"></label>
<label>每分钟请求<input name="rpm" type="number" min="1" max="120" value="12" required></label>
<label>每天请求<input name="daily" type="number" min="1" max="10000" value="120" required></label>
<label>并发请求<input name="parallel" type="number" min="1" max="4" value="2" required></label><button>生成设备令牌</button></form>
<form method="post" action="/grant-free"><input type="hidden" name="csrf" value="{{.CSRF}}"><label>为已有无模型细分限制的设备授权免费线路（令牌不变）<input name="id" required></label><button>添加免费线路权限</button></form>
<form method="post" action="/revoke"><input type="hidden" name="csrf" value="{{.CSRF}}"><label>要撤销的设备名称<input name="id" required></label><button>撤销设备的新请求权限</button></form></section>
<section><h2>最近使用统计（UTC）</h2><p>统计请求和响应字节数，而非金额。包含失败的上游请求。</p>{{template "table" .Usage}}<h3>按供应商用量（升级后新请求）</h3>{{template "table" .ProviderUsage}}</section></html>`

var adminTemplate = template.Must(template.New("admin").Parse(adminPage))

type adminData struct {
	CSRF, Message, Token                            string
	Providers, Devices, Usage, ProviderUsage        [][]string
	SpeechUsage, SpeechDiagnostics                  [][]string
	SpeechConfigured                                bool
	SpeechAuthMode                                  string
	SpeechResource                                  string
	SpeechTTS, SpeechASR, SpeechAST, SpeechRealtime bool
	ProviderForms                                   []providerForm
}
type providerForm struct {
	ID, Label, Base, Official, Models string
	Configured                        bool
}

func providerForms(rows [][]string) []providerForm {
	forms := []providerForm{
		{ID: "deepseek", Label: "DeepSeek"},
		{ID: "gemini", Label: "Google Gemini"},
		{ID: "doubao", Label: "豆包（火山引擎方舟）"},
		{ID: "openai", Label: "OpenAI 官方"},
		{ID: "free", Label: "免费模型 · Kilo（匿名、仅免费）"},
		{ID: "custom", Label: "自定义（OpenRouter 等兼容接口）"},
	}
	for i := range forms {
		f := &forms[i]
		f.Official = officialProviderRoots[f.ID]
		f.Base = f.Official
		f.Models = allProviderModels
		for _, row := range rows {
			if len(row) == 3 && row[0] == f.ID {
				f.Base, f.Models, f.Configured = row[1], row[2], true
				break
			}
		}
	}
	return forms
}

type adminHandler struct {
	s                *store
	host, pass, csrf string
	flashMu          sync.Mutex
	flashes          map[string]adminFlash
}

const flashCookie = "lumo_admin_result"
const flashTTL = 2 * time.Minute

type adminFlash struct {
	message, token string
	expires        time.Time
}

func (a *adminHandler) saveFlash(w http.ResponseWriter, id, message, token string) {
	a.flashMu.Lock()
	now := time.Now()
	if a.flashes == nil {
		a.flashes = make(map[string]adminFlash)
	}
	for key, value := range a.flashes {
		if !now.Before(value.expires) {
			delete(a.flashes, key)
		}
	}
	// Bound the temporary flash store, even if a local client never follows redirects.
	if len(a.flashes) >= 32 {
		var oldestKey string
		var oldest time.Time
		for key, value := range a.flashes {
			if oldestKey == "" || value.expires.Before(oldest) {
				oldestKey = key
				oldest = value.expires
			}
		}
		delete(a.flashes, oldestKey)
	}
	a.flashes[id] = adminFlash{message: message, token: token, expires: now.Add(flashTTL)}
	a.flashMu.Unlock()
	time.AfterFunc(flashTTL, func() {
		a.flashMu.Lock()
		defer a.flashMu.Unlock()
		if value, ok := a.flashes[id]; ok && !time.Now().Before(value.expires) {
			delete(a.flashes, id)
		}
	})
	// The cookie is only an opaque random result pointer, never an API/device credential.
	// Admin is served on HTTP loopback inside SSH, so Secure cookies are not required
	// for this pointer; Basic authentication, exact Host and one-time consumption remain mandatory.
	http.SetCookie(w, &http.Cookie{Name: flashCookie, Value: id, Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: int(flashTTL.Seconds())})
}
func (a *adminHandler) takeFlash(w http.ResponseWriter, r *http.Request) adminFlash {
	cookie, e := r.Cookie(flashCookie)
	if e != nil {
		return adminFlash{}
	}
	http.SetCookie(w, &http.Cookie{Name: flashCookie, Value: "", Path: "/", HttpOnly: true, SameSite: http.SameSiteStrictMode, MaxAge: -1})
	if len(cookie.Value) != 32 {
		return adminFlash{}
	}
	a.flashMu.Lock()
	defer a.flashMu.Unlock()
	value, ok := a.flashes[cookie.Value]
	delete(a.flashes, cookie.Value)
	if !ok || !time.Now().Before(value.expires) {
		return adminFlash{}
	}
	return value
}
func adminMutationPath(path string) bool {
	return path == "/provider" || path == "/device" || path == "/revoke" || path == "/grant-free" || path == "/speech" || path == "/grant-speech"
}

func randomString(n int) (string, error) {
	raw := make([]byte, n)
	if _, e := rand.Read(raw); e != nil {
		return "", e
	}
	return base64.RawURLEncoding.EncodeToString(raw), nil
}
func secureEqual(a, b string) bool { return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1 }
func (a *adminHandler) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Pragma", "no-cache")
	// Chromium applies Referrer-Policy to the Origin header on form POSTs as well.
	// no-referrer produces Origin: null even for same-origin forms, so keep same-origin
	// metadata while suppressing all cross-origin referrers. Do not weaken Origin checks.
	w.Header().Set("Referrer-Policy", "same-origin")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("X-Frame-Options", "DENY")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
	if r.Host != a.host || r.URL.RawQuery != "" || r.URL.RawPath != "" {
		http.Error(w, "Not found", http.StatusNotFound)
		return
	}
	user, pass, ok := r.BasicAuth()
	if !ok || !secureEqual(user, "admin") || !secureEqual(pass, a.pass) {
		w.Header().Set("WWW-Authenticate", `Basic realm="Lumo gateway admin", charset="UTF-8"`)
		http.Error(w, "SSH-tunneled admin authentication required", http.StatusUnauthorized)
		return
	}
	data := adminData{CSRF: a.csrf}
	status := http.StatusOK
	ctx := r.Context()
	if r.Method == http.MethodPost {
		origins := r.Header.Values("Origin")
		if len(origins) != 1 || origins[0] != "http://"+a.host || !adminMutationPath(r.URL.Path) {
			http.Error(w, "Invalid origin or route", http.StatusForbidden)
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 16<<10)
		if r.ParseForm() != nil || len(r.PostForm["csrf"]) != 1 || !secureEqual(r.PostForm.Get("csrf"), a.csrf) {
			http.Error(w, "Invalid form", http.StatusForbidden)
			return
		}
		// Generate the opaque redirect handle before any mutation, so entropy failure
		// cannot create a device whose token has no delivery path.
		flashID, err := randomString(24)
		if err != nil {
			http.Error(w, "Result unavailable", http.StatusServiceUnavailable)
			return
		}
		switch r.URL.Path {
		case "/provider":
			var models []string
			models, err = parseProviderModels(r.PostForm.Get("models"))
			if err == nil {
				err = a.s.setProvider(ctx, r.PostForm.Get("id"), r.PostForm.Get("base"), r.PostForm.Get("key"), models)
			}
		case "/speech":
			cfg := speechCredentials{APIKey: r.PostForm.Get("api_key"), AppID: r.PostForm.Get("app_id"), AccessToken: r.PostForm.Get("access_token"), ASRResource: r.PostForm.Get("asr_resource"), RealtimeAppID: r.PostForm.Get("realtime_app_id"), RealtimeAccessToken: r.PostForm.Get("realtime_access_token")}
			models := r.PostForm["capability"]
			if models == nil {
				models = []string{}
			}
			err = a.s.setSpeech(ctx, cfg, models)
		case "/grant-speech":
			err = a.s.grantSpeech(ctx, r.PostForm.Get("id"))
		case "/device":
			rpm, e1 := strconv.Atoi(r.PostForm.Get("rpm"))
			daily, e2 := strconv.Atoi(r.PostForm.Get("daily"))
			parallel, e3 := strconv.Atoi(r.PostForm.Get("parallel"))
			if e1 != nil || e2 != nil || e3 != nil {
				err = errors.New("invalid quotas")
			} else {
				var d device
				d, err = deviceFrom(r.PostForm.Get("id"), r.PostForm.Get("providers"), r.PostForm.Get("models"), rpm, daily, parallel)
				if err == nil {
					data.Token, err = a.s.newDevice(ctx, d)
				}
			}
		case "/grant-free":
			err = a.s.grantFree(ctx, r.PostForm.Get("id"))
		case "/revoke":
			err = a.s.revoke(ctx, r.PostForm.Get("id"))
		}
		if err != nil {
			data.Message = "未保存，请检查输入和已存在的设备名。"
			status = http.StatusBadRequest
		} else {
			message := "已保存。"
			if data.Token != "" {
				message = "设备已创建，请立即复制令牌。"
			}
			a.saveFlash(w, flashID, message, data.Token)
			http.Redirect(w, r, "/", http.StatusSeeOther)
			return
		}
	} else if r.Method == http.MethodGet && adminMutationPath(r.URL.Path) {
		// Browser refresh/back navigation can revisit a submitted form URL. GET never mutates.
		http.Redirect(w, r, "/", http.StatusSeeOther)
		return
	} else if r.Method != http.MethodGet || r.URL.Path != "/" {
		http.Error(w, "Not found", http.StatusNotFound)
		return
	}
	var err error
	data.Providers, err = a.s.listProviders(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	data.ProviderForms = providerForms(data.Providers)
	data.SpeechResource = asrDefaultResource
	data.SpeechTTS = true
	data.SpeechASR = true
	if p, e := a.s.provider(ctx, "speech"); e == nil {
		if cfg, e := decodeSpeech(p.key); e == nil {
			data.SpeechConfigured = true
			if cfg.APIKey != "" {
				data.SpeechAuthMode = "新版 API Key"
			} else {
				data.SpeechAuthMode = "旧版 App ID / Access Token"
			}
			data.SpeechResource = cfg.ASRResource
			data.SpeechTTS = p.allowsModel("tts")
			data.SpeechASR = p.allowsModel("asr")
			data.SpeechAST = p.allowsModel("ast") && cfg.supports("ast")
			data.SpeechRealtime = p.allowsModel("realtime") && cfg.supports("realtime")
		}
	}
	data.SpeechUsage, err = a.s.listSpeechUsage(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	data.SpeechDiagnostics, err = a.s.listSpeechDiagnostics(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	data.Devices, err = a.s.listDevices(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	data.ProviderUsage, err = a.s.listProviderUsage(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	data.Usage, err = a.s.listUsage(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	if r.Method == http.MethodGet {
		result := a.takeFlash(w, r)
		data.Message, data.Token = result.message, result.token
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(status)
	_ = adminTemplate.Execute(w, data)
}
func serveAdmin(s *store, listen string, output io.Writer) error {
	host, port, err := net.SplitHostPort(listen)
	if err != nil || host != "127.0.0.1" || port == "" {
		return errors.New("admin must listen on 127.0.0.1 with explicit port")
	}
	if p, e := strconv.Atoi(port); e != nil || p < 1024 || p > 65535 {
		return errors.New("invalid private admin port")
	}
	pass, err := randomString(24)
	if err != nil {
		return err
	}
	csrf, err := randomString(24)
	if err != nil {
		return err
	}
	listener, err := net.Listen("tcp", listen)
	if err != nil {
		return err
	}
	defer listener.Close()
	fmt.Fprintf(output, "Temporary admin: http://%s (SSH tunnel only)\nUsername: admin\nSession password: %s\nStop this process when done.\n", listen, pass)
	srv := http.Server{Handler: &adminHandler{s: s, host: listen, pass: pass, csrf: csrf}, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second, WriteTimeout: 15 * time.Second, IdleTimeout: 20 * time.Second, MaxHeaderBytes: 8 << 10}
	return srv.Serve(listener)
}
