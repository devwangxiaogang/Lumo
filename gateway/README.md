# Lumo 私有 API 网关

面向个人 1 vCPU / 1 GB RAM / 25 GB 磁盘 VPS 设计：单个 Go 进程、内嵌 SQLite、无外置数据库、无额外容器或监控系统。原有手机代理保持独立。服务负责 AI 路由、设备授权、账号、会员验单和可选云卡片存储。模型推理由已配置的供应商执行。

## 能力与边界

- 手机仅持有设备专用访问令牌（256-bit 随机、数据库只保存 SHA-256），真实厂商 API key 在 VPS 用 AES-256-GCM 加密保存。管理员可轮换厂商密钥、撤销设备令牌、限制供应商和模型；撤销影响新请求；AST / 实时语音会话定期检查权限并关闭已撤销的连接，其他已许可的流仍按原有有界时长处理。
- 服务仅监听 `127.0.0.1:8787`，要求独立 HTTPS 反向代理（或受信任私网 HTTPS 入口）；不抢占现有手机代理端口，不直接绑定公网。
- 支持独立 OpenAI 官方供应商及 OpenAI 兼容文本、视觉、图片生成、Responses，以及 Gemini 原生 Interactions（含 SSE 原样流式传输、模型目录过滤）。Gemini 的客户端 `/v1` 和 `/v1beta` 均映射到管理员配置的实际 API 根地址，不擅自更改 Google API 版本。
- **免费模型也可独立纳入私有网关。** 免费线路固定使用官方 Kilo 匿名地址，不配置任何上游密钥；目录仅返回明确标为免费且所有已知价格为零的条目，实际推理前重查价格，禁止客户端指定备用模型、付费插件或路由。IP 免费额度受上游限制，部分试用模型可能记录内容，请勿提交机密信息。详见 [Kilo 鉴权](https://kilo.ai/docs/gateway/authentication) 与 [用量计费](https://kilo.ai/docs/gateway/usage-and-billing)。私有部署不改变上游规则，不绕过额度。
- **语音分阶段迁移。** 豆包 TTS/ASR、AST 同传与 Seeduplex 实时语音均提供独立受限路由；新能力必须由管理员明确开启。 现有 App 的免费、直连、语音能力按客户端实际模式保留。私有网关模式不应自动回退直连，以免意外泄露客户端厂家密钥。
- 默认每个设备每 UTC 分钟 12 次、每天 120 次、并发 2 次；服务整体默认并发 2。新供应商默认允许全部有效模型（`*`），可按需指定英文逗号分隔的白名单；管理员可再限制设备模型（`provider:model`）。已有显式模型限制和自定义根地址不会在升级、或省略参数轮换密钥时自动放宽。上游账号自身仍可能否决模型。
- **计量不是美元、Token 或精确费用预算**：SQLite 持久化最近约 31 天请求计数、成功完成数、响应字节数；远端失败也计数。分钟计数按固定时间窗，边界可能出现突发。上游厂商可能单次请求产生较高费用，请同时在上游设置账单上限、低余额告警和服务端专用 key（如支持，限制模型、IP 与项目）。
- 上游 HTTP 只允许管理员设定 HTTPS 根地址、443 端口、公网 DNS 目标、固定路径及少量固定查询值。禁止 HTTP 重定向和私有/保留地址。客户端不能提交任意上游地址或头部。
- 请求体最多 8 MiB（JSON 需要检查模型和部分额度字段，因此在受限内存中短暂保留，**不是上行零拷贝**；图片 base64 会增大体积）。最多 32 MiB 响应，响应流以 32 KiB 缓冲区边读边转发。每请求不超过 5 分钟；连接、头部等另有超时；慢读客户端 20 秒写超时。本文档的 8 MiB 限制可能拒绝 4 张大参考图，请先压缩。默认全局 2 并发可能限制圆桌等四路并行场景，清晰返回 429，不静默排队、不重试付费 POST。看实测资源后再调高。
- 限制显式 `max_tokens` / `max_completion_tokens` / `max_output_tokens`（含 Gemini generation_config）最多 16384，显式候选/图片数量最多 1；省略这些字段时沿用供应商协议默认行为，并不能保证实际 Token 或单次费用。
- 不落盘请求及响应内容、设备明文令牌、真实 API 密钥。上游失败只返回状态码和通用信息，不转发可能回显凭证的错误体。网关不写访问日志；公网入口同样不得记录请求体、认证头、响应或带密钥的 URL。上游 AI 本身仍能处理并按其策略保存请求内容，专用网关不能改变上游隐私政策。
- 模型目录实际读取上游 `/models`，全部模式返回有效模型 ID，指定名单时过滤，并始终应用设备权限。Gemini 请求最多 1000 条/页并跟随实际上游分页标记，最多 5 页/合计 2 MiB；遇到上限或后续页失败明确报错，不冒充完整结果。其他供应商按其兼容目录协议返回的记录处理。某些厂商只列部分模型或不提供目录，必须验证具体模型；禁止把目录成功当作推理成功。Doubao 可能返回短时效图片 URL，App 仍可能从图片源下载内容（不需要上游 API key）。
- AES 加密密钥保存在同一 VPS 的独立私有 `master.key` 文件，保护 **仅泄露数据库** 的场景，不保护已经取得 VPS root 或同服务账号权限的攻击者。SQLite 和 master key 均应仅允许专用服务用户访问。备份到可信离线加密介质，主密钥和数据库必须同时可恢复；不要推送到 GitHub、聊天工具或公开云盘。运行中的数据库使用 SQLite 在线备份机制（或在维护窗口停服务后备份整个目录，包括 WAL），不得只复制主 DB 文件丢失新事务。

## 本地构建（不是 VPS 上编译）

建议 CI 或开发机使用较新的安全补丁版 Go（本地验证工具链 Go 1.27.5）；模块最低 Go 1.26。SQLite 为 pure Go，固定依赖及校验和，不依赖 C 编译器及 SQLite 系统库。部署前使用当前维护中的 Go / 依赖安全版本重新验证。
```sh
cd gateway
CGO_ENABLED=0 go test ./...
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags="-s -w" -o lumo-gateway-linux-amd64 .
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags="-s -w" -o lumo-gateway-linux-arm64 .
sha256sum lumo-gateway-linux-*
```

## 部署

0. 首先检查 VPS 的操作系统、架构、剩余内存/磁盘及端口冲突：`sudo ./deploy/preflight.sh`。现有代理仍须保持原样。建议至少约 250 MiB 的可用内存，实测峰值后再决定。
1. 根据 VPS 架构选择 CI 生成的二进制及核对后的 SHA-256，复制到 VPS。首次安装专用用户、独立 systemd 服务、私有 SQLite 数据目录的辅助脚本：`sudo ./deploy/install-first.sh /path/to/lumo-gateway-linux-amd64 <SHA256>`。该脚本不会自行添加公网防火墙规则、修改代理配置或抢占当前入口。若已有网关或状态目录，请先关闭临时管理会话，在维护窗口使用 `sudo ./deploy/upgrade-verified.sh /path/to/lumo-gateway-linux-amd64 <SHA256>`。该脚本只重启 Lumo 网关，保留加密状态，并在本机 root-only 目录备份旧二进制与 SQLite/主密钥；健康检查失败时尝试恢复旧二进制。勿重复首次安装或公开备份。
2. 手动安装等效于：创建系统用户及组 `lumo-gateway`，创建 `/var/lib/lumo-gateway`（属主为该用户，0700），把核对后的二进制安装到 `/usr/local/bin/lumo-gateway`，由该用户执行 `/usr/local/bin/lumo-gateway init`；把 `deploy/lumo-gateway.service` 安装到 `/etc/systemd/system/` 后启动。systemd 资源控制：`GOMEMLIMIT=100MiB`（Go 运行时软目标）、`MemoryHigh=120M`、`MemoryMax=150M`（cgroup 硬上限）、单核调度且低 CPU 权重。OOM 或超限可能重启网关，不应挤掉现有代理。硬上限非实测保证。
3. 先检查本机 `curl --fail http://127.0.0.1:8787/healthz`、服务状态和占用。保持当前代理不变，**不要盲目安装另一套 HTTPS 入口**。仅在确认现有入口支持新增独立子域名和已有证书/监听方案后调整。反向代理需要关闭 SSE 响应缓冲及缓存，限制请求体至 8 MiB，读取超时至少 5 分钟，认证头原样转发，禁止记录请求/响应内容及认证头；只代理 `/providers/` 前缀与需要的 `/healthz`，永不代理管理端口。公网域名应验证 TLS 证书、没有意外重定向、只访问预期网关。可选使用现有可用私网入口，依然需客户端信任的有效 HTTPS 证书。
4. 管理真实密钥及设备令牌，再用合成请求验证模型列表、聊天、流式中止、图片及错误路径。最后用户在手机 Lumo 设置中输入网关 HTTPS 根地址（例如 `https://ai.example.com`，不要添加 provider 后缀）与设备令牌。不要在聊天中发送真实密钥或令牌。

### 私有网页管理（推荐）

需要时才在已验证的 SSH 连接上启动临时进程：

```sh
# 在自己的电脑连接 VPS：将本机 8788 通过 SSH 隧道连接 VPS loopback 8788。
ssh -L 127.0.0.1:8788:127.0.0.1:8788 <user>@<vps>
# VPS SSH 终端内：
sudo -u lumo-gateway /usr/local/bin/lumo-gateway admin --listen 127.0.0.1:8788
```

管理员在自己电脑浏览器打开 `http://127.0.0.1:8788`，使用终端显示的本次会话随机密码（用户名 `admin`）。页面按供应商展开设置；新 DeepSeek、Gemini、豆包和 OpenAI 自动填入官方 HTTPS 根地址和全部模型（`*`），仅需密钥；自定义兼容接口需明确填写可信 HTTPS 根地址，可选择 OpenRouter 等建议地址。已有配置自动填入当前地址和模型范围，不会意外覆盖。页面支持新增/轮换真实 API 密钥、可选模型白名单、生成/撤销设备令牌及查看用量。不显示已保存的真实密钥。新令牌只显示一次，丢失时用新设备名称再生成并撤销旧设备。关闭终端时停止 admin 进程。页面只允许精确 loopback Host、Basic 会话密码、写操作要求同源 Origin 和随机 CSRF 字段。**禁止把 8788 加入公网反向代理或开放端口。** 平时无需后台进程。

### 命令行管理（无需开网页）

在可信的 SSH 终端运行；key 从标准输入读取，不放在命令参数、shell 历史中。输入时关闭终端回显。

```bash
read -r -s -p "DeepSeek key: " KEY; echo
printf '%s' "$KEY" | sudo -u lumo-gateway /usr/local/bin/lumo-gateway provider-set \
 --id deepseek
unset KEY

# Gemini 原生 Interactions；新供应商默认官方地址与全部有效模型：
read -r -s -p "Gemini key: " KEY; echo
printf '%s' "$KEY" | sudo -u lumo-gateway /usr/local/bin/lumo-gateway provider-set \
 --id gemini
unset KEY

# OpenAI 官方是独立供应商，有自己的 API key、设备范围和模型政策。
read -r -s -p "OpenAI key: " KEY; echo
printf '%s' "$KEY" | sudo -u lumo-gateway /usr/local/bin/lumo-gateway provider-set --id openai
unset KEY

# 豆包方舟兼容协议默认 https://ark.cn-beijing.volces.com/api/v3；模型可能是你的 Endpoint ID。
# 新 DeepSeek 默认 https://api.deepseek.com/v1，Gemini 默认 https://generativelanguage.googleapis.com/v1。
# 新 OpenAI 默认 https://api.openai.com/v1。已有项省略 --base / --models 会保留原值。
# 需要改为全部模型时明确指定 --models '*'；限制模型时传 --models model1,model2。
# 如需覆盖默认根地址，明确传 --base https://...。
# custom 支持管理员配置 OpenAI 兼容提供方，例如 https://api.openai.com/v1 或 https://openrouter.ai/api/v1。
# password/secret 不可放到 --base URL 路径或查询中。

sudo -u lumo-gateway /usr/local/bin/lumo-gateway device-create \
 --id phone-1 --providers deepseek,gemini,openai --rpm 12 --daily 120 --parallel 2
# 输出是仅显示一次的受限设备令牌。不要保存命令输出到日志。
# 免费模型默认动态选择符合免费政策的目录，拒绝密钥或其他上游地址。
sudo -u lumo-gateway /usr/local/bin/lumo-gateway provider-set --id free --models '*' </dev/null
# 为现有未按模型细分权限的设备增加免费线路，不更换令牌。
sudo -u lumo-gateway /usr/local/bin/lumo-gateway device-grant-free --id phone-1
# 新设备在 --providers 中显式加入 free；仅免费设备可只填 free。
sudo -u lumo-gateway /usr/local/bin/lumo-gateway provider-usage
# 豆包语音使用单独 API Key 或旧版 App ID + Access Token。
# 推荐临时管理网页配置；不把语音 Key 放入 shell 参数或手机。
# CLI 可从可信输入提供 JSON（api_key 或 app_id+access_token，asr_resource 可选）。
# speech-set --capabilities tts,asr,ast,realtime
# 为已有未按模型细分权限的设备授予语音，不旋转令牌：
sudo -u lumo-gateway /usr/local/bin/lumo-gateway device-grant-speech --id phone-1
sudo -u lumo-gateway /usr/local/bin/lumo-gateway speech-usage
sudo -u lumo-gateway /usr/local/bin/lumo-gateway speech-diagnostics
sudo -u lumo-gateway /usr/local/bin/lumo-gateway provider-list
sudo -u lumo-gateway /usr/local/bin/lumo-gateway device-list
sudo -u lumo-gateway /usr/local/bin/lumo-gateway usage
sudo -u lumo-gateway /usr/local/bin/lumo-gateway device-revoke --id phone-1
```

### 支持路由

在手机使用同你的客户端一致的认证方式：OpenAI 兼容模式 `Authorization: Bearer <device token>`，Gemini `x-goog-api-key: <device token>`（只允许其中一个）。网关不会向上游转发设备令牌。支持：

| Provider | 服务路径前缀 | 方法/末尾 |
| --- | --- | --- |
| deepseek | /providers/deepseek/v1 | GET /models, POST /chat/completions |
| gemini | /providers/gemini/v1 (或 /v1beta) | GET /models, POST /interactions （可选 ?alt=sse） |
| doubao | /providers/doubao/v1 | GET /models, POST /chat/completions, /images/generations, /responses |
| openai | /providers/openai/v1 | GET /models, POST /chat/completions, /responses, /images/generations（后端路由，App 支持以当前版本为准） |
| custom | /providers/custom/v1 | GET /models, POST /chat/completions, /images/generations, /responses |
| free | /providers/free/v1 | GET /models（实时免费过滤）, POST /chat/completions（独立匿名、无付费回退） |
| speech | /providers/speech/v1 | GET /status (tts/asr/ast/realtime), POST /tts (HTTP), GET /asr, /ast, /realtime (native WebSocket) |
| health | /healthz | GET，仅返回最小存活状态，不检查上游 |

## 运行与验收

```sh
sudo systemctl status lumo-gateway
sudo systemctl show lumo-gateway -p MemoryCurrent -p MemoryPeak -p CPUUsageNSec
sudo journalctl -u lumo-gateway -n 30 --no-pager
```

资源监控使用 Vultr Usage Graphs；无需 Grafana Cloud。先用真实 VPS 在空闲/已有代理峰值下测量基础内存与 1、2 路并发，以及大图片；低于硬上限、现有代理延时正常才扩大使用。若需停止网关，`sudo systemctl stop lumo-gateway`；调试阶段可先取消网关的单独入口配置，保留加密状态数据，不影响既有代理。避免删除 master.key。AST / Seeduplex 路由已实现受限 WebSocket；实际厂商服务、VPS 资源及中断恢复仍需按最小授权额度验收。

### 无真实密钥的部署验收

CI 附带同平台的 `lumo-gateway-selftest-linux-amd64` / `lumo-gateway-selftest-linux-arm64`（与服务二进制一样先核对 SHA256SUMS）。可在 VPS 上以普通用户、独立临时目录运行合成用例；它们只使用临时 SQLite、假上游传输和测试回环监听器，不读取生产密钥、修改 systemd 或调用真实 AI：

```sh
chmod +x lumo-gateway-selftest-linux-amd64
./lumo-gateway-selftest-linux-amd64 -test.v -test.count=1
```

合成测试不是实际公网 HTTPS 入口的验收。部署前后分别记录现有手机代理的可达性和相同请求延迟，确认保持稳定；在网关真实回环端口与最终 HTTPS 入口都重测首个 SSE 事件提前到达、终止顺序与取消行为，检查网关 MemoryPeak 及剩余内存。必要时停止网关单独排查，不要重启或替换手机代理。真实 API 的单次调用可能计费，应明确区分无消耗的合成测试与带真实供应商的测试。

## 豆包语音迁移阶段 A（TTS / ASR）

- App 启用私有网关后，在语音设置中检查服务端授权并显式启用；仍可选择本机朗读。语音密钥不得进入手机。TTS 固定 PCM 24 kHz 和现有两个音色；ASR 固定 WAV 16 kHz、单声道、16 bit。ASR 资源 ID 由管理员明确选择，不自动尝试其他计费资源。真实语音授权需要火山引擎控制台另行开通。
- 单个服务全局仅 1 路语音会话，文字原有 2 路并发不受语音槽位占用影响。每设备每天最多 5000 TTS 字符、600 ASR 秒和 120 次语音请求；每次 TTS 最多 1000 字符，每次 ASR 最长 60 秒（按 PCM 字节核算并预留后结算）。会话总时限 90 秒、帧及解压限额、读写超时。计量仅本地安全限额，不代表上游精确计费；进程异常退出保守保留 ASR 预留额度。
- 语音访问固定官方 openspeech.bytedance.com，设备令牌绝不转发；请求内容及音频不落盘，TTS 错误信息过滤。客户端退出会取消 HTTP 或关闭双向 WebSocket。不允许客户端传入任意上游资源/密钥、自定义语音参数或付费回退。
- Nginx 仅对精确的 /providers/speech/v1/asr 开启 WebSocket Upgrade，复用现有 9443 HTTPS，不改其他代理和已有文本路由。升级前备份 Nginx 配置并执行 nginx -t，仅在通过后 reload。示例（放入已存在的 Lumo HTTPS server block，复用同样的 TLS/访问日志政策）：

```nginx
location = /providers/speech/v1/asr {
    proxy_pass http://127.0.0.1:8787;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header Authorization $http_authorization;
    proxy_buffering off;
    proxy_read_timeout 100s;
    proxy_send_timeout 100s;
    access_log off;
}
```

阶段 A 的合成自测验证授权、限额、帧协议、拒绝不支持参数和终止响应。实际云端 TTS/ASR 必须在用户保存语音凭证后使用短句合成及独立测试音频按最小额度实测。真机文字/免费功能与原代理稳定性先验收，不要自动回退直连或启用管理员未明确开通的同传/全双工能力。

## 语音迁移阶段 B：AST 同声传译及 Seeduplex 实时语音

已保存的语音凭证和 TTS / ASR 权限保持不变；升级不会自动开通 AST 或实时语音。管理员通过私有 SSH 管理页明确勾选能力并保存即可启用，已有密钥留空保留。标准新版控制台 API Key 可用于四项语音能力，但上游账号本身仍须分别开通相应产品。旧版语音识别使用 App ID / Access Token，旧版 TTS/AST 使用官方 App-Id 请求头。旧版实时语音必须额外明确提供 realtime_app_id 与 realtime_access_token，加密存储且不自动复用旧版 TTS/ASR 凭证；使用新版 API Key 时不发送旧版字段。不自动试其他资源或重试付费请求。全部取消勾选即关闭全部语音能力；CLI 可用 speech-set --capabilities none。对已经配置标准 Key 的设备，只更新能力：

    printf '{}' | sudo -u lumo-gateway /usr/local/bin/lumo-gateway speech-set --capabilities tts,asr,ast,realtime

设备须有 speech 权限，若限制到单个模型能力，则显式配置 speech:tts,speech:asr,speech:ast,speech:realtime；旧的设备范围不会自动放宽。GET /providers/speech/v1/status 只返回四个能力授权布尔值，不探测付费上游，也不保证供应商实际已开通。所有语音入口仅接受标准设备 Bearer 令牌，WebSocket 不接受浏览器 Origin、自定义协议、客户端上游密钥或资源头。会话由固定可信上游发起，不向上游传递设备令牌。

- AST 使用厂商固定 [同声传译 API](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation?lang=zh) wss://openspeech.bytedance.com/api/v4/ast/v2/translate 与 volc.service_type.10053，仅允许现有 Lumo S2S protobuf 100/200/102 事件，输入 16 kHz/16 bit 单通道 PCM，输出 16 kHz PCM；保持两个指定公版音色和用户明确选择的原声模式（限支持语言组合）。拒绝自定义克隆音色、额外资源、更新语料或任意 protobuf 字段。服务器生成连接标识，只向手机返回受支持的字幕/音频/会话事件，不透传上游错误元数据。
- 实时语音使用厂商 [Seeduplex API](https://docs.volcengine.com/docs/doubao-voice/end-to-end-real-time-voice-full-duplex-version?lang=zh) wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue，固定 1.2.6.1 模型，接受现有 Lumo session.create/update、PCM 音频、文本提交、静音/取消静音、提交及取消/关闭事件，16 kHz PCM 输入、24 kHz PCM16 输出。只允许应用已有音色与正常语速，禁止任意模型、历史对话 ID、工具调用、联网搜索/音乐能力、外接凭证等扩展。输出仅转发客户端需要的已知事件/音频/文字，错误由网关统一脱敏。旧版鉴权合同见[官方参考](https://docs.volcengine.com/docs/doubao-voice/old-version-console-authentication-reference-example?lang=zh)。
- 同传、实时语音、朗读和转写共享一个语音会话位，与文本并发分开。每次长连接最长 300 秒。普通设备按 UTC 日共享 1200 秒和 24 次尝试，开场前原子预留 300 秒，余额不足时拒绝新会话。正常或异常结束按实际墙钟时间向上取整结算，至少 1 秒。异常未结算的预留仍计入额度。服务端明确免限的设备跳过每日时长和次数检查，仍保留用量记录、单次时长、并发和协议限制。会员资格、免付费与免限分别判定。
- 网关限制首帧、传输帧大小、请求次数、语音输入与输出总量、速率和文本。首帧不合法时不会建立付费上游。每三秒复查设备及能力授权。连接中断不会自动重连、改走直连或追加收费能力。用量记录仅供核对，实际费用以供应商账单为准。
- 手机与网关可在实时语音 WebSocket 握手中协商 `X-Lumo-Voice-Frames: pcm16-v1`。必须收到同值响应头，客户端才会使用二进制帧。首条 `session.create` 和控制消息一直使用 JSON。只有会话已经就绪、协商成功、长度恰好 640 字节的二进制 PCM 音频才会被接收。每帧占用与原格式相同的音频字节和速率额度。网关用新的事件标识组装供应商协议，不向上游转发协商头。旧版客户端、旧版服务端、剥离该响应头的中间层和直连均保留 JSON 路径。OPPO 样本中，原先约 961 字节的消息变为 640 字节的 PCM 载荷。协议、TLS 和网络层仍有额外开销，不能据此推算总流量或计费降低比例。
- 实时问答的上行节奏控制只对 16 kHz 单声道 PCM16 标准帧生效。先验证权限、帧格式、输入速度和额度，再按顺序发送。第一帧立即发送。若相邻帧到达相隔不到 8 毫秒，尽量按 20 毫秒排开。否则允许每帧追回 4 毫秒。单帧主动等待最多 64 毫秒，不额外延迟控制消息，不补帧，不重发。前一轮的排队状态不会带入新一轮。实际到达时间还会受网络、线程调度和上游影响。
- 调试时可在 Lumo 服务日志中查看 `realtime_cadence`。一条统计覆盖同一连接至少 50 个标准帧。`in_fast` 与 `out_fast` 分别是转发前后小于 8 毫秒的相邻间隔数，`in_gap` 与 `out_gap` 是超过 40 毫秒的间隔数。`max_hold_ms` 是调度器设定的最大额外等待。只记录计数和时间，不记录语音、文字、设备标识或请求凭证。
- 实时问答松手后，手机发送静音指令。手机和网关之间的 WebSocket 在空闲时每 5 秒检查一次，必要时发 Ping 探测。手机返回 Pong 或发来数据都算在线。连续约 20～25 秒收不到两者时，网关以 `client_unresponsive` 结束失联会话，释放语音位。探测写失败记为 `client_ping`。探测只发给手机，不向豆包补发音频，也不改变同传、朗读、转写或代理设置。
- 快速重拨时，网关可比对已认证的设备和应用进程随机生成的 `X-Lumo-Voice-Client`。该值不授予任何权限，不持久化，不转发给上游。仅同设备、同进程的下一条实时语音连接可等候旧连接，最多 5 秒，仅允许 1 个候选请求。等待期间不预扣次数或时长，旧连接保留独占语音位。旧连接结束后重新验证设备、订阅和服务权限，再按原规则竞争语音位。未释放时仍返回 429。其他设备、其他进程、同传、朗读和转写沿用原并发规则。
- 区分网关排队与手机握手中断。客户端实时通话逐次建立独立的安全连接，能力检查沿用原缓存。仅当手机未收到 HTTP 响应，且 WebSocket 从未打开，客户端才对意外 EOF 使用独立连接补一次握手。两次共用原建连时限，保留授权、TLS 和网关路由检查。收到 HTTP 状态码（包括 429）、凭证改变、证书错误、超时、取消和已建立的会话都不重试。供应商会话仍需收到合法的第一帧才能开启。
- **漏听补识别**需要客户端主动开启并在握手中协商 `X-Lumo-Voice-Recovery: one-shot-v1`，同时要求无损音频协商成功，设备和服务端均已开放实时语音及转写。旧客户端和未开启的通话不会创建录音缓冲。启用后仅将当前按住的语音暂存在进程内存中，不写磁盘，不记录内容。超过 12 秒整段放弃。收到有效回答、转写、取消或新一轮后清理旧片段。
- 仅在本句已提交、上游确认并结束且没有有效结果时，客户端才请求 `lumo.recover`。网关还会检查声音强度与持续时间，重新确认凭证、设备授权和转写配额。每句最多一次，每通最多六次。使用同一已获准的通话上下文执行限时转写，仍禁止独立用户抢占同一个语音位。补转写沿用既有 ASR 预留和结算规则。新提问或断开会取消旧任务。转写结果发回原连接，客户端只接受与当前按住编号一致的结果。
- 后续文本生成使用私有网关已授权的豆包或 DeepSeek，最多送入最近七条相关发言。补回的问句和回答会出现在原对话内。额外转写和文本问答可能分别计费。未匹配到可用模型或转写失败时保留该通话，不循环重试，不切换到匿名免费服务。
- 若重拨收到 429，先查是否有其他语音会话、上一条 `live_end` 的阶段、设备每日用量与并发限制。保持静音的健康连接仍占用会话位。客户端正常挂断可直接回收，网络中断且未收到关闭通知时才需要等探测。验收过程见[实时语音连续问答复测](../docs/Lumo-1.4-实时语音连续问答.md)。
- 管理页与 speech-diagnostics 仅展示每种语音路由最近一次安全故障：UTC、固定资源、鉴权模式、HTTP 状态、数字错误码和经过严格格式验证的厂商 Log ID（无法验证的字段留空）。不记录用户文本、语音、凭证、响应正文或任意请求头。新长连接上游握手发生在本地协议首帧验证后，若失败则返回脱敏的原生协议错误，不把厂商正文透传给客户端。

### 同传 AST 的抖动处理、精简链路与日志

手机仍以二进制 S2S 协议发送 100 创建会话，收到 150 后才发送音频。标准音频为 16 kHz 单声道 PCM16，每秒 32,000 字节，80 毫秒是 2,560 字节。兼容 2 至 6,400 字节之间的偶数长度，不填充、不拼接、不重发。

- **协商精简音频链路（`X-Lumo-Ast-Wire: adpcm-v1`）**：客户端在 `/providers/speech/v1/ast` 握手中携带 `X-Lumo-Ast-Wire: adpcm-v1`，网关仅在收到同值请求头时回写该响应头启用，且绝不向上游供应商转发。启用后，客户端至网关的上行音频可使用 `0x01 + 4-bit IMA ADPCM` 块（每 80 毫秒由 2,568 字节降至 645 字节，约 8 KB/s，单包落入单个 TCP MSS 内），网关解码还原为标准 16 kHz PCM16 并封装为上游 protobuf 200 事件，同时严格按解码后的 PCM16 字节数核算速率、突发与 300 秒时长上限；网关至客户端的下行 352 译音同步编码为 `0x02 + ADPCM` 块降低约 4 倍下行带宽。客户端切换到「只看字幕」时可发送 `0x03 0x00` 暂停下行译音转发（切回朗读发 `0x03 0x01` 恢复），但上游仍维持 `s2s` 协议与原有计费及输出额度统计，不能据此视为仅文字计费。未协商该头的旧客户端、直连模式或非合法前缀均保持 fail-closed，继续走原有标准 protobuf 路径。

网络停顿后可能有多帧同时抵达。比如 64 个标准帧只代表 5.12 秒音频，最后 26 帧一起到达却会占用 2.08 秒的瞬时额度。以前即便会话已运行 8.331 秒，也可能被 2 秒突发限制直接中止。这是离线回放场景，原日志只记录帧数与时间，不能从日志还原每帧的真实长度和到达分布。

1. 手机接收端保持原有帧频限制和每秒 32,000 字节的补充速度。开头仍最多突发 2 秒。已有音频发生停顿后，只在累计量符合从首个音频起的时长预算时，允许暂时欠下不超过 20,480 字节（640 毫秒）。后续获得的额度先偿还欠额。持续超速仍会终止。
2. 转发只使用当前已获准会话内的单个 FIFO 队列，最多 48 个待发送包，含在途写入的 PCM 最多 84,480 字节。按实际字节数计算间距。首个音频和按实时节奏抵达的正常帧直接发送。成批到达时常规间距为本帧长度的 7/8，积压超过 4 个标准帧或等待已达 200 毫秒时，暂时缩至 1/2。标准帧对应 70 和 40 毫秒。上游写入前另有独立硬限制，每秒 32,000 字节，最多 2 秒突发。上游慢写和排队共用每帧 1.7 秒的限时，不能突破单通 300 秒截止。
3. 正常停止使用 102。网关先发完排在前面的音频，再发送结束请求，保留返回通道等待末段字幕和 152 结束确认，最长等待 5 秒。手机主动取消、断线、设备撤权、任一方向读写失败或超限时关闭两个方向，取消等待中的任务。不把旧会话的音频移给新会话。授权、使用上限与计费规则保持原样。
4. 长时间使用需要手机在限制到来前结束当前连接，确认上一通结束后按权限与额度新建下一通。每次都重新授权、预留时长和结算。普通账号每日 1,200 秒的上限无法覆盖 30 分钟。网关不会自行续费、重连或为接续增开第二条语音通道。

每通已预留的同传连接在网关输出一条 `ast_timing`。它只含固定阶段名、计数和相对耗时。不会记录正文、录音、网址、设备名、会话标识或凭证。以下时间点以网关开始处理本次连接为零点，缺失记为 -1。

| 字段 | 如何看 |
| --- | --- |
| `wire` | 手机至网关实际协商的音频链路类型（`adpcm-v1` 或 `pcm`） |
| `start_ms`、`dial_ms`、`open_ms`、`ready_ms` | 校验开场并复核权限、连接上游、写出创建请求、向手机写出就绪通知 |
| `first_in_ms`、`first_up_ms` | 首个合法 PCM 入队、第一次上行写成功。两者之差包括网关排队和写出开销 |
| `source_ms`、`target_ms`、`audio_ms` | 首次向手机写出非空原文、非空译文及有效音频，不能当成手机上屏或实际出声时刻 |
| `finish_ms`、`end_ms`、`elapsed_ms` | 向供应商写出 102、向手机写出 152、整通处理时间 |
| `in`、`out`、`in_pcm_ms`、`out_pcm_ms` | 已入队和已上行的音频包数、对应 PCM 时长。取消或出错时两侧可以不相等 |
| `burst`、`deferred`、`peak_pcm_ms` | 接收间隔小于 10 毫秒的次数、临时欠额次数、待发送音频峰值时长 |
| `max_gap_ms`、`max_hold_ms` | 相邻上行到达的最大间隔、单包入队至成功写出的最大耗时 |

`stage=complete` 表示已正常收到结束确认。原有 `live_end route=ast` 仍记录转发期首个异常。排查时，先区分开场、授权和供应商失败，再检查 `audio_rate`（超速）、`ast_frame_rate`（帧频或总帧数）、`ast_duration`（总音频量）、`ast_backlog`（队列容量）、`ast_queue_age`（过期待发包）、`provider_write`（写上游失败）和 `provider_close_timeout`（结束超时）。

可在 gateway 目录运行 `go test ./... -run 'TestAST|TestIMAADPCM|TestCompactAST|TestStrictLiveProtocolAndAudioLimits'`。新增测试使用合成输入和受控时间回放，不需要真实语音或外部密钥。

### 既有 Nginx HTTPS server block 中的精确 WebSocket 位置

保留现有 TTS、ASR 和普通文本/代理入口；在已经运行的 Lumo 专属 HTTPS server block 中单独增加如下两个精确位置。不要将管理端口或手机原有代理暴露给公网。先核对当前配置、备份旧设置、执行 nginx -t，仅在校验成功且用户同意部署后 reload。300 秒服务端硬限制仍由网关执行。

```nginx
location = /providers/speech/v1/ast {
    proxy_pass http://127.0.0.1:8787;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header Authorization $http_authorization;
    proxy_set_header Origin $http_origin;
    proxy_buffering off;
    proxy_read_timeout 320s;
    proxy_send_timeout 320s;
    access_log off;
}
location = /providers/speech/v1/realtime {
    proxy_pass http://127.0.0.1:8787;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header Authorization $http_authorization;
    proxy_set_header Origin $http_origin;
    proxy_buffering off;
    proxy_read_timeout 320s;
    proxy_send_timeout 320s;
    access_log off;
}
```

在合成测试和实际入口验收中分别验证鉴权、拒绝不合法首帧、音频/文字双向流、取消关闭、会话位释放、资源占用与原手机代理不受影响。真实 AST / Seeduplex 调用会消耗供应商额度，应在明确授权后单独进行小流量测试，不因失败自动改用其他产品或凭证。

## 账户与 Google Play 订阅

1.4 将账号会话、设备授权和订阅权益分开处理。网关通过已有 HTTPS 路由 `/providers/account/v1/` 提供服务。所有请求使用 JSON POST，保留现有网关的 TLS、来源、主机与请求大小限制。Android 把会话凭证放在加密设置里，服务端以加盐 PBKDF2-HMAC-SHA256（600000 轮）保存口令校验值，会话只保存摘要。服务器只处理登录所需的密码，不记录密码、购买凭证或私钥。

### 部署开关

| 服务端变量 | 行为 |
|---|---|
| `LUMO_SUBSCRIPTIONS=on` | 开启普通用户注册登录和订阅控制。启用之前请检查已有设备列表，其他私有令牌的收费线路会受到限制。 |
| `LUMO_EXEMPT_DEVICE` | 对指定的已启用设备，在启动时一次性保存该设备当前令牌的摘要。后续同时检查设备 ID、未撤销状态和凭证摘要。 |
| `LUMO_UNLIMITED_DEVICE` | 沿用原有配额豁免，独立于订阅。支持逗号分隔，保留用量统计、单次请求上限和全局并发。 |
| `LUMO_PLAY_SERVICE_ACCOUNT_FILE` | 私有 Google Cloud 服务账号 JSON 的绝对路径，所有者为网关服务用户、权限 0600。服务账号需要 Android Publisher 对应应用权限。未配置或配置无效时普通用户无法购买，账户和基本服务仍可用。 |

使用 systemd 的 Lumo 专属 drop-in 配置这些变量。新建实例建议先创建并测试独立管理设备，核对 `device-list`，再开启订阅控制。每次调整只重载 systemd 配置和重启 `lumo-gateway`，先备份现有程序与状态。升级脚本会在备份程序后停网关，备份 SQLite 数据和主密钥，再校验健康状态。其他网络服务独立运行。配置错误时检查网关启动日志中的 Play 配置状态，勿输出环境变量全文。

### 权限规则

- 当前特例设备只要凭证有效就可按原权限使用收费线路，登录后还能使用云卡片。退出账户保留原设备凭证。免付费资格属于令牌，其他设备若持有同一令牌也会继承。不要共享或打包设备凭证。账号在其他普通设备登录时不继承特例。
- 撤销旧设备时相应令牌立即失效。相同名称下更换令牌不会自动继承旧摘要。撤销豁免可移除豁免配置并重启网关。迁移到新凭证时建议用新的专用设备 ID，复核权限后再指定；保留旧摘要记录可防止误继承。
- 普通登录签发独立会话，默认 30 天，同一用户和设备标识最多保留 5 个会话。登录后的虚拟设备与私有设备隔离。免费账号只开放 free；付费用户在服务器允许范围内可访问 free、deepseek、doubao 和 speech，仍受供应商授权、每分钟 12 次、每日 120 次、设备并发 2 和独立语音用量上限约束。价格与额度应在商品说明中一致披露。
- 登录时生成独立的匿名 Play 账户标识。验单使用固定包名 `com.yuguang.lumo`、商品 `lumo_plus` 与月度基础方案 `monthly`。网关请求 Google 的 purchases.subscriptionsv2.get，匹配 Play 账号标识后依据 Google 返回的有效期授予权益。收到重复购买令牌时按同一条记录更新，替换订阅作废旧凭证。必要时持久化后确认购买，失败可再次恢复。购买令牌加密保存。
- 有效、宽限期、已取消但仍在有效期内可用。付款待处理、暂停、保留待付款、已过期不授予 Plus。使用时检查，复查窗口为 5 分钟，过期时主动向 Google 重新确认续期。尚未接入 RTDN，不承诺实时退款同步。商品启用前需完成 Play 真实测试轨道验证。
- 登录设备触发过多请求时有短时保护。开放公网注册时使用共享限速，面向大规模用户前需评估注册滥用、账户找回、反刷策略与一台服务器的容量。

### Android 接口

| 路径后缀 | 说明 |
|---|---|
| `register`、`login` | 用户名和密码。已启用订阅控制时支持普通用户直连专用账户源，已有私有配置时附带真实设备授权。 |
| `access` | 验证当前设备凭证，返回是否适用免付费。 |
| `me`、`verify` | 查询账户及订阅状态、验证 Play 购买凭证。 |
| `cards`、`save`、`remove` | 个人双语卡片。保存需会员或设备豁免。过期后仍可读和删除已有数据。服务端用主密钥加密卡片内容，最多 100 张，按账号去重。 |
| `logout`、`delete-account` | 注销当前会话，或验证密码后删除用户、会话、云卡片和购买关联，撤销虚拟设备。Google Play 自动续订应由用户先在商店取消。 |

Android 为登录请求限定预设 HTTPS 根地址，普通用户的账户服务地址在构建时使用 `LUMO_ACCOUNT_ORIGIN` 注入。手动配置网关时使用该网关的地址，登录前应确认界面显示的服务器可信。专属会话头限定于固定路由。云端记录、凭证与备份需按隐私政策执行保留和销毁。

操作指南见 [Google Play 订阅与发布](../docs/Google-Play-订阅与发布指南.md)。本次验收和限制见 [1.4 测试记录](../docs/Lumo-1.4-变更与验收.md)。
