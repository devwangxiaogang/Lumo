package main

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"regexp"
	"strings"
	"time"
)

// A zero-price entry alone isn't enough: require an explicitly named free model,
// and never supply a Kilo account key on this route.
func explicitFreeID(id string) bool {
	return strings.HasSuffix(id, ":free") || id == "kilo-auto/free" ||
		id == "openrouter/free" || id == "reflection/beam-free"
}

var zeroPrice = regexp.MustCompile(`^[+-]?0+(\.0+)?([eE][+-]?[0-9]+)?$`)

func freeCatalogEntry(entry map[string]json.RawMessage) bool {
	var prices map[string]json.RawMessage
	if json.Unmarshal(entry["pricing"], &prices) != nil || prices == nil ||
		len(prices["prompt"]) == 0 || len(prices["completion"]) == 0 { return false }
	for _, raw := range prices {
		var value string
		if json.Unmarshal(raw, &value) != nil { value = string(raw) }
		if !zeroPrice.MatchString(value) { return false }
	}
	return true
}

// This allowlist forbids provider/model fallbacks, paid plugins, web-search
// options, alternate routing, and arbitrary provider extensions on the free route.
func validFreeRequest(body []byte) bool {
	var obj map[string]json.RawMessage
	if json.Unmarshal(body,&obj) != nil { return false }
	for key := range obj {
		switch key {
		case "model","messages","stream","stream_options","reasoning","max_completion_tokens","max_tokens":
		default: return false
		}
	}
	var messages []json.RawMessage
	return json.Unmarshal(obj["messages"],&messages) == nil && len(messages)>0
}

func (g *gateway) verifyFreeModel(ctx context.Context,p provider,d device,id string) (bool,error) {
	if p.base != freeProviderRoot || p.key != "" { return false,errors.New("invalid free provider") }
	ctx,cancel := context.WithTimeout(ctx,20*time.Second)
	defer cancel()
	req,err:=http.NewRequestWithContext(ctx,http.MethodGet,p.base+"/models",nil)
	if err!=nil { return false,err }
	req.Header.Set("Accept","application/json")
	resp,err := g.http.Do(req)
	if err!=nil { return false,err }
	defer resp.Body.Close()
	filtered,err := g.fetchCatalog(resp,req,p,d)
	if err!=nil { return false,err }
	items,_,err:=parseCatalog(filtered,p,d)
	if err!=nil { return false,err }
	for _, item := range items { if item.id==id { return true,nil } }
	return false,nil
}
