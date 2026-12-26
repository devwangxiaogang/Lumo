package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestManagedFreeIsolationAndFreshPricing(t *testing.T) {
	s, scoped, _ := fixture(t)
	ctx := context.Background()
	if err := s.setProvider(ctx,"free","","",nil); err != nil { t.Fatal(err) }
	if err := s.setProvider(ctx,"free","https://paid.example/v1","",nil); err == nil { t.Fatal("arbitrary free root allowed") }
	if err := s.setProvider(ctx,"free","","paid-secret",nil); err == nil { t.Fatal("free account key accepted") }
	if err := s.grantFree(ctx,"phone"); err == nil { t.Fatal("scoped device privilege expanded") }
	token,err:=s.newDevice(ctx, device{id:"free-phone",providers:[]string{"deepseek"},rpm:20,daily:20,parallel:1})
	if err!=nil {t.Fatal(err)}
	if err=s.grantFree(ctx,"free-phone");err!=nil {t.Fatal(err)}
	if err=s.grantFree(ctx,"free-phone");err!=nil {t.Fatal(err)}
	d,err:=s.device(ctx,token)
	if err!=nil || d.rpm!=20 || d.daily!=20 || d.parallel!=1 || len(d.providers)!=2 || !contains(d.providers,"free") || !contains(d.providers,"deepseek") { t.Fatal("unexpected grant") }
	var catalogCalls, chatCalls int
	price:="0"
	g:=newGateway(s,&http.Client{Transport:roundTripFunc(func(r *http.Request)(*http.Response,error){
		if r.URL.Host!="ai-gateway.kilo.ai" || r.Header.Get("Authorization")!="" || r.Header.Get("X-Goog-Api-Key")!="" || r.Header.Get("Cookie")!="" {t.Fatal("free forwarded a credential or wrong root")}
		switch r.URL.Path {
		case "/api/v1/models":
			catalogCalls++
			return reply(200,"application/json",`{"data":[{"id":"fixture/good:free","pricing":{"prompt":"0","completion":"`+price+`"}},{"id":"fixture/paid:free","pricing":{"prompt":"0.3","completion":"0"}},{"id":"fixture/no-price:free"},{"id":"fixture/paid","pricing":{"prompt":"0","completion":"0"}},{"id":"fixture/plugin:free","pricing":{"prompt":"0","completion":"0","web_search":"0.1"}}]}`),nil
		case "/api/v1/chat/completions":
			chatCalls++
			return reply(200,"application/json",`{"ok":true}`),nil
		default: t.Fatalf("unexpected route %s",r.URL);return nil,nil
		}
	})},2)
	web:=func(method,path,tok,body string)*httptest.ResponseRecorder{
		w:=httptest.NewRecorder();g.ServeHTTP(w,req(method,path,tok,body));return w
	}
	if w:=web("GET","/providers/free/v1/models",scoped,"");w.Code!=403 {t.Fatalf("scoped: %d",w.Code)}
	w:=web("GET","/providers/free/v1/models",token,"")
	if w.Code!=200 || !strings.Contains(w.Body.String(),"fixture/good:free") || strings.Contains(w.Body.String(),"fixture/paid") || strings.Contains(w.Body.String(),"no-price") || strings.Contains(w.Body.String(),"plugin") {t.Fatalf("bad catalog: %d %s",w.Code,w.Body)}
	body:=`{"model":"fixture/good:free","messages":[{"role":"user","content":"synthetic"}],"stream":true}`
	if w=web("POST","/providers/free/v1/chat/completions",token,body);w.Code!=200 || chatCalls!=1 || catalogCalls!=2 {t.Fatalf("allowed free chat %d (%d/%d)",w.Code,chatCalls,catalogCalls)}
	price="1"
	if w=web("POST","/providers/free/v1/chat/completions",token,body);w.Code!=403 || chatCalls!=1 || catalogCalls!=3 {t.Fatalf("stale free price accepted: %d",w.Code)}
	for _, b:=range []string{
		`{"model":"fixture/paid","messages":[{"role":"user","content":"synthetic"}]}`,
		`{"model":"fixture/good:free","models":["fixture/paid"],"messages":[{"role":"user","content":"synthetic"}]}`,
		`{"model":"fixture/good:free","plugins":[{"id":"web"}],"messages":[{"role":"user","content":"synthetic"}]}`,
	} {
		w=web("POST","/providers/free/v1/chat/completions",token,b)
		if w.Code!=400 && w.Code!=403 {t.Fatalf("unsafe free request accepted %d",w.Code)}
	}
	if chatCalls!=1 || catalogCalls!=3 {t.Fatal("rejected request contacted upstream")}
	rows,err:=s.listProviderUsage(ctx)
	if err!=nil || len(rows)!=2 || rows[1][0]!="free-phone" || rows[1][1]!="free" || rows[1][3]!="3" || rows[1][4]!="2" {t.Fatalf("free accounting mismatch: %v %v",rows,err)}
}
