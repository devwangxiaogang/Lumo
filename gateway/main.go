package main

import (
	"bufio"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"strings"
	"syscall"
)

const usage = `lumo-gateway COMMAND [flags]
  init                            create master key and SQLite database (first run only)
  serve --listen 127.0.0.1:8787   API server (loopback only)
  provider-set --id ID [--base HTTPS_ROOT] [--models "*" or CSV]   read upstream key FROM STDIN
                                  new known provider: official HTTPS root and all models; existing: omitted fields preserved
  provider-list                   show provider roots/model allowlists (no keys)
  device-create --id ID --providers CSV [--models provider:model,...] [--rpm 12 --daily 120 --parallel 2]
  device-list                     show devices and quotas (no credentials)
  device-revoke --id ID           revoke device token for new requests
  device-grant-free --id ID       add free route to an unscoped active device, without token rotation
  provider-usage                  list UTC daily requests by provider
  speech-set [--capabilities tts,asr,ast,realtime|none]    read speech credentials JSON FROM STDIN (no keys in arguments)
  device-grant-speech --id ID       grant speech to an active unscoped device, token unchanged
  speech-usage                     report daily speech and live-session allowances
  speech-diagnostics               latest safe failure metadata per speech route
  usage                           list UTC daily request counts, successful responses and response bytes
  admin --listen 127.0.0.1:8788   optional temporary SSH-tunneled private management page
Environment: LUMO_GATEWAY_DATA_DIR defaults to /var/lib/lumo-gateway
`

