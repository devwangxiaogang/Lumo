package main

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
)

const (
	speechTTSPath = "/providers/speech/v1/tts"
	speechASRPath = "/providers/speech/v1/asr"
	speechStatusPath = "/providers/speech/v1/status"
	speechTTSUpstream = speechRoot + "/api/v3/tts/unidirectional"
	speechASRUpstream = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_nostream"
	ttsResource = "seed-tts-2.0"
	asrDefaultResource = "volc.seedasr.sauc.duration"
	ttsMaxChars = 1000
	ttsDailyChars = 5000
	asrMaxSeconds = 60
	asrDailySeconds = 600
	asrPCMBytesPerSecond = 32000
	asrMaxBytes = asrMaxSeconds*asrPCMBytesPerSecond+44
	speechMaxFrame = 256<<10
	speechMaxResponse = 12<<20
)

var asrResources = map[string]bool{
	asrDefaultResource:true, "volc.seedasr.sauc.concurrent":true,
	"volc.bigasr.sauc.duration":true,"volc.bigasr.sauc.concurrent":true,
}
var ttsSpeakers = map[string]bool{
	"zh_female_vv_uranus_bigtts":true,"zh_male_m191_uranus_bigtts":true,
}
var speechLanguage = regexp.MustCompile(`^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}$`)

type speechCredentials struct {
	APIKey string `json:"api_key,omitempty"`
	AppID string `json:"app_id,omitempty"`
	AccessToken string `json:"access_token,omitempty"`
	ASRResource string `json:"asr_resource"`
}
func (c speechCredentials) String() string { return "speech credentials <redacted>" }
func (c speechCredentials) valid() bool {
	secret:=func(s string)bool{
		if len(s)<1||len(s)>1024{return false}
		for _,r:=range s{if r<=0x20||r>=0x7f{return false}}
		return true
	}
	modern:=secret(c.APIKey)&&c.AppID==""&&c.AccessToken==""
	legacy:=c.APIKey==""&&secret(c.AppID)&&secret(c.AccessToken)
	return (modern||legacy)&&asrResources[c.ASRResource]
}
func decodeSpeech(key string)(speechCredentials,error){
	var c speechCredentials
	b,e:=base64.RawURLEncoding.DecodeString(key)
	if e!=nil||len(b)>3072{return c,errors.New("invalid speech credentials")}
	defer clear(b)
	if !decodeStrict(b,&c)||!c.valid(){return speechCredentials{},errors.New("invalid speech credentials")}
	return c,nil
}
func validSpeechEncoded(key string)bool{_,e:=decodeSpeech(key);return e==nil}
func validSpeechModels(models []string)bool{
	if len(models)<1||len(models)>2{return false}
	for _,m:=range models{if m!="tts"&&m!="asr"{return false}}
	return true
}
func (s *store) setSpeech(ctx context.Context,c speechCredentials,models []string)error{
	if c.ASRResource==""{c.ASRResource=asrDefaultResource}
	if !c.valid()||!validSpeechModels(models){return errors.New("invalid speech credentials or capabilities")}
	b,e:=json.Marshal(c);if e!=nil{return e};defer clear(b)
	return s.setProvider(ctx,"speech",speechRoot,base64.RawURLEncoding.EncodeToString(b),models)
}
func (c speechCredentials) headers(cap string) http.Header{
	h:=make(http.Header)
	if c.APIKey!=""{h.Set("X-Api-Key",c.APIKey)}else{h.Set("X-Api-App-Key",c.AppID);h.Set("X-Api-Access-Key",c.AccessToken)}
	h.Set("X-Api-Request-Id",uuid.NewString())
	if cap=="tts"{h.Set("X-Api-Resource-Id",ttsResource)}else{h.Set("X-Api-Resource-Id",c.ASRResource);h.Set("X-Api-Sequence","-1")}
	return h
}

