# 语光 · Lumo

<img src="docs/screenshots/app-icon.png" width="88" align="right" alt="语光图标">

Android 上的 AI 助手：和 DeepSeek、豆包（火山方舟）对话，做文字翻译与同声传译，还能直接和豆包**实时语音聊天**。三条主线共用一套本地加密的密钥即可开始。

`Android 7.0+` · `Kotlin 2.4` · `Jetpack Compose` · `Material 3` · `MITNC-1.0`

- 包名：`com.yuguang.lumo`
- 版本：`1.5.1 (versionCode 7)`

---

## 1.5.1 连续问答流式显示

- 普通聊天发送追问、修改旧问题或重试时，生成中的回答现在立即进入当前分支。收到首段就显示，不需要等到全部生成完。停止时保留已生成文字。详情见[对话阅读与追问](docs/对话阅读与追问.md)。
- [1.5.1 升级与验证记录](docs/Lumo-1.5.1-验证记录.md)包含连续追问、重试、取消及 OPPO 同包名换签的数据核对结果。

## 1.5 对话整理、双语接话与性能改进

- 首页「管理」支持按空白、未更新时间、置顶、图片和关键词筛选。可以批量置顶、归档、移到最近删除，再按需恢复。普通全选保护置顶，永久删除要再次确认。长列表可在紧凑与详情间切换。
- 聊天消息可以「问这段」或「帮我回」。翻译和通话回看也能把选定原话交给回复编辑器。用户选好意图才生成，不自动代发。手改英文后收起旧回看，出示时只显示一句。
- 文字翻译在输入法确认后再预览。适用的短句等待从 600 毫秒缩短为 250 毫秒。相同在途请求复用，翻译记录可搜索后批量管理。
- 通话回看、打断和同一次通话的追加保存已改进。外观界面可以用本机示例预览实际主题与明暗，提供一步撤销。
- [使用和升级注意事项](docs/Lumo-1.5-批量管理与双语接话.md) · [验证记录与限制](docs/Lumo-1.5-验证记录.md) · [对话](docs/对话阅读与追问.md) · [翻译](docs/翻译输入与性能.md) · [语音](docs/语音交互与性能.md) · [外观](docs/外观预览与主题切换.md)

### Android 签名