func main() {
	syscall.Umask(0077)
	if err := run(os.Args[1:], os.Stdin, os.Stdout, os.Stderr); err != nil {
		// No request payload, upstream credential or device credential may be logged.
		fmt.Fprintln(os.Stderr, "Gateway:", err)
		os.Exit(1)
	}
}
func run(args []string, in io.Reader, out, errOut io.Writer) error {
	if len(args) == 0 || args[0] == "--help" || args[0] == "-h" {
		_, _ = io.WriteString(out, usage)
		return nil
	}
	dir := os.Getenv("LUMO_GATEWAY_DATA_DIR")
	if dir == "" {
		dir = "/var/lib/lumo-gateway"
	}
	ctx := context.Background()
	command := args[0]
	fs := flag.NewFlagSet(command, flag.ContinueOnError)
	fs.SetOutput(errOut)
	switch command {
	case "init":
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		if err := createMaster(dir); err != nil {
			return err
		}
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		s.db.Close()
		fmt.Fprintln(out, "initialized private gateway data directory")
		return nil
	case "serve":
		listen := fs.String("listen", "127.0.0.1:8787", "loopback listen address")
		parallel := fs.Int("parallel", 2, "maximum concurrent upstream requests")
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		defer s.db.Close()
		return serve(s, *listen, *parallel)
	case "speech-set":
		caps := fs.String("capabilities", "", "choose tts,asr,ast,realtime or none; omission preserves current policy")
		if e := fs.Parse(args[1:]); e != nil {
			return e
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		var models []string
		var e error
		if *caps == "none" {
			models = []string{"disabled"}
		} else if *caps != "" {
			models, e = parseCSV(*caps, speechCapability)
			if e != nil {
				return e
			}
		}
		raw, e := io.ReadAll(io.LimitReader(in, 4001))
		if e != nil || len(raw) > 4000 {
			return errors.New("invalid speech credential payload")
		}
		defer clear(raw)
		var cfg speechCredentials
		if !decodeStrict(raw, &cfg) {
			return errors.New("invalid speech credential JSON")
		}
		s, e := openStore(dir)
		if e != nil {
			return e
		}
		defer s.db.Close()
		if e = s.setSpeech(ctx, cfg, models); e != nil {
			return e
		}
		fmt.Fprintln(out, "speech provider configured")
		return nil
	case "provider-set":
		id := fs.String("id", "", "provider ID")
		base := fs.String("base", "", "HTTPS API root (new known provider: official root; existing: omitted preserves stored root; custom: explicit on first setup)")
		models := fs.String("models", "", "all models (*) or comma-separated model IDs (new: all; existing: omitted preserves stored policy)")
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		allowed, err := parseProviderModels(*models)
		if err != nil {
			return err
		}
		keyBytes, err := io.ReadAll(io.LimitReader(in, 4097))
		if err != nil {
			return errors.New("cannot read key")
		}
		defer clear(keyBytes)
		if len(keyBytes) > 4096 {
			return errors.New("key exceeds size limit")
		}
		key := strings.TrimSpace(string(keyBytes))
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		defer s.db.Close()
		if err = s.setProvider(ctx, *id, *base, key, allowed); err != nil {
			return err
		}
		fmt.Fprintln(out, "provider updated")
		return nil
	case "device-create":
		id := fs.String("id", "", "device ID (unique; use new ID for rotation)")
		providers := fs.String("providers", "", "allowed provider IDs, comma-separated")
		scopes := fs.String("models", "", "optional allowed provider:model pairs, comma-separated")
		rpm := fs.Int("rpm", 12, "requests per UTC minute")
		daily := fs.Int("daily", 120, "requests per UTC day")
		parallel := fs.Int("parallel", 2, "device's concurrent request limit")
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		d, e := deviceFrom(*id, *providers, *scopes, *rpm, *daily, *parallel)
		if e != nil {
			return e
		}
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		defer s.db.Close()
		token, err := s.newDevice(ctx, d)
		if err != nil {
			return err
		}
		fmt.Fprintln(out, token)
		return nil
	case "device-revoke", "device-grant-free", "device-grant-speech":
		id := fs.String("id", "", "device ID")
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		defer s.db.Close()
		if command == "device-grant-speech" {
			if err = s.grantSpeech(ctx, *id); err != nil {
				return err
			}
			fmt.Fprintln(out, "speech route granted; token unchanged")
		} else if command == "device-grant-free" {
			if err = s.grantFree(ctx, *id); err != nil {
				return err
			}
			fmt.Fprintln(out, "free route granted; token unchanged")
		} else {
			if err = s.revoke(ctx, *id); err != nil {
				return err
			}
			fmt.Fprintln(out, "device revoked for new requests")
		}
		return nil
	case "provider-list", "device-list", "usage", "provider-usage", "speech-usage", "speech-diagnostics":
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		defer s.db.Close()
		var lines [][]string
		if command == "provider-list" {
			lines, err = s.listProviders(ctx)
		} else if command == "device-list" {
			lines, err = s.listDevices(ctx)
		} else if command == "speech-diagnostics" {
			lines, err = s.listSpeechDiagnostics(ctx)
		} else if command == "speech-usage" {
			lines, err = s.listSpeechUsage(ctx)
		} else if command == "provider-usage" {
			lines, err = s.listProviderUsage(ctx)
		} else {
			lines, err = s.listUsage(ctx)
		}
		if err != nil {
			return err
		}
		bw := bufio.NewWriter(out)
		defer bw.Flush()
		for _, r := range lines {
			fmt.Fprintln(bw, strings.Join(r, "\t"))
		}
		return nil
	case "admin":
		listen := fs.String("listen", "127.0.0.1:8788", "temporary loopback admin address for SSH tunnel")
		if err := fs.Parse(args[1:]); err != nil {
			return err
		}
		if fs.NArg() != 0 {
			return errors.New("unexpected arguments")
		}
		s, err := openStore(dir)
		if err != nil {
			return err
		}
		defer s.db.Close()
		return serveAdmin(s, *listen, errOut)
	default:
		return errors.New("unknown command; use --help")
	}
}
func deviceFrom(id, providers, scopes string, rpm, daily, parallel int) (device, error) {
	allowed, e := parseCSV(providers, func(v string) bool { return providerIDs[v] })
	if e != nil {
		return device{}, e
	}
	var ms []string
	if scopes != "" {
		ms, e = parseCSV(scopes, validateScope)
		if e != nil {
			return device{}, e
		}
	}
	return device{id: id, providers: allowed, modelScopes: ms, rpm: rpm, daily: daily, parallel: parallel}, nil
}
func (s *store) listProviders(ctx context.Context) ([][]string, error) {
	return s.queryRows(ctx, 3, `SELECT id,base,models FROM providers ORDER BY id`, []string{"PROVIDER", "HTTPS_ROOT", "ALLOWED_MODELS"})
}
func (s *store) listDevices(ctx context.Context) ([][]string, error) {
	return s.queryRows(ctx, 7, `SELECT id,providers,model_scopes,rpm,daily,parallel,CASE revoked WHEN 0 THEN 'active' ELSE 'revoked' END FROM devices ORDER BY id`, []string{"DEVICE", "PROVIDERS", "MODEL_SCOPES", "RPM", "DAILY", "PARALLEL", "STATUS"})
}
func (s *store) listUsage(ctx context.Context) ([][]string, error) {
	return s.queryRows(ctx, 5, `SELECT device,date(day*86400,'unixepoch'),requests,successes,bytes FROM usage_day ORDER BY day DESC,device`, []string{"DEVICE", "UTC_DAY", "REQUESTS", "SUCCESSFUL", "RESPONSE_BYTES"})
}
func (s *store) listProviderUsage(ctx context.Context) ([][]string, error) {
	return s.queryRows(ctx, 6, "SELECT device,provider,date(day*86400,'unixepoch'),requests,successes,bytes FROM usage_provider_day ORDER BY day DESC,device,provider", []string{"DEVICE", "PROVIDER", "UTC_DAY", "REQUESTS", "SUCCESSFUL", "RESPONSE_BYTES"})
}
func (s *store) queryRows(ctx context.Context, n int, query string, head []string) ([][]string, error) {
	rows, e := s.db.QueryContext(ctx, query)
	if e != nil {
		return nil, e
	}
	defer rows.Close()
	out := [][]string{head}
	for rows.Next() {
		cols := make([]string, n)
		dest := make([]any, n)
		for i := range cols {
			dest[i] = &cols[i]
		}
		if e = rows.Scan(dest...); e != nil {
			return nil, e
		}
		out = append(out, cols)
	}
	return out, rows.Err()
}