// No permissive JSON or arbitrary upstream fields are accepted for the speech route.
func decodeStrict(b []byte,out any)bool{
	d:=json.NewDecoder(bytes.NewReader(b));d.DisallowUnknownFields()
	if d.Decode(out)!=nil{return false}
	var extra any
	return errors.Is(d.Decode(&extra),io.EOF)
}
type speechTTSBody struct{
	User struct{ UID string `json:"uid"` } `json:"user"`
	Req struct{
		Text string `json:"text"`
		Speaker string `json:"speaker"`
		Audio struct{Format string `json:"format"`;SampleRate int `json:"sample_rate"`} `json:"audio_params"`
	} `json:"req_params"`
}
func prepareTTS(body []byte)([]byte,int,error){
	var b speechTTSBody
	if !decodeStrict(body,&b)||!utf8.Valid(body)||strings.TrimSpace(b.Req.Text)==""||
		b.Req.Audio.Format!="pcm"||b.Req.Audio.SampleRate!=24000||!ttsSpeakers[b.Req.Speaker]{
		return nil,0,errors.New("invalid speech request")
	}
	n:=utf8.RuneCountInString(b.Req.Text)
	if n>ttsMaxChars{return nil,0,errors.New("speech text limit")}
	b.User.UID="lumo"
	data,e:=json.Marshal(b)
	return data,n,e
}
func (g *gateway) takeSpeech()bool{
	g.mu.Lock();defer g.mu.Unlock()
	if g.speechActive{return false};g.speechActive=true;return true
}
func (g *gateway) releaseSpeech(){g.mu.Lock();g.speechActive=false;g.mu.Unlock()}
func (s *store) reserveSpeech(ctx context.Context,d device,cap string,n int,now time.Time)error{
	tx,e:=s.db.BeginTx(ctx,nil);if e!=nil{return e};defer tx.Rollback()
	var active int
	if e=tx.QueryRowContext(ctx,"SELECT COUNT(*) FROM devices WHERE id=? AND revoked=0",d.id).Scan(&active);e!=nil{return e}
	if active!=1{return errMissing}
	day:=now.Unix()/86400
	_,e=tx.ExecContext(ctx,"INSERT INTO speech_day(device,day) VALUES(?,?) ON CONFLICT(device,day) DO NOTHING",d.id,day)
	if e!=nil{return e}
	var chars,seconds,tr,ar int
	if e=tx.QueryRowContext(ctx,"SELECT tts_chars,asr_seconds,tts_requests,asr_requests FROM speech_day WHERE device=? AND day=?",d.id,day).Scan(&chars,&seconds,&tr,&ar);e!=nil{return e}
	if tr+ar>=120{return errQuota}
	switch cap{
	case "tts":
		if n<1||n>ttsMaxChars||chars+n>ttsDailyChars{return errQuota}
		_,e=tx.ExecContext(ctx,"UPDATE speech_day SET tts_chars=tts_chars+?,tts_requests=tts_requests+1 WHERE device=? AND day=?",n,d.id,day)
	case "asr":
		if n!=asrMaxSeconds||seconds+n>asrDailySeconds{return errQuota}
		_,e=tx.ExecContext(ctx,"UPDATE speech_day SET asr_seconds=asr_seconds+?,asr_requests=asr_requests+1 WHERE device=? AND day=?",n,d.id,day)
	default:return errors.New("unknown speech capability")
	}
	if e!=nil{return e}
	_,e=tx.ExecContext(ctx,"DELETE FROM speech_day WHERE day<?",day-31);if e!=nil{return e}
	return tx.Commit()
}
func(s *store) settleASR(d device,now time.Time,used int){
	if used<1{used=1};if used>asrMaxSeconds{used=asrMaxSeconds}
	ctx,cancel:=context.WithTimeout(context.Background(),2*time.Second);defer cancel()
	_,_=s.db.ExecContext(ctx,"UPDATE speech_day SET asr_seconds=MAX(0,asr_seconds-?) WHERE device=? AND day=?",asrMaxSeconds-used,d.id,now.Unix()/86400)
}
func(s *store) listSpeechUsage(ctx context.Context)([][]string,error){
	return s.queryRows(ctx,6,"SELECT device,date(day*86400,'unixepoch'),tts_requests,tts_chars,asr_requests,asr_seconds FROM speech_day ORDER BY day DESC,device",[]string{"DEVICE","UTC_DAY","TTS_REQUESTS","TTS_CHARS","ASR_REQUESTS","ASR_RESERVED_SECONDS"})
}
func speechQuotaError(w http.ResponseWriter,e error){
	if errors.Is(e,errQuota){respondError(w,429,"device speech daily allowance exceeded")}else{authError(w,e)}
}

