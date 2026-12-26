package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func speechFixture(t *testing.T)(*store,string,string){
	t.Helper();s,denied,_:=fixture(t);ctx:=context.Background()
	if e:=s.setSpeech(ctx,speechCredentials{APIKey:"fixture-speech-key",ASRResource:asrDefaultResource},[]string{"tts","asr"});e!=nil{t.Fatal(e)}
	if e:=s.setSpeech(ctx,speechCredentials{APIKey:"fixture-speech-key",AppID:"x",AccessToken:"y",ASRResource:asrDefaultResource},[]string{"tts"});e==nil{t.Fatal("ambiguous credentials")}
	tok,e:=s.newDevice(ctx,device{id:"speech-device",providers:[]string{"deepseek"},rpm:5,daily:5,parallel:1});if e!=nil{t.Fatal(e)}
	if e=s.grantSpeech(ctx,"speech-device");e!=nil{t.Fatal(e)}
	if e=s.grantSpeech(ctx,"phone");e==nil{t.Fatal("scoped grant widened")}
	return s,tok,denied
}
func TestSpeechTTSAuthorizationValidationAndSanitizedStream(t *testing.T){
	s,tok,denied:=speechFixture(t)
	var calls int
	g:=newGateway(s,&http.Client{Transport:roundTripFunc(func(r *http.Request)(*http.Response,error){
		calls++
		if r.URL.String()!=speechTTSUpstream||r.Header.Get("X-Api-Key")!="fixture-speech-key"||r.Header.Get("X-Api-Resource-Id")!=ttsResource||r.Header.Get("Authorization")!=""||r.Header.Get("Cookie")!=""{t.Fatal("incorrect speech upstream/auth isolation")}
		raw,_:=io.ReadAll(r.Body)
		if !strings.Contains(string(raw),`"uid":"lumo"`)||strings.Contains(string(raw),"caller-uid"){t.Fatal("client identifier crossed boundary")}
		return reply(200,"application/json","{\"code\":0,\"data\":\"AAEC\",\"untrusted\":\"fixture-speech-key\"}\n{\"code\":20000000,\"message\":\"ok\",\"data\":null}\n"),nil
	})},2)
	web:=func(method,path,token,body string)*httptest.ResponseRecorder{w:=httptest.NewRecorder();r:=req(method,path,token,body);r.Header.Set("Cookie","client");g.ServeHTTP(w,r);return w}
	if w:=web("GET",speechStatusPath,denied,"");w.Code!=403{t.Fatal(w.Code)}
	if w:=web("GET",speechStatusPath,tok,"");w.Code!=200||!strings.Contains(w.Body.String(),`"tts":true`){t.Fatal(w.Code,w.Body)}
	safe:=`{"user":{"uid":"caller-uid"},"req_params":{"text":"test","speaker":"zh_female_vv_uranus_bigtts","audio_params":{"format":"pcm","sample_rate":24000}}}`
	if w:=web("POST",speechTTSPath,tok,strings.Replace(safe,`"text":"test"`,`"text":"test","ssml":"unsupported"`,1));w.Code!=400||calls!=0{t.Fatal("unsafe speech input accepted")}
	w:=web("POST",speechTTSPath,tok,safe)
	if w.Code!=200||calls!=1||strings.Contains(w.Body.String(),"fixture-speech-key")||!strings.Contains(w.Body.String(),"AAEC")||!strings.Contains(w.Body.String(),"20000000"){t.Fatal(w.Code,w.Body)}
	d,_:=s.device(context.Background(),tok)
	for i:=0;i<4;i++{if e:=s.reserveSpeech(context.Background(),d,"tts",1000,time.Now());e!=nil{t.Fatal(e)}}
	if e:=s.reserveSpeech(context.Background(),d,"tts",1000,time.Now());e!=errQuota{t.Fatal("quota not enforced",e)}
	// The independent voice allowance must not reserve text provider slots or quota.
	if !g.acquire(d){t.Fatal("text slot unavailable")};g.release(d)
}

