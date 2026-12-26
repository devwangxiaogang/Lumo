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
	"time"
)

const adminPage = `<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Lumo 私有网关管理</title>
<style>body{font:16px system-ui;margin:24px auto;max-width:1000px;padding:0 16px}label{display:block;margin:.5em 0}input:not([type=submit]),select{width:min(95%,45em);padding:.4em}td,th{border:1px solid #ddd;padding:.4em;overflow-wrap:anywhere}table{border-collapse:collapse;width:100%}section{margin:30px 0}code{overflow-wrap:anywhere}</style>
<h1>Lumo 私有网关管理</h1><p>临时私有管理会话。真实 API 密钥不显示，仅通过 SSH 隧道访问。</p>
{{if .Message}}<p role="status">{{.Message}}</p>{{end}}
{{if .Token}}<p>请立即复制设备令牌。仅显示一次，不会明文保存： <code>{{.Token}}</code></p>{{end}}
{{define "table"}}<table>{{range $i,$row:=.}}<tr>{{range $row}}{{if eq $i 0}}<th>{{.}}</th>{{else}}<td>{{.}}</td>{{end}}{{end}}</tr>{{end}}</table>{{end}}
<section><h2>供应商与密钥</h2>{{template "table" .Providers}}
<form method="post" action="/provider"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label>供应商<select name="id"><option>deepseek</option><option>gemini</option><option>doubao</option><option>custom</option></select></label>
<label>HTTPS API 根地址<input name="base" required placeholder="https://api.deepseek.com/v1"></label>
<label>允许的模型（英文逗号分隔）<input name="models" required></label>
<label>新 API 密钥（不回显）<input name="key" type="password" autocomplete="new-password" required></label><button>保存或轮换密钥</button></form></section>
<section><h2>设备与令牌</h2>{{template "table" .Devices}}
<form method="post" action="/device"><input type="hidden" name="csrf" value="{{.CSRF}}">
<label>唯一设备名称<input name="id" required></label>
<label>允许的供应商<input name="providers" placeholder="deepseek,gemini" required></label>
<label>可选模型权限（供应商:模型）<input name="models" placeholder="deepseek:deepseek-chat,gemini:gemini-example"></label>
<label>每分钟请求<input name="rpm" type="number" min="1" max="120" value="12" required></label>
<label>每天请求<input name="daily" type="number" min="1" max="10000" value="120" required></label>
<label>并发请求<input name="parallel" type="number" min="1" max="4" value="2" required></label><button>生成设备令牌</button></form>
<form method="post" action="/revoke"><input type="hidden" name="csrf" value="{{.CSRF}}"><label>要撤销的设备名称<input name="id" required></label><button>撤销设备的新请求权限</button></form></section>
<section><h2>最近使用统计（UTC）</h2><p>统计请求和响应字节数，而非金额。包含失败的上游请求。</p>{{template "table" .Usage}}</section></html>`

var adminTemplate = template.Must(template.New("admin").Parse(adminPage))

type adminData struct {
	CSRF, Message, Token      string
	Providers, Devices, Usage [][]string
}
type adminHandler struct {
	s                *store
	host, pass, csrf string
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
	w.Header().Set("Referrer-Policy", "no-referrer")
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
		if r.Header.Get("Origin") != "http://"+a.host || (r.URL.Path != "/provider" && r.URL.Path != "/device" && r.URL.Path != "/revoke") {
			http.Error(w, "Invalid origin or route", http.StatusForbidden)
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 16<<10)
		if r.ParseForm() != nil || !secureEqual(r.PostForm.Get("csrf"), a.csrf) {
			http.Error(w, "Invalid form", http.StatusForbidden)
			return
		}
		var err error
		switch r.URL.Path {
		case "/provider":
			var models []string
			models, err = parseCSV(r.PostForm.Get("models"), modelID.MatchString)
			if err == nil {
				err = a.s.setProvider(ctx, r.PostForm.Get("id"), r.PostForm.Get("base"), r.PostForm.Get("key"), models)
			}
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
		case "/revoke":
			err = a.s.revoke(ctx, r.PostForm.Get("id"))
		}
		if err != nil {
			data.Message = "未保存，请检查输入和已存在的设备名。"
			status = http.StatusBadRequest
		} else {
			data.Message = "已保存。"
		}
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
	data.Devices, err = a.s.listDevices(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
	}
	data.Usage, err = a.s.listUsage(ctx)
	if err != nil {
		http.Error(w, "Store unavailable", http.StatusServiceUnavailable)
		return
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