func(g *gateway) serveSpeech(w http.ResponseWriter,r *http.Request){
	if r.URL.RawPath!=""||r.URL.RawQuery!=""||strings.Contains(r.URL.Path,"//"){respondError(w,404,"speech route not supported");return}
	var cap string
	switch{
	case r.URL.Path==speechStatusPath&&r.Method==http.MethodGet: cap="status"
	case r.URL.Path==speechTTSPath&&r.Method==http.MethodPost: cap="tts"
	case r.URL.Path==speechASRPath&&r.Method==http.MethodGet&&websocket.IsWebSocketUpgrade(r): cap="asr"
	default:respondError(w,404,"speech route not supported");return
	}
	d,e:=g.s.device(r.Context(),tokenFrom(r))
	if e!=nil{authError(w,e);return}
	if !contains(d.providers,"speech"){respondError(w,403,"speech not authorized for this device");return}
	p,e:=g.s.provider(r.Context(),"speech")
	if e!=nil||!validSpeechModels(p.models){respondError(w,503,"speech provider not configured");return}
	c,e:=decodeSpeech(p.key);if e!=nil{respondError(w,503,"speech provider unavailable");return}
	allowed:=func(cap string)bool{return p.allowsModel(cap)&&d.allowsModel("speech",cap)}
	if cap=="status"{
		w.Header().Set("Content-Type","application/json")
		_=json.NewEncoder(w).Encode(map[string]bool{"tts":allowed("tts"),"asr":allowed("asr")})
		return
	}
	if !allowed(cap){respondError(w,403,"speech capability not authorized");return}
	if !g.takeSpeech(){w.Header().Set("Retry-After","3");respondError(w,429,"voice session limit");return}
	defer g.releaseSpeech()
	if cap=="tts"{g.handleTTS(w,r,d,c);return}
	g.handleASR(w,r,d,c)
}
func(g *gateway) handleTTS(w http.ResponseWriter,r *http.Request,d device,c speechCredentials){
	ct,_,e:=mime.ParseMediaType(r.Header.Get("Content-Type"))
	if e!=nil||ct!="application/json"||r.Header.Get("Content-Encoding")!=""{respondError(w,415,"speech JSON required");return}
	body,e:=io.ReadAll(http.MaxBytesReader(w,r.Body,16<<10));if e!=nil{respondError(w,413,"speech request too large");return}
	payload,n,e:=prepareTTS(body);if e!=nil{respondError(w,400,"invalid speech text, speaker or audio format");return}
	now:=time.Now();if e=g.s.reserveSpeech(r.Context(),d,"tts",n,now);e!=nil{speechQuotaError(w,e);return}
	ctx,cancel:=context.WithTimeout(r.Context(),90*time.Second);defer cancel()
	req,e:=http.NewRequestWithContext(ctx,http.MethodPost,speechTTSUpstream,bytes.NewReader(payload));if e!=nil{respondError(w,502,"speech upstream unavailable");return}
	req.Header=c.headers("tts");req.Header.Set("Content-Type","application/json");req.Header.Set("Accept","application/json, text/event-stream")
	resp,e:=g.http.Do(req);if e!=nil{respondError(w,502,"speech upstream unavailable");return};defer resp.Body.Close()
	if resp.StatusCode<200||resp.StatusCode>=300{speechUpstreamError(w,resp.StatusCode);return}
	media,_,e:=mime.ParseMediaType(resp.Header.Get("Content-Type"))
	if e!=nil||!(media=="application/json"||media=="application/x-ndjson"||media=="text/plain"||media=="text/event-stream")||resp.ContentLength>speechMaxResponse{respondError(w,502,"unexpected speech response");return}
	// Normalize upstream chunks into bounded newline-delimited JSON, stripping
	// untrusted error messages and metadata that could echo credentials.
	w.Header().Set("Content-Type","application/x-ndjson");w.Header().Set("X-Accel-Buffering","no")
	w.WriteHeader(200)
	controller:=http.NewResponseController(w)
	if e=controller.Flush();e!=nil{return}
	scanner:=bufio.NewScanner(io.LimitReader(resp.Body,speechMaxResponse+1))
	scanner.Buffer(make([]byte,4096),1<<20)
	var total int64
	for scanner.Scan(){
		line:=strings.TrimSpace(scanner.Text())
		total+=int64(len(scanner.Bytes())+1)
		if total>speechMaxResponse{panic(http.ErrAbortHandler)}
		if line==""||strings.HasPrefix(line,"event:"){continue}
		line=strings.TrimSpace(strings.TrimPrefix(line,"data:"))
		var event struct{Code *int `json:"code"`;Data *string `json:"data"`}
		if json.Unmarshal([]byte(line),&event)!=nil||event.Code==nil{panic(http.ErrAbortHandler)}
		code:=*event.Code
		var data *string
		if code==0||code==20000000{
			data=event.Data
			if data!=nil{if _,e=base64.StdEncoding.DecodeString(*data);e!=nil{panic(http.ErrAbortHandler)}}
		}
		sanitized:=map[string]any{"code":code,"data":data}
		if code!=0&&code!=20000000{sanitized["message"]="speech upstream failed"}
		_=controller.SetWriteDeadline(time.Now().Add(15*time.Second))
		if e=json.NewEncoder(w).Encode(sanitized);e!=nil||controller.Flush()!=nil{panic(http.ErrAbortHandler)}
		_=controller.SetWriteDeadline(time.Time{})
		if code==20000000||code!=0{return}
	}
	// A stream that ends before the documented terminal success code is incomplete.
	panic(http.ErrAbortHandler)
}
func speechUpstreamError(w http.ResponseWriter,code int){
	switch code{case 401,403,429:respondError(w,code,"speech upstream rejected request");default:respondError(w,502,"speech upstream unavailable")}
}