日常调试保留默认签名。准备上传 Google Play 时，按[签名配置与上传前核对](docs/Google-Play-订阅与发布指南.md#三先建立内部测试版本)准备仓库外的上传密钥，使用 `-PlumoSigning=release` 构建签名 AAB。仅在受控本地测试时用 `-PlumoSigning=shared` 明确让 Debug 和 Release 同签。Play 最终下发的 APK 采用应用签名证书。已安装的 OPPO 测试版通过签名轮换保留原有数据，普通共用签名构建不会自动附加轮换证明。

## 1.4 账户、会员与双语卡片

- 入口在首页「我 → 账户与卡片」和「设置 → 账户与双语卡片」。启用账户服务的构建支持普通用户注册、登录、退出和密码确认删除账号。会员中心提供 Google Play 月度订阅、恢复购买、订阅管理。商品为 `lumo_plus`，基础方案为 `monthly`，实际售价由 Play 返回。发布前需配置商家支付资料、商品、服务端验单和许可测试。
- 普通账号登录后使用独立短期会话。服务端按设备与订阅授权决定网关访问范围。免费用户可使用已开放的免费线路和本机学习卡；Plus 在服务器允许的范围内开放 DeepSeek、豆包及云语音，并可手动同步最多 100 张卡片。云语音开关仍需用户主动启用。运营方可在服务端固定一枚现有设备令牌免付费，服务端保留它原有的能力范围。详见[账号与授权机制](gateway/README.md#账户与-google-play-订阅)。
- 本机练习卡来自已有翻译记录。可以先听再翻面、逐张练习，或手动选择「同步本张」。云卡片只发送选中的原文、译文和目标语言。账号退出后清空当前页面的云端状态。本机记录继续保留。
- 通过 Gradle 属性 `-PLUMO_ACCOUNT_ORIGIN=https://你的服务域名` 指定公开账户服务根地址。只填写 HTTPS 根地址，设备令牌、服务账号文件和上传密钥均应在客户端源码外管理。留空时可在已配置的私有网关使用账户功能。
- [Google Play 订阅与发布操作指南](docs/Google-Play-订阅与发布指南.md) · [1.4 变更与真机验收](docs/Lumo-1.4-变更与验收.md)

## 私有 API 网关（可选）

如果希望真实供应商 API 密钥只留在自己的服务器，可在现有 VPS 上运行轻量 Go 网关（SQLite，不需要独立数据库服务）。详见 [网关部署与管理说明](gateway/README.md)。

- **服务端**：新供应商自动填官方 HTTPS API 地址、默认全部模型，可改为明确白名单；密钥在本地加密存储，按设备发放、轮换和撤销访问令牌。配置请求频率、单日请求量和并发限制；精确的金额限额仍需在上游供应商处设置。
- **免费模型**：私有网关模式下，新增独立 FREE 线路，VPS 通过官方 Kilo 匿名目录动态管理明确免费且全项目价格为零的模型；每次推理前重新检查，不携带上游密钥、不自动切换付费模型。设备须有 free 权限，原设备可授权而无需更换令牌。用量按供应商统计，免费额度仍按 VPS 出口 IP 受上游限制；部分免费或试用模型可能记录请求，勿提交敏感内容。
- **Android**：在设置中启用私有网关模式，填写网关 HTTPS 地址和设备令牌；原有直连模式仍可显式切换。网关模式不会在连接失败后自动使用其他公共 AI 服务；确认配置可用后，可选择清除手机已保存的旧直连密钥。
- **第一阶段**：DeepSeek、Gemini 原生 Interactions（含 SSE、工具调用及生图）、豆包文字与生图、OpenAI 官方原生 Responses（文字、视觉、流式与函数工具，默认不保存供应商侧响应状态）及选定的 OpenAI 兼容服务。OpenAI 官方仍可独立直连，使用 API 密钥与账户实际授权的模型；独立 OpenAI 生图和实时音频未接入。独立 MCP 工具等经授权的访问不属于推理网关。
- **第二阶段（语音网关）**：管理员可配置独立豆包语音凭证，明确开通 TTS（朗读）、ASR（录音转写）、AST（同声传译）或端到端实时语音对话；手机需显式启用网关语音，沿用原设备令牌，按服务端各能力授权显示，不会自动回退到直连或使用付费语音替代免费语音。四类语音共用全局 1 路会话，与文字并发分开。朗读增加约 850 ms 设备预缓冲，欠载时自适应最高约 1200 ms，正常播放等待 PCM 尾音结束，停止时立即取消。详见 [语音配置与限额](gateway/README.md)。
- **隐私**：聊天、记忆等本机数据库不会因启用网关而搬迁，但发送给模型的内容会经 VPS 到上游；网关不持久化对话正文/图片，统计请求次数和数据量。上游提供商仍有各自的数据和计费政策。
- **部署**：先运行只读 `gateway/deploy/preflight.sh` 检查 VPS 余量、监听端口与代理服务，再选择 HTTPS 入口。默认网关绑定回环地址；不要覆盖正在使用的代理端口或直接暴露 HTTP。请勿把真实密钥写到 Git、命令行参数、截图或 APK 中。

---

## 界面预览

| 对话首页 | 聊天 | 翻译 |
|---|---|---|
| <img src="docs/screenshots/home.webp" width="240"> | <img src="docs/screenshots/chat.webp" width="240"> | <img src="docs/screenshots/translate.webp" width="240"> |

| 实时语音（浅色） | 实时语音（深色） | 设置 |
|---|---|---|
| <img src="docs/screenshots/voice-light.webp" width="240"> | <img src="docs/screenshots/voice-dark.webp" width="240"> | <img src="docs/screenshots/settings.webp" width="240"> |

| 外观 · 山水画廊 | 首次引导 |
|---|---|
| <img src="docs/screenshots/appearance.webp" width="240"> | <img src="docs/screenshots/onboarding.webp" width="240"> |

底部三个 Tab：**对话 / 翻译 / 语音**，右上角头像进入设置。每一页都挂一幅公版古画作背景
（克利夫兰艺术博物馆 CC0，8 幅山水，日/夜各一套），正文落在磨砂宣纸上；动作只有墨、印、云三种语言。
视觉与动效的完整说明见 [docs/UI-REDESIGN.md](docs/UI-REDESIGN.md)。

### 应用图标

<img src="docs/screenshots/app-icon-states.png" width="520">

宣纸底上落一枚朱砂方印，印白是宋体的「光」，界格一道细边——与首页左上角的「語光」印同构，
放大到 512 是印，缩到 48dp 仍读得出字。方形、圆形、以及 Android 13+ 的主题图标（单色层）
都出自同一个 [tools/build_icon.py](tools/build_icon.py)，改一个参数就能重出全套。

---

## 架构与流程图

六张交互图都可以在浏览器里缩放、拖动并查看节点详情；也可以从 [图集索引](https://devwangxiaogang.github.io/Lumo/diagrams/) 进入。

| 图 | 说明 |
|---|---|
| <a href="https://devwangxiaogang.github.io/Lumo/diagrams/lumo-architecture.html"><img src="docs/diagrams/preview/lumo-architecture.png" width="900" alt="语光 Lumo Android 应用整体架构图"></a> | 整体架构：Compose 界面 → ViewModel → 档位路由（PAID 豆包 / FREE 全链路免费）→ 仓库 → Room v5 与两套云端，含设备内、系统能力与云端三个边界。 |
| <a href="https://devwangxiaogang.github.io/Lumo/diagrams/lumo-chat-sse.html"><img src="docs/diagrams/preview/lumo-chat-sse.png" width="900" alt="语光 Lumo 一次 AI 对话请求的时序图"></a> | 对话时序：从输入到 SSE 增量回包、消息落库、思考折叠与生图工具回环的完整往返。 |
| <a href="https://devwangxiaogang.github.io/Lumo/diagrams/lumo-realtime-voice.html"><img src="docs/diagrams/preview/lumo-realtime-voice.png" width="900" alt="语光 Lumo 实时语音一次会话的时序图"></a> | 此图为 `f3fa957` 的直连语音时序。当前网关行为与打断处理见 [1.4 实时语音时序](docs/Lumo-1.4-实时语音连续问答.md#一次问答的过程)。 |
| <a href="https://devwangxiaogang.github.io/Lumo/diagrams/lumo-voice-states.html"><img src="docs/diagrams/preview/lumo-voice-states.png" width="900" alt="语光 Lumo 实时语音会话状态机图"></a> | 历史状态图以 `f3fa957` 为准。当前版本的 [等待、打断与重拨](docs/Lumo-1.4-实时语音连续问答.md#等待打断与重拨) 包含网关模式。 |
| <a href="https://devwangxiaogang.github.io/Lumo/diagrams/lumo-local-data.html"><img src="docs/diagrams/preview/lumo-local-data.png" width="900" alt="语光 Lumo 本地数据流图"></a> | 本地数据流：用户输入 → Room / 媒体文件 / 加密偏好 / 模型目录缓存 → 界面与备份。 |
| <a href="https://devwangxiaogang.github.io/Lumo/diagrams/lumo-startup-keys.html"><img src="docs/diagrams/preview/lumo-startup-keys.png" width="900" alt="语光 Lumo 启动与密钥配置流程图"></a> | 启动与密钥：冷启动的初始化顺序、密钥读取与首次配置引导的分支。 |

---

## GitNexus 代码图谱

使用 GitNexus 分析类、函数、调用关系、依赖注入与静态执行链路。查看 [图谱说明与模块依赖图](docs/gitnexus/README.md)，或下载 [全量 JSON](docs/gitnexus/code-graph.json)、[GraphML](docs/gitnexus/code-graph.graphml) 和 [Mermaid 模块图](docs/gitnexus/modules.mmd)。GraphML 可导入 Gephi、Cytoscape、yEd 等工具。

当前索引（1.1）：**4283 节点、7759 条关系、110 个聚类、321 条静态执行流**，覆盖 21 个 Kotlin 包与 75 条跨包依赖。本轮新增的 `data/remote/free`（免费链路）、`data/audio`（MP3 解码）、`ui/components`（档位徽章）已计入模块图。

### 启动本机浏览服务

需要 Node.js / npm 和 GitNexus CLI。本次图谱使用 GitNexus **1.6.12** 生成。以下命令均在项目根目录执行，适用于 PowerShell；`npx` 会优先使用已安装的 GitNexus，未安装时可能提示下载。

首次使用或修改代码后，先建立或更新索引：

```powershell
npx gitnexus analyze . --index-only --name Lumo
```

索引完成后启动浏览服务：

```powershell
npx gitnexus serve --host 127.0.0.1 --port 4747
```

保持终端运行，在浏览器打开 **[本机 GitNexus](http://127.0.0.1:4747/)**，从仓库列表中选择 **Lumo**，即可搜索符号、查看依赖和执行链路。已有索引时可直接启动服务，无需每次重新分析。

- `127.0.0.1` 仅供当前电脑访问；本机链接需要先启动服务。
- 在运行服务的终端按 **Ctrl+C** 停止服务。
- 若提示 `4747` 端口被占用，先打开上述地址检查是否已有 GitNexus 服务；也可改用 `--port 4748`，并访问对应端口。
- 本地索引位于 `.gitnexus/`，已加入 Git 忽略规则；新克隆项目后需要重新建立索引。

### 更新导出文件

更新索引并启动本机服务后，在另一个终端的项目根目录执行：

```powershell
node docs/gitnexus/export-graph.mjs
```

脚本会更新 `docs/gitnexus/` 中的图谱说明、JSON、GraphML 和 Mermaid 文件。若服务使用其他端口，可指定地址：

```powershell
node docs/gitnexus/export-graph.mjs http://127.0.0.1:4748
```

图谱来自静态分析，Hilt/Room 生成代码、动态分派、Compose 回调和外部 SDK 的关系可能无法完整解析；执行链路不是运行时追踪结果，缺少连线不能证明不存在依赖。

---

## 功能

### AI 对话

- 多段对话保存在本机（Room），首页支持搜索、置顶、长按重命名 / 删除。
- 首页四张艺术卡（新对话 / 翻译 / 语音 / 擂台）按屏宽等分一屏放全，不再有横滑露半个的情况；会话行用列表自带的插入动画，滚动时不会再出现「滑一下有几条空着」的逐条淡入。
- 流式回复；助手消息可展开思考过程，支持轻量 Markdown（代码块、列表、链接），可长按复制整段消息。
- 顶栏可编辑**助手人设**（系统提示词），内置预设或自定义，保存后从下一条消息生效。
- 模型按服务商分组选择，可从服务商**拉取最新模型目录**（本地缓存约 24 小时）；目录外模型 ID 可手动填写。
- 同一对话中途不换服务商；换模型只影响下一条消息。新建对话沿用最近一次成功发送的模型。
- 消息操作：复制、朗读、重试；快捷追问（再简单点 / 举个例子 / 继续）；新消息自动滚动跟随。
- 每条助手消息可查看 token 用量，会话级用量面板显示输入/输出/合计与估算费用（免费档恒 ¥0.00）。
- 免费档对话可切换「深度思考」；免费池的思考与正文共享输出额度，默认关闭。
- 会话可导出为 Markdown 或单文件 HTML（图片内联，浏览器可直接打印成 PDF）。
- **分享入口**：任意 App 分享文字/图片，或在选中文字后用「语光」处理，都会新建会话并预填内容（不会自动发送）。
- **全文检索**：搜索框同时检索标题与消息正文；中文走子串匹配、英文走 FTS 索引并高亮片段，点结果直接进会话。
- **长期记忆**（默认关闭）：开启后助手在对话结束时提炼你的偏好与事实存到本机，后续对话自动参考。
- **本地工具**（收费档）：模型可调用 `get_time` / `calculate` / `fetch_url`（含 SSRF 防护）/ `search_my_chats`，每轮最多 3 次。
- **边生成边朗读**（1.2）：回复还在流式输出时就按句朗读，不必等整段结束；设置 → 语音与朗读、对话顶栏菜单均可开关，默认关闭。
- **斜杠指令**（1.2）：输入 `/draw`、`/translate`、`/summary`、`/model`、`/voice`、`/new`、`/help`（支持中文别名）在客户端直接执行，不消耗额度；输入 `/` 即出现指令面板。
- **图片文字翻译**（1.2）：翻译页「图片」标签选一张菜单 / 路牌 / 说明书，逐行给出原文与译文，可复制、可朗读，结果写入翻译记录。

#### 识图与生图

- **发图识图**：最多 4 张，随文字发给支持视觉的模型；气泡内可点开大图。
- **AI 生图**：统一走豆包 **Seedream**（`/images/generations`），需要豆包方舟 Key（即使当前对话用 DeepSeek）。
  - 画笔画图模式：描述画面后发送，可附参考图做图生图；
  - 或输入明确画图意图（如「画一张…」）；
  - 豆包对话还会挂 `generate_image` 工具，由客户端执行并回显。
- 较新的用户附图会随上下文重放，更早的附图只保留文字，控制请求体大小。

### AI 翻译

同声翻译与文字翻译分开，记录各自保存。

- **文字翻译**：Seed Translation；输入或录音后自动翻译，也可点「翻译」立即翻译并写入记录。译文可复制、朗读；记录可回填编辑区。
- 听写输入支持按住说话、松开结束，并按文字脚本自动匹配源语言；与目标语相同则自动切换到中↔英另一侧。
- **同声翻译**：边说边出原文和译文，并由同传服务朗读译文；播放时麦克风不再回送播放声，避免重复翻译。
- 进行中不能切页或改语种；系统返回会先结束同传。
- **翻译记录**：按今天 / 昨天 / 日期分组，超过 6 条可搜索原文或译文；支持查看全文、复制、朗读、删除（删除前确认）。
- 错误提示已中文化（网络、鉴权、额度、模型不可用等）。

### 实时语音对话（Seeduplex）

- 接入豆包**端到端实时语音** `wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue`，豆包直接语音回答，无需先识别再合成。
- **按住说话，松手听回答**。播报中再次按住可以打断。松手后显示等待状态，短回复收完即可播放，长回复分段播放。对方提前回答时等松手后再播，避免手机收进自己的声音。
- **漏听补识别**。私有网关用户可在待机时打开语音设置启用，其他设备默认关闭。实时通话漏听后，网关复用最近一句录音转写一次，应用用已授权的豆包或 DeepSeek 生成回答，再由原通话播出。每句最长 12 秒，每通最多 6 次。补转写与文本问答可能额外计费，正常回答不触发补识别。
- 如果这一句没有被听清，可以在原通话中再按一次。没有收到回答、长时间无进展、录音不可用和音频输出失败会给出不同提示。手势取消、切到后台或退出页面时停止这一轮录音。详见[实时语音连续问答与 OPPO 真机验收](docs/Lumo-1.4-实时语音连续问答.md)。
- **边听边看**。待机时可以切换角色、音色或先写下问题。开始、收音和回看时主按钮留在同一位置。说话时波形随声音变化，文字出现后自动让出空间。通话中的光球、状态和计时收进顶部，存为对话、摄像头、语音设置和结束键留在同一行。声音、语速和当前线路的详情在语音设置中。存为对话不会打断当前通话。挂断后可继续回看文字，点“查看记录”打开已保存的聊天。
- 问题和回答按时间交替显示。点底部 **Aa** 切换字号，长按气泡复制该条消息。向上翻看旧内容时，新回答不会抢走阅读位置。点“回到最新”继续跟读。左下角键盘按钮切换文字输入。
- **音色 / 语速热切换**：会话中修改通过 `session.update` 立即生效，不重连。
- **连接失败**。私有网关模式会显示原因并停在原入口，保留已有凭证。只有直连模式会在实时语音未开通、超时或断开时切到「识别 → 对话 → 朗读」，页面会显示当前链路。
- 底部导航是 Tab 语义：无返回箭头；系统返回键在通话中先挂断，未通话时离开语音 Tab。

### 朗读

- 对话、翻译与翻译记录可选择**豆包语音**或**本机朗读**；豆包语音可选女声 / 男声。
- 同声翻译的音色单独设置，不走全局朗读设置。
- 豆包朗读失败时，可对这一次改用本机朗读。

- 短句在当前应用进程按网关配置版本、音色和文字匹配最近完整音频，最多 8 条或 2 MiB，90 秒内可复用。实际云合成由点击触发，自动翻译仅预查能力。对端支持时，60 字符以内可协商单个 MP3 响应；完整短句优先一次装入播放器，长文按流式路径播放。
- 文字翻译在本页短时复用近期成功结果。缓存按原文、语言方向、模型、档位和网关版本隔离。切换输入时取消过期请求；模型目录按服务商独立排队，网关模式同时最多加载两份。断网或权限变更后的检查可以重新发起。

### 主题与外观

从「我 → 设置 → 主题」选择跟随系统、浅色或深色。切换后立即应用，退出重进保留选择。三套皮肤共用同一份导航结构和明暗设置。

- **纯净苹果**使用纯色背景、分组卡片与胶囊导航。主题预览用颜色样本，隐藏没有效果的背景选择与每日换景。
- **山水**提供八幅古画，**弧光学院**提供八幅幻境。可以选常驻场景或随页面变化，开启每日换景。
- 关闭「行云流水」减少切页、波形和光球动画。语音待机时停止持续驱动光球。图标按启动器的缓存策略刷新，纯净苹果和山水沿用同一桌面入口。

### 数据、备份与隐私

- 会话、消息、图片附件、翻译记录保存在本机 Room 数据库。
- 会话备份：导出 ZIP（含图片）、导入恢复；数据库迁移版本 v2 → v3 → v4 → v5 → v6。
- **迁移不再静默清库**：未覆盖的迁移路径或「库比代码新」（降级安装）会把旧库整组留档为 `ai_chat.db.unsupported-<时间戳>` / `ai_chat.db.failed-<时间戳>`，再建空库，并在「设置 → 数据」里给出留档路径。已移除 `fallbackToDestructiveMigration`。
- **导入是校验 → 临时文件 → 单事务**：单 entry ≤ 8 MB、索引 ≤ 16 MB、总解压 ≤ 256 MB、条目 ≤ 5000；版本号必须不高于当前；图片先进缓存目录，校验通过才搬进 `chat_media`，写库包在一个事务里，失败整体回滚并清理本次媒体。
- API Key 使用 Android Keystore 加密保存在本机，不写入源码、不上传第三方。**加密不可用时只保留在内存**（本次运行有效、退出即失），设置页会明确提示；不再退回明文偏好。
- 权限：`INTERNET`、`RECORD_AUDIO`；选图使用系统照片选择器，无需存储权限。

### 首次引导

首次启动进入引导页，可填写三个密钥（也可先跳过，稍后在设置里填写）；引导完成后不再出现。

---

## 免费链路（直连模式）

设置 → 语音与朗读 → **免费链路** 一档，是 1.1 新增的第二套完整实现：对话、翻译、朗读、识别、同传全部走公开免费接口，不需要任何 Key。收费档（豆包 / 方舟）行为与 1.0 完全一致，两套用档位卡 + 顶栏「免费」胶囊明确区分。

| 能力 | 免费实现 | 边界 |
|---|---|---|
| 对话 | Kilo 公共免费池 `https://ai-gateway.kilo.ai/api/v1` | 10 个实测可用模型（2026-11 逐个验证，见 [免费模型实测](docs/FREE-MODELS.md)）；429 / 模型下线自动降级到下一个；思考默认关闭 |
| 文字翻译 | 免费池大模型直译 → MyMemory 兜底 | 仅 中/英/日/韩/俄 |
| 朗读 | 百度 `gettts` → 有道 `dictvoice` → 本机 TTS | 仅 5 语种；单块 ≤400 字；MP3 本地解码 |
| 语音识别 | 系统识别器 → 免费池 omni 模型（`input_audio`） | **试验级**，准确率明显低于豆包 |
| 同传 | VAD 分段 → 识别 → 翻译 → 朗读 流水线 | 约 3–9 秒延迟，非端到端实时 |
| 语音对话 | 逐轮「按住说话 → 识别 → 对话 → 朗读」 | 无 Seeduplex 级实时 |
| 生图 / 复刻原声 | 不支持 | 界面置灰并说明 |

**注意**：上表是显式直连模式下的免费语音和对话实现，匿名免费额度由上游按 IP 限制，请求可能被记录，请勿发送敏感内容。启用私有网关后，免费对话从 VPS 读取授权目录，不使用手机端静态目录或自动付费回退；免费云语音暂未迁移；独立授权的豆包付费 TTS、ASR、同传和端到端实时语音使用网关语音开关及各能力授权，不自动切换计费线路。

### 一键自检

设置 → 语音与朗读 → 免费链路 → **自检免费链路**：依次探测「对话模型 / 翻译 / 朗读」三个部件，再逐个探测免费池里的模型（降级链、视觉链与默认模型），各自显示 ✓/✕ 与耗时。目的是在一处看完哪一环不通，而不是逐页试错。

### 模型健康（失败冷却）

免费池的可用性变化比发版快，所以失败会自己记录：某个模型失败一次后，24 小时内请求优先走别的模型，成功一次立即解除。设置页的「模型健康」卡片列出当前被跳过的模型与原因，并可一键清空。全部模型都在冷却时会退回原链，功能不会因此「静默失效」。

### 免费模型清单

免费池逐个体测的结果、剔除原因与替代建议记录在 [docs/FREE-MODELS.md](docs/FREE-MODELS.md)。默认模型已从自动路由换成实测最快的 `nvidia/nemotron-3.5-lightning:free`；`kilo-auto/free` 因匿名额度（每 IP 200 次/小时）常年 429，退到降级链末尾。

### 多模型擂台（1.3）

- 对话首页快捷入口进「擂台」：同一个问题，两个模型并排流式作答。
- 每栏实时显示**首字延迟 / 输出 token / 估算费用**，思考过程可展开；两栏合计 token 显示在标题下。
- 可投「A 更好 / 平局 / B 更好」，投票随历史保存；历史保留最近 50 局，长按删除。
- 单侧失败只影响该栏；停止后已出字的一侧仍可回看。

### 会话分支（1.3）

- 长按**用户消息** →「编辑并分支」：从那条消息的父节点长出新分支，原回答完整保留。
- 助手消息重试也不再删旧回复：同一父节点下的多条回复用 `‹ 2/3 ›` 切换器来回切换，历史随分支变化。
- 导出 Markdown / HTML 只导出当前激活分支；ZIP 备份保留整棵消息树。

### 用量洞察与自动标题（1.3）

- 设置 → 数据 →「用量统计」：总 token、估算费用、会话数，近 14 天堆叠柱状图与按模型排行；免费档恒 ¥0.00。
- **AI 自动标题**：首轮回复结束后异步生成 6–12 字标题，替换「首条消息截断」；设置 → 语音与朗读可关闭。

### 面对面双向同传（1.3 → 1.4 重做）

- 翻译页「面对面」：手机放桌上，上方「对方」大卡、中间朱砂圆印麦克风、下方「我方」大卡；麦克风开着时屏幕不会熄灭。
- **引擎与模型可见**：顶部一行写着这次用的是「豆包同声传译 2.0」还是「免费链路」，点开是明细——
  收费档列端到端 AST（`volc.service_type.10053`）与音色；免费档列「语音识别 / 翻译链 / 朗读」三段各自的后端
  （翻译链是 `nemotron-3.5-lightning` → `dots-3-note-preview` → `particle-1`，按顺序取首个可用）与 3–9 秒延迟。
- 每句话按语言自动归到一侧，译文放大显示，可朗读、可复制；未定稿的句子不再显示「…」，
  而是按缺口显示「识别中 / 翻译中」+ 呼吸墨点，免费档同时标出预计延迟。
- 中间一排：麦克风 + 状态 + 记录入口；底部「本次共 N 句 · 查看全部」打开**本次对话**面板（逐句朗读 / 复制 / 清空）。
- 交换方向不再丢句：正在听的那半句会先按旧方向定格，再重启流；结束时按侧各存一条翻译记录（历史里标为「面对面」）。
- 性能（同一段 20 秒实时会话实测）：`dumpsys gfxinfo` 1143 帧 / 掉帧 2 帧（0.17%），GPU 中位 6 ms。
  为此把 PCM 音频块从 `withMutableSnapshot` 里摘出去（每秒约 50 次快照只为丢给播放器），
  并让免费链路的朗读与下一段识别并行（原来合成一段要 1–2 秒、串在主循环里把整条链路往后推）。

### 功能提案与路线图

后续想法（MCP 客户端、本地知识库、桌面小组件等）与取舍记录在 [docs/FEATURES.md](docs/FEATURES.md)。
1.3 的设计稿与验收记录见 [docs/V1.3_PLAN.md](docs/V1.3_PLAN.md) 与 [docs/V1.3_REPORT.md](docs/V1.3_REPORT.md)。

### 关于本地免费模型插件

免费对话车道的能力边界参考了本机 `dsh-our-free-model` 插件（v2.8.3）的免费车道事实：Kilo 网关地址、`isFree` 清单过滤、`reasoning.enabled` 思考开关、`stream_options.include_usage` 用量帧、正文增量前降级的 fallback 语义。未移植其 OpenCode Zen 车道——那条链路要求铸造 session / project id 并重写整段官方系统提示与工具名，实测直连 429，耦合过重；同类需求用「自定义端点」覆盖。

### 自定义端点

设置 → 账户与密钥 → **自定义端点** 可填任意 OpenAI 兼容 Base URL（例如同网段的桌面端转发口 `http://192.168.1.10:18899/v1`）。Key 可选，回环与私有网段允许明文 HTTP。

---

## 服务商与密钥

| 服务商 | 默认地址 | 用途 |
|---|---|---|
| DeepSeek | `https://api.deepseek.com` | 对话（DeepSeek 模型），部分模型支持识图 |
| 豆包（火山方舟） | `https://ark.cn-beijing.volces.com/api/v3` | 对话、模型目录、Seed Translation、Seedream 生图 |
| 豆包语音 | 豆包语音控制台 | 语音识别、同声传译、朗读、实时语音对话（Seeduplex） |
| 免费模型 | `https://ai-gateway.kilo.ai/api/v1` | 免密钥对话（10 个实测可用模型） |
| 自定义端点 | 自填 | 任意 OpenAI 兼容服务 |

- 豆包语音支持新版 `X-Api-Key`，也兼容旧版 **AppID + Access Token** 鉴权（朗读 / 同传 / 识别）。
- 实时语音对话（Seeduplex）优先用 `X-Api-Key`；只有没填 API Key 时才走旧版 AppID + Access Token（`X-Api-App-ID` / `X-Api-Access-Key` / `X-Api-Resource-Id: volc.speech.dialog`）。
- 端到端语音需要开通 Seeduplex。直连等待建连最多 10 秒，私有网关最多 20 秒。直连失败可进入分步对话，网关失败会提示检查原线路。
- 免费模型与自定义端点不校验 Key；没有任何密钥时，新建对话默认用 `FREE/kilo-auto/free`。

---

## 快速开始

### 环境

- Android 7.0（API 24）及以上
- JDK 17
- Android SDK：`compileSdk` / `targetSdk` 37
- 构建链：AGP 9.4、Gradle 9.6、Kotlin 2.4.10、Compose BOM 2026.09.00

### 构建与安装

```bash
./gradlew :app:assembleDebug        # Windows 使用 gradlew.bat
./gradlew :app:testDebugUnitTest    # 单元测试
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

在 `local.properties` 中配置本机 SDK 路径；首次打开后按引导填写密钥，或进入「设置 → 账户与密钥」。

### 下载与运行

调试包输出在 `app/build/outputs/apk/debug/app-debug.apk`。没有配置密钥也可以浏览历史会话、翻译记录与设置，但发送消息与语音功能需要对应密钥。

---

## 架构与技术栈

单模块 MVVM：Compose UI + ViewModel + Repository，Hilt 注入，Room 本地存储，OkHttp + kotlinx.serialization 处理网络。

| 层 | 选型 |
|---|---|
| UI | Jetpack Compose、Material 3、Navigation Compose |
| 状态 | ViewModel + `StateFlow`，收藏 / 设置用 DataStore 式 StateFlow |
| 依赖注入 | Hilt 2.60 |
| 本地存储 | Room 2.8（含迁移与 schema 导出）、文件媒体存储 |
| 网络 | OkHttp 4.12（HTTP/SSE）、原生 WebSocket（Seeduplex） |
| 序列化 | kotlinx.serialization 1.9 |
| 其他 | 协程 1.10、Activity Compose 1.13、Lifecycle 2.11 |

### 目录结构

```
app/src/main/java/com/yuguang/lumo/
├── data/
│   ├── local/        # Room 数据库、DAO、迁移、媒体文件
│   ├── remote/       # DeepSeek / 方舟 / 豆包语音 / Seeduplex / SSE 解码
│   └── ...           # 仓库实现、备份、设置
├── domain/           # 领域模型与仓库接口
├── di/               # Hilt 模块
├── ui/
│   ├── chat/         # 对话页与流式渲染
│   ├── translate/    # 文字翻译、同传、翻译记录
│   ├── voice/        # 实时语音对话（光球页面）
│   ├── list/         # 对话首页
│   ├── settings/     # 设置与子页面
│   ├── onboarding/   # 首次引导
│   ├── shell/        # 底部导航与页面骨架
│   ├── theme/        # 设计令牌与主题
│   └── ...
└── MainActivity.kt
```

### 关键链路

- **对话**：`/chat/completions` SSE 流式返回，增量渲染；支持思考过程折叠。
- **实时语音**：WebSocket JSON 事件（`session.create` / `session.update` / `input_audio_buffer.append` / `commit` / `mute` / `unmute` / `speech_text_buffer.commit` / `response.cancel`），下行 base64 PCM 24k 播放，上行 16k 单声道每帧 20 毫秒。手机和私有网关双方协商成功后，每帧直接传输 640 字节原始 PCM。网关校验后还原供应商要求的 JSON。
- **语音识别 / 同传 / 朗读**：豆包语音 HTTP / WebSocket 接口。
- **生图**：Seedream `/images/generations`。

---

## 测试

1.5.1 的本地验证结果见[版本记录](docs/Lumo-1.5.1-验证记录.md)。

- JVM 单元测试通过 **461 项**，覆盖流式更新、分支投影、消息与附件、翻译代次、朗读和语音等逻辑。
- Android 17 隔离模拟器通过 **84 项**仪器测试，覆盖数据库迁移、备份还原、界面交互和中途停止。分段回归使用离线模型，不消耗真实账户额度。
- 数据库沿用版本 8。迁移测试以旧版表结构为起点，检查升级后的消息、索引、分支和整理状态。
- 使用 `:app:lintDebug` 检查安卓代码与资源。执行设备测试时，应只连接准备好测试数据的专用设备或模拟器。

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:connectedDebugAndroidTest   # 注意：会重装应用，先备份数据
```

### 持续集成

`.github/workflows/android.yml` 在推送到 `master` 或提交 PR 时执行单测、静态检查和 Debug 构建，并用独立模拟器执行仪器测试。`.github/workflows/pages.yml` 在 `master` 的文档发生变更时发布文档。

---

## 数据迁移说明

项目早期版本的包名是 `com.example.myapplication`，现已迁移到 `com.yuguang.lumo`。包名变化意味着应用身份变化：

- 旧版本的本地数据不会自动出现在新包中；
- 迁移方式：旧版本「设置 → 数据 → 导出会话」得到 ZIP → 安装新包 → 「导入会话」恢复；
- API Key 用 Android Keystore 加密且与应用身份绑定，**无法迁移**，需要在设置中重新填写。

---

## 已知限制

- 方舟与豆包语音能力取决于账号和设备授权。私有网关只使用已启用的线路。没有相应权限时，应用会给出提示。
- 同传与复刻原声的语言组合有限制：源语言或目标语言需包含中文或英文；复刻原声支持中、英、德、法、西、印尼、日、葡；粤语和上海话只能作为源语言。
- 同声翻译进行中不能切换页面或语种。
- 纯生图（Seedream）模型不会出现在对话模型选择列表中。

---

## 许可

[MIT + NO CLAUDE License（MITNC-1.0）](LICENSE) · [许可证迁移及第三方说明](docs/LICENSING.md)

Lumo 自有源码及文档改用 MITNC-1.0（源码可见许可，并非 OSI 认可的开源许可证），保留对 Anthropic 及其相关系统的授权排除。此前已按 MIT 发布的版本继续适用原许可；第三方依赖、素材、嵌入组件和各自许可声明保持不变。此许可是权利保留，不保证技术上阻止公开 GitHub 仓库被抓取。

---

# 语光 · Lumo (English)

An Android AI assistant: chat with DeepSeek and Doubao (Volcengine Ark), translate typed text and live speech, and talk to Doubao over **end-to-end realtime voice**. Everything runs from one set of locally encrypted API keys.

`Android 7.0+` · `Kotlin 2.4` · `Jetpack Compose` · `Material 3` · `MITNC-1.0`

- Package: `com.yuguang.lumo`
- Version: `1.2 (versionCode 3)`

## Preview

| Home | Chat | Translate |
|---|---|---|
| <img src="docs/screenshots/home.webp" width="240"> | <img src="docs/screenshots/chat.webp" width="240"> | <img src="docs/screenshots/translate.webp" width="240"> |

| Realtime voice (light) | Realtime voice (dark) | Settings |
|---|---|---|
| <img src="docs/screenshots/voice-light.webp" width="240"> | <img src="docs/screenshots/voice-dark.webp" width="240"> | <img src="docs/screenshots/settings.webp" width="240"> |

| Appearance · landscape gallery | First-run onboarding |
|---|---|
| <img src="docs/screenshots/appearance.webp" width="240"> | <img src="docs/screenshots/onboarding.webp" width="240"> |

Every screen sits on a public-domain Chinese landscape painting (Cleveland Museum of Art, CC0 —
8 scenes, day and night), with the content resting on frosted rice-paper glass. See
[docs/UI-REDESIGN.md](docs/UI-REDESIGN.md) for the palette, motion table and per-screen notes.

### App icon

<img src="docs/screenshots/app-icon-states.png" width="520">

A cinnabar seal pressed onto rice paper: the glyph is a Song-style 光, framed by a thin
seal border — the same mark as the 語光 seal in the app's top-left corner. Square, round and
the Android 13+ themed monochrome layer all come from one generator,
[tools/build_icon.py](tools/build_icon.py).

## Features

### Two skins, one design system

Settings → Appearance → Skin switches the whole app between two looks, and swaps the
launcher icon with it (both are persisted locally):

- **Ink & Landscape (Lumos)** — rice paper and Song/Yuan landscape paintings, vermilion seals,
  ink-line ornaments, drifting mist and ink-drop ripples.
- **Arcanum** — midnight blue and old gold: a procedurally generated magic campus (castle,
  candle-lit hall, forbidden forest, mirror lake, observatory, potion room, floating library,
  nebula), stardust, spark bursts and slowly turning rune rings.

Both skins share one component set, one motion vocabulary and the same contrast guard tests, so
switching never changes how the app behaves — only how it feels.

### Two tiers: paid (Doubao) and free

A **speech tier** switch keeps the two implementations apart. `PAID` is the 1.0 behaviour, unchanged, and needs Doubao/Ark keys. `FREE` runs the whole pipeline — chat, translation, speech, recognition, live interpretation — on public free endpoints with no key at all. The paid tier's UI is untouched; the free tier is marked with a tier card, a header badge, and inline capability notes.

| Capability | Free implementation | Limits |
|---|---|---|
| Chat | Kilo public free pool (`ai-gateway.kilo.ai`) | 10 models verified working (2026-11, see [free-model report](docs/FREE-MODELS.md)); falls back to the next model on 429 / model-removed before any answer text |
| Text translation | Free-pool LLM → MyMemory fallback | zh/en/ja/ko/ru only |
| Read-aloud | Baidu `gettts` → Youdao `dictvoice` → device TTS | 5 languages, ≤400 chars per chunk, MP3 decoded locally |
| Recognition | System recognizer → free-pool omni model (`input_audio`) | Experimental; noticeably less accurate than Doubao |
| Live interpretation | VAD segments → ASR → translate → TTS pipeline | ~3–9 s latency, not end-to-end realtime |
| Realtime voice | Turn-by-turn hold-to-talk instead of Seeduplex | No true realtime |
| Image generation / voice cloning | Not available | Disabled with an inline explanation |

The table describes the explicit direct mode. Public endpoints may rate-limit anonymous use by IP and may log content; do not send confidential information. In optional [private gateway mode](gateway/README.md), the VPS manages a separate FREE route via the official anonymous Kilo catalog, verifies zero prices before each inference, and never forwards to a paid model or attaches upstream account credentials. The phone shows only models authorized by the server, and an existing eligible device can receive FREE access without rotating its token. Usage is reported by provider; free upstream quotas and data policies still apply. Free cloud speech is not migrated. Separately authorized paid Doubao TTS, ASR, simultaneous interpretation (AST), and end-to-end realtime speech use the opt-in gateway speech switch, with no direct-mode or paid fallback. All four share a single voice slot independent of text. Read-aloud adds approximately 850 ms of device-side priming, adapts up to 1200 ms after underruns, and drains queued PCM before normal release.

### Chat

- Local conversations (Room) with search, pinning, long-press rename/delete.
- Four art cards (new chat / translate / voice / arena) share the screen width, so none of them is half-hidden; rows use the list's own insertion animation instead of a per-row fade, so scrolling never leaves blank rows.
- Streaming replies, expandable reasoning, light Markdown, message copy / read-aloud / retry.
- Editable assistant persona (system prompt), model picker grouped by provider with a refreshable model catalog.
- Vision input (up to 4 images) and image generation via Doubao Seedream (draw mode, explicit intent, or a `generate_image` tool call).
- Quick follow-up chips and auto-scroll to new messages.
- Per-message token usage and an estimated cost panel (free tier always ¥0.00).
- Deep-thinking toggle for free-tier conversations (reasoning shares the output budget there).
- Export a conversation as Markdown or a self-contained HTML file (images inlined, printable to PDF).
- Incoming share: `SEND` (text/images) and `PROCESS_TEXT` pre-fill a new chat or jump to Translate — never auto-sends.
- Full-text search across message bodies (FTS4 for Latin queries, LIKE for CJK), jumping straight to the conversation.
- Optional long-term memory: off by default; when enabled, the assistant distils durable preferences after a turn and references them later. All local.
- Local tool registry for paid-tier models: `get_time`, `calculate`, `fetch_url` (SSRF-guarded), `search_my_chats`, up to 3 rounds per turn.
- **Streaming read-aloud** (1.2): speaks the reply sentence by sentence while it is still streaming. Toggle in Settings → Voice, or from the chat overflow menu; off by default.
- **Slash commands** (1.2): `/draw`, `/translate`, `/summary`, `/model`, `/voice`, `/new`, `/help` (Chinese aliases included) run on the client and cost no tokens; typing `/` opens the palette.
- **Photo text translation** (1.2): pick a menu, sign or manual in the new Photo tab and get line-by-line source and translation, with copy and read-aloud; results are saved to translation records.

### Translation

- Seed Translation for text, Doubao simultaneous interpretation for live speech.
- Language-pair card, swap, automatic source-language matching from typed or recognized text.
- Translation records grouped by day with search, detail view, copy, read-aloud and delete.
- Microphone echo suppression while the interpreted speech is playing.

### Face to face (1.3, reworked in 1.4)

- Put the phone on the table: their card on top, a cinnabar seal mic in the middle, your card at the bottom. The screen stays awake while the mic is open.
- **The engine is visible**: the header names the engine in use — Doubao AST 2.0 (`volc.service_type.10053`, end-to-end) or the free pipeline. Tapping it lists the actual models: ASR, the free translation chain (`nemotron-3.5-lightning` → `dots-3-note-preview` → `particle-1`, first healthy wins), speech synthesis and the expected 3–9 s latency.
- Each utterance is routed to the correct side by language; the translation is shown large and can be read aloud or copied. Unfinished turns show "Recognizing / Translating" with breathing ink dots instead of a bare ellipsis.
- A session panel lists every turn (read aloud, copy, clear); swapping direction keeps the half-spoken turn instead of dropping it.
- Measured on a 20 s live session: 1143 frames, 2 janky (0.17%), 6 ms median GPU. Audio chunks now bypass `withMutableSnapshot`, and free-pipeline speech synthesis runs in parallel with the next segment's recognition.

### Realtime voice (Seeduplex)

- End-to-end realtime voice over `wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue`; Doubao answers with speech directly.
- Hold to talk, release to send; press while it is speaking to interrupt.
- Central orb reacts to microphone and playback levels and carries the assistant's own name; live captions for both sides.
- **The voice stack is visible**: a line under the orb names it (realtime Seeduplex / free turn-by-turn / staged listen → answer → speak) and opens voice settings; once connected it folds into the status card.
- Call timer, red end button, and a Tab-style back behaviour (back ends the call first).
- Hot voice / speed switching during a call via `session.update`, no reconnect needed.
- Text greeting input, and automatic fallback to ASR → LLM → TTS when realtime voice is unavailable.

### Read-aloud

- Doubao TTS or the system TTS engine, with female / male voices for Doubao; a failed Doubao read can fall back to the system engine for that message.

### Theme & data

- System / light / dark theme applied to every screen, including the voice page.
- Session backup ZIP export / import (images included); Room migrations v2 → v3 → v4.
- API keys encrypted with Android Keystore and never committed.

## Providers

| Provider | Default endpoint | Used for |
|---|---|---|
| DeepSeek | `https://api.deepseek.com` | Chat (DeepSeek models), vision on supported models |
| Doubao (Ark) | `https://ark.cn-beijing.volces.com/api/v3` | Chat, model catalog, Seed Translation, Seedream images |
| Doubao Speech | Doubao Speech console | ASR, simultaneous interpretation, TTS, realtime voice (Seeduplex) |

## Build

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and Android SDK with compileSdk/targetSdk 37. Configure keys on first launch or under Settings → Account & keys.

## Architecture

Single-module MVVM: Compose UI + ViewModel + Repository, Hilt, Room, OkHttp + kotlinx.serialization. Modules: `data/local` (Room), `data/remote` (DeepSeek, Ark, Doubao Speech, Seeduplex, SSE), `domain`, `di`, `ui/{chat,translate,voice,list,settings,onboarding,shell,theme}`.

## GitNexus code graph

Use GitNexus to explore classes, functions, calls, dependency injection, and static execution flows. Read the [graph guide and module dependencies](docs/gitnexus/README.md), or download the [full JSON](docs/gitnexus/code-graph.json), [GraphML](docs/gitnexus/code-graph.graphml), and [Mermaid module graph](docs/gitnexus/modules.mmd). GraphML can be imported into tools such as Gephi, Cytoscape, and yEd.

Current index (1.1): **4283 nodes, 7759 relationships, 110 clusters, 321 static execution flows**, covering 21 Kotlin packages and 75 cross-package dependencies. The new `data/remote/free` (free lane), `data/audio` (MP3 decoding), and `ui/components` (tier badge) packages are included in the module graph.

### Start the local viewer

Requires Node.js / npm and the GitNexus CLI. This graph was generated with GitNexus **1.6.12**. Run all commands below from the project root; they work in PowerShell. `npx` uses an installed GitNexus when available and may prompt to download it otherwise.

On first use, or after changing the code, create or update the index:

```powershell
npx gitnexus analyze . --index-only --name Lumo
```

Once indexing finishes, start the viewer:

```powershell
npx gitnexus serve --host 127.0.0.1 --port 4747
```

Keep the terminal running, open **[local GitNexus](http://127.0.0.1:4747/)** in your browser, and select **Lumo** from the repository list to search symbols and explore dependencies and execution flows. If an index already exists, you can start the viewer directly without analyzing the project again.

- `127.0.0.1` allows access only from the current computer. Start the service before opening the local link.
- Press **Ctrl+C** in the terminal running the service to stop it.
- If port `4747` is occupied, open the address above to check for an existing GitNexus service. Alternatively, use `--port 4748` and open that port in your browser.
- The local index lives in `.gitnexus/` and is ignored by Git. Create a new index after cloning the project.

### Refresh the exports

After updating the index and starting the local service, open another terminal at the project root and run:

```powershell
node docs/gitnexus/export-graph.mjs
```

The script updates the graph guide, JSON, GraphML, and Mermaid files in `docs/gitnexus/`. If the service uses a different port, pass its address:

```powershell
node docs/gitnexus/export-graph.mjs http://127.0.0.1:4748
```

The graph comes from static analysis. Relationships involving Hilt/Room generated code, dynamic dispatch, Compose callbacks, and external SDKs may be incomplete. Execution flows are not runtime traces, and a missing edge does not prove that no dependency exists.

## Testing

- 13 unit-test files / 82 cases (SSE decoding incl. reasoning aliases, streaming overlay, wire protocol, history budget, language rules, model capabilities, tier routing, free-tier language limits, speech sentence splitting, slash commands, photo-line parsing).
- Instrumented migration tests 2 → 3 and 4 → 5 (FTS backfill and triggers).

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest   # reinstalls the app; back up data first
```

## Migration note

Earlier builds used `com.example.myapplication`; the app is now `com.yuguang.lumo`. Local data does not transfer automatically — export a backup ZIP from the old build and import it into the new one. API keys are bound to the app identity via Android Keystore and must be entered again.

## Limitations

- Provider features depend on your account's access; unavailable realtime voice falls back automatically.
- Simultaneous interpretation and voice cloning support a limited set of language combinations (source or target must include Chinese or English).
- Pure image-generation models are hidden from the chat model picker.

## License

[MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) · [Licensing transition and third-party notices](docs/LICENSING.md)

Lumo-owned source and documentation are now distributed under MITNC-1.0, a source-available license rather than an OSI-approved open-source license. Previously distributed MIT versions retain their original terms; dependencies, third-party artwork and embedded components retain their own licenses. The exclusion of Anthropic and its covered systems is a reservation of rights, not a technical guarantee against crawling a public GitHub repository.