func TestSpeechASRWebSocketRelayAndBoundaries(t *testing.T){
	s,tok,denied:=speechFixture(t)
	fake:=httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
		u:=websocket.Upgrader{}
		ws,e:=u.Upgrade(w,r,nil);if e!=nil{t.Error(e);return};defer ws.Close()
		_,start,e:=ws.ReadMessage();if e!=nil{t.Error(e);return}
		kind,b,e:=unpackASR(start);if e!=nil||kind!=0x10||!strings.Contains(string(b),`"uid":"lumo"`){t.Error("bad first frame",e);return}
		_,audio,e:=ws.ReadMessage();if e!=nil{t.Error(e);return}
		kind,b,e=unpackASR(audio);if e!=nil||kind!=0x22||string(b)!="synthetic-audio"{t.Error("bad audio",e);return}
		// Provider terminal flag, no real ASR service is contacted.
		_=ws.WriteMessage(websocket.BinaryMessage,[]byte{0x11,0x92,0x10,0,0,0,0,0})
	}))
	defer fake.Close()
	g:=newGateway(s,&http.Client{},2)
	var dialCount atomic.Int32
	g.speechDial=func(ctx context.Context,url string,h http.Header)(*websocket.Conn,*http.Response,error){
		dialCount.Add(1)
		if url!=speechASRUpstream||h.Get("Authorization")!=""||h.Get("X-Api-Key")!="fixture-speech-key"||h.Get("X-Api-Resource-Id")!=asrDefaultResource{t.Error("incorrect ASR upstream headers")}
		return websocket.DefaultDialer.DialContext(ctx,"ws"+strings.TrimPrefix(fake.URL,"http"),nil)
	}
	server:=httptest.NewServer(g);defer server.Close()
	target:="ws"+strings.TrimPrefix(server.URL,"http")+speechASRPath
	h:=http.Header{"Authorization":[]string{"Bearer "+denied}}
	_,res,e:=websocket.DefaultDialer.Dial(target,h)
	if e==nil||res==nil||res.StatusCode!=403||dialCount.Load()!=0{t.Fatal("unauthorized websocket was opened")}
	res.Body.Close()
	h.Set("Authorization","Bearer "+tok)
	ws,_,e:=websocket.DefaultDialer.Dial(target,h);if e!=nil{t.Fatal(e)};defer ws.Close()
	_=ws.SetReadDeadline(time.Now().Add(3*time.Second))
	first:=`{"user":{"uid":"caller"},"audio":{"format":"wav","codec":"raw","rate":16000,"bits":16,"channel":1},"request":{"model_name":"bigmodel","enable_itn":true,"enable_punc":true,"show_utterances":false}}`
	start,e:=packASR(0x10,[]byte(first));if e!=nil{t.Fatal(e)}
	audio,e:=packASR(0x22,[]byte("synthetic-audio"));if e!=nil{t.Fatal(e)}
	if e=ws.WriteMessage(websocket.BinaryMessage,start);e!=nil{t.Fatal(e)}
	if e=ws.WriteMessage(websocket.BinaryMessage,audio);e!=nil{t.Fatal(e)}
	typ,frame,e:=ws.ReadMessage();if e!=nil||typ!=websocket.BinaryMessage||len(frame)!=8||frame[1]!=0x92{t.Fatal("missing terminal",e)}
	_,_,_=ws.ReadMessage()
	if _,e=prepareASRStart([]byte(strings.Replace(first,`"model_name":"bigmodel"`,`"model_name":"bigmodel","enable_music_fc":true`,1)));e==nil{t.Fatal("unsupported ASR option")}
	bomb,e:=packASR(0x20,[]byte(strings.Repeat("x",70<<10)));if e!=nil{t.Fatal(e)}
	if _,_,e=unpackASR(bomb);e==nil{t.Fatal("gzip expansion was unbounded")}
	// Check persistence after session shutdown (worker is joined on server exit).
	d,_:=s.device(context.Background(),tok)
	_ = d
	rows,e:=s.listSpeechUsage(context.Background());if e!=nil||len(rows)!=2{t.Fatal(rows,e)}
	// Ensure usage responses contain no credentials.
	raw,_:=json.Marshal(rows);if strings.Contains(string(raw),"fixture-speech-key"){t.Fatal("credential in usage")}
}