type speechDialer func(context.Context,string,http.Header)(*websocket.Conn,*http.Response,error)
func defaultSpeechDial(ctx context.Context,target string,headers http.Header)(*websocket.Conn,*http.Response,error){
	d:=websocket.Dialer{NetDialContext:safeDial,HandshakeTimeout:10*time.Second,ReadBufferSize:4096,WriteBufferSize:4096}
	return d.DialContext(ctx,target,headers)
}
type asrStart struct{
	User struct{UID string `json:"uid"`} `json:"user"`
	Audio struct{Format string `json:"format"`;Codec string `json:"codec"`;Rate int `json:"rate"`;Bits int `json:"bits"`;Channel int `json:"channel"`;Language string `json:"language,omitempty"`} `json:"audio"`
	Request struct{ModelName string `json:"model_name"`;ITN bool `json:"enable_itn"`;Punc bool `json:"enable_punc"`;Utterances bool `json:"show_utterances"`} `json:"request"`
}
func unpackASR(frame []byte)(byte,[]byte,error){
	if len(frame)<8||len(frame)>speechMaxFrame||frame[0]!=0x11||frame[3]!=0||
		int(binary.BigEndian.Uint32(frame[4:8]))!=len(frame)-8{return 0,nil,errors.New("invalid speech frame")}
	kind:=frame[1];ser:=frame[2]
	if (kind==0x10&&ser!=0x11)||((kind==0x20||kind==0x22)&&ser!=0x01)||!(kind==0x10||kind==0x20||kind==0x22){return 0,nil,errors.New("invalid speech frame type")}
	z,e:=gzip.NewReader(bytes.NewReader(frame[8:]));if e!=nil{return 0,nil,e};defer z.Close()
	limit:=int64(64<<10);if kind==0x10{limit=4096}
	b,e:=io.ReadAll(io.LimitReader(z,limit+1));if e!=nil||int64(len(b))>limit{return 0,nil,errors.New("speech frame expansion limit")}
	return kind,b,nil
}
func packASR(kind byte,payload []byte)([]byte,error){
	var buf bytes.Buffer;z:=gzip.NewWriter(&buf)
	if _,e:=z.Write(payload);e!=nil{return nil,e};if e:=z.Close();e!=nil{return nil,e}
	frame:=make([]byte,8+buf.Len());frame[0]=0x11;frame[1]=kind;frame[2]=0x01;if kind==0x10{frame[2]=0x11}
	binary.BigEndian.PutUint32(frame[4:8],uint32(buf.Len()));copy(frame[8:],buf.Bytes());return frame,nil
}
func prepareASRStart(raw []byte)([]byte,error){
	var b asrStart
	if !decodeStrict(raw,&b)||b.Audio.Format!="wav"||b.Audio.Codec!="raw"||b.Audio.Rate!=16000||
		b.Audio.Bits!=16||b.Audio.Channel!=1||(b.Audio.Language!=""&&!speechLanguage.MatchString(b.Audio.Language))||
		b.Request.ModelName!="bigmodel"{return nil,errors.New("invalid speech start")}
	b.User.UID="lumo";b.Request.ITN=true;b.Request.Punc=true;b.Request.Utterances=false
	out,e:=json.Marshal(b);if e!=nil{return nil,e};return packASR(0x10,out)
}
func(g *gateway) handleASR(w http.ResponseWriter,r *http.Request,d device,c speechCredentials){
	// Native application only; no browser cross-origin upgrades or client supplied subprotocol.
	if r.Header.Get("Origin")!=""||r.Header.Get("Sec-WebSocket-Protocol")!=""{respondError(w,403,"invalid websocket origin or protocol");return}
	now:=time.Now();if e:=g.s.reserveSpeech(r.Context(),d,"asr",asrMaxSeconds,now);e!=nil{speechQuotaError(w,e);return}
	var audio atomic.Int64
	defer func(){g.s.settleASR(d,now,int((audio.Load()+asrPCMBytesPerSecond-1)/asrPCMBytesPerSecond))}()
	ctx,cancel:=context.WithTimeout(r.Context(),90*time.Second);defer cancel()
	up,resp,e:=g.speechDial(ctx,speechASRUpstream,c.headers("asr"))
	if e!=nil{code:=502;if resp!=nil{code=resp.StatusCode;resp.Body.Close()};speechUpstreamError(w,code);return}
	defer up.Close()
	u:=websocket.Upgrader{HandshakeTimeout:5*time.Second,ReadBufferSize:4096,WriteBufferSize:4096,CheckOrigin:func(r *http.Request)bool{return r.Header.Get("Origin")==""}}
	down,e:=u.Upgrade(w,r,nil);if e!=nil{return};defer down.Close()
	up.SetReadLimit(speechMaxFrame);down.SetReadLimit(speechMaxFrame)
	end:=now.Add(90*time.Second);_=up.SetReadDeadline(end);_=down.SetReadDeadline(end)
	done:=make(chan struct{},2);var workers sync.WaitGroup;workers.Add(2);var terminal atomic.Bool
	go func(){
		defer workers.Done();defer func(){done<-struct{}{}}()
		started,finished:=false,false
		for{
			typ,msg,e:=down.ReadMessage();if e!=nil||typ!=websocket.BinaryMessage||finished{return}
			kind,raw,e:=unpackASR(msg);if e!=nil{return}
			if !started{
				if kind!=0x10{return};msg,e=prepareASRStart(raw);if e!=nil{return};started=true
			}else{
				if kind==0x10||len(raw)==0||audio.Load()+int64(len(raw))>asrMaxBytes{return}
				audio.Add(int64(len(raw)));finished=kind==0x22
			}
			_=up.SetWriteDeadline(time.Now().Add(15*time.Second))
			if up.WriteMessage(websocket.BinaryMessage,msg)!=nil{return}
		}
	}()
	go func(){
		defer workers.Done();defer func(){done<-struct{}{}}()
		for{
			typ,msg,e:=up.ReadMessage();if e!=nil||typ!=websocket.BinaryMessage||len(msg)<4{return}
			// Do not forward vendor error frames, which may echo sensitive request metadata.
			if msg[1]>>4==0x0f{return}
			_=down.SetWriteDeadline(time.Now().Add(15*time.Second))
			if down.WriteMessage(websocket.BinaryMessage,msg)!=nil{return}
			if msg[1]&0x02!=0{terminal.Store(true);return}
		}
	}()
	select{case <-ctx.Done():case <-done:}
	code:=websocket.ClosePolicyViolation;if terminal.Load(){code=websocket.CloseNormalClosure}
	_=down.WriteControl(websocket.CloseMessage,websocket.FormatCloseMessage(code,"speech session ended"),time.Now().Add(time.Second))
	_=down.Close();_=up.Close();workers.Wait()
}
