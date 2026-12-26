# Lumo 私有 API 网关（第一阶段）

面向个人 1 vCPU / 1 GB RAM / 25 GB 磁盘 VPS 设计：单个 Go 进程、内嵌 SQLite、无外置数据库、无额外容器或监控系统。原有手机代理保持独立。**此组件仅鉴权及转发 AI 请求；并不运行推理模型。**

## 第一阶段能力与边界

- 手机仅持有设备专用访问令牌（256-bit 随机、数据库只保存 SHA-256），真实厂商 API key 在 VPS 用 AES-256-GCM 加密保存。管理员可轮换厂商密钥、撤销设备令牌、限制供应商和模型；撤销影响新请求，不强制中断已经获得许可的流。
- 服务仅监听 `127.0.0.1:8787`，要求独立 HTTPS 反向代理（或受信任私网 HTTPS 入口）；不抢占现有手机代理端口，不直接绑定公网。
- 支持独立 OpenAI 官方供应商及 OpenAI 兼容文本、视觉、图片生成、Responses，以及 Gemini 原生 Interactions（含 SSE 原样流式传输、模型目录过滤）。Gemini 的客户端 `/v1` 和 `/v1beta` 均映射到管理员配置的实际 API 根地址，不擅自更改 Google API 版本。
- **免费模型也可独立纳入私有网关。** 免费线路固定使用官方 Kilo 匿名地址，不配置任何上游密钥；目录仅返回明确标为免费且所有已知价格为零的条目，实际推理前重查价格，禁止客户端指定备用模型、付费插件或路由。IP 免费额度受上游限制，部分试用模型可能记录内容，请勿提交机密信息。详见 [Kilo 鉴权](https://kilo.ai/docs/gateway/authentication) 与 [用量计费](https://kilo.ai/docs/gateway/usage-and-billing)。私有部署不改变上游规则，不绕过额度。
- **语音分阶段迁移。** 目前独立豆包语音 TTS/ASR 已实现，实时语音对话与同传仍不开放。 现有 App 的免费、直连、语音能力按客户端实际模式保留。私有网关模式不应自动回退直连，以免意外泄露客户端厂家密钥。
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
# speech-set --capabilities tts,asr
# 为已有未按模型细分权限的设备授予语音，不旋转令牌：
sudo -u lumo-gateway /usr/local/bin/lumo-gateway device-grant-speech --id phone-1
sudo -u lumo-gateway /usr/local/bin/lumo-gateway speech-usage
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
| speech | /providers/speech/v1 | GET /status（授权状态，不调用上游）, POST /tts（HTTP 音频流），GET /asr（WebSocket 语音输入） |
| health | /healthz | GET，仅返回最小存活状态，不检查上游 |

## 运行与验收

```sh
sudo systemctl status lumo-gateway
sudo systemctl show lumo-gateway -p MemoryCurrent -p MemoryPeak -p CPUUsageNSec
sudo journalctl -u lumo-gateway -n 30 --no-pager
```

资源监控使用 Vultr Usage Graphs；无需 Grafana Cloud。先用真实 VPS 在空闲/已有代理峰值下测量基础内存与 1、2 路并发，以及大图片；低于硬上限、现有代理延时正常才扩大使用。若需停止网关，`sudo systemctl stop lumo-gateway`；调试阶段可先取消网关的单独入口配置，保留加密状态数据，不影响既有代理。避免删除 master.key。第二阶段实时语音应独立评估 WebSocket、资源及中断恢复；此版本不宣称支持。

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

阶段 A 的合成自测验证授权、限额、帧协议、拒绝不支持参数和终止响应。实际云端 TTS/ASR 必须在用户保存语音凭证后使用短句合成及独立测试音频按最小额度实测。真机文字/免费功能与原代理稳定性先验收，不要自动回退直连或打开同传/全双工路由。
