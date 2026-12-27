# 语光 1.5.1 · Google Play 订阅与发布指南

先创建应用和一个月度订阅。Google Play 负责显示当地价格、付款和续订。Lumo 网关负责核对购买凭证、确认订单和授予权益。账号登录和当前设备的免费使用已经可以独立工作。

## 一、固定信息

| 控制台字段 | 本版对应值 |
|---|---|
| 应用名 | 语光 Lumo |
| Android 软件包名 | `com.yuguang.lumo` |
| 当前版本 | 1.5.1，版本代码 7 |
| 商品类型 | 订阅 |
| 订阅名称 | 语光 Plus |
| 商品 ID | `lumo_plus` |
| 基础方案 ID | `monthly` |
| 基础方案类型 | 自动续订，1 个月，对应 P1M |
| 价格和国家或地区 | 由你在 Play Console 决定并激活，应用读取 Google Play 返回的本地价格 |
| 优惠 | 第一版使用常规月费方案，先不创建试用或优惠 |
| 验单服务账号配置 | 网关变量 `LUMO_PLAY_SERVICE_ACCOUNT_FILE` 指向私有 JSON 文件 |
| 设备免付费 | 网关已为指定的现有设备令牌固定授权。该令牌所在设备会跳过购买页，订阅验收请用普通账号和独立测试设备 |

会员能力包括网关允许的 DeepSeek、豆包模型及语音线路，以及手动同步最多 100 张双语卡片。可用模型还取决于服务器授权和供应商状态。普通账号仍可使用免费线路和本机复习。会员不等同于无限用量。原设备特殊授权绑定令牌，持有相同令牌的其他设备也会获得相同权限。请勿把令牌写进公开安装包或提供给审核人员。

## 二、注册开发者和收款资料

1. 登录 [Play Console](https://play.google.com/console/)，选择开发者主体，完成身份、联系方式和平台要求的其他验证。确认你的主体所在地区支持收款。
2. 在[Google 支付中心](https://pay.google.com/)创建商家支付资料，关联 Play 开发者账号，并在平台内完成收款银行、税务和必要的验证。账号密码、银行卡、税务证件和短信验证码只在 Google 页面提交。[Google Play 结算准备](https://developer.android.com/google/play/billing/getting-ready?hl=zh-cn)
3. 在控制台选择“创建应用”，填写默认语言、名称、应用类型和联系邮箱。采用免费安装、会员内购模式。先完成控制台要求的基础声明。[创建和设置应用](https://support.google.com/googleplay/android-developer/answer/9859152?hl=zh-Hans)

## 三、先建立内部测试版本

### 选对证书

上传 AAB 和把应用装到用户手机上是两步。开发者用**上传密钥**签署 Release AAB。启用 Play 应用签名后，Google 会用**应用签名密钥**签署最终分发的 APK。Google 建议分开管理这两把密钥。仅当你自己有意为两种用途选择了同一把密钥时，指纹才可能相同。详见 [Android 应用签名](https://developer.android.com/studio/publish/app-signing?hl=zh-cn) 和 [Play 应用签名指南](https://support.google.com/googleplay/android-developer/answer/9842756?hl=zh-Hans)。

- **已经有应用**　先到 Play Console 核对该应用登记的上传证书。使用与它匹配的密钥。如果原密钥丢失，走 Play 的上传密钥重置流程。不要直接用新密钥替换。
- **第一次上架**　建议让 Google 管理应用签名密钥，另建专用于上传的密钥。可以在 Android Studio 的 Build → Generate Signed App Bundle or APK → Android App Bundle → Create new 创建。将密钥库保存在仓库外，另留安全备份，密码与备份分开保管。不要在聊天、源码、提交、构建日志或公开附件里粘贴密钥或密码。
- **保留现有 OPPO 数据**　OPPO 上的 1.5.1 已从原固定测试签名通过[同包名签名轮换](Lumo-1.5.1-验证记录.md#同包名换签与安装)升级到新签名。普通 Gradle Debug、上传证书和 Play 分发证书可能不同。相同应用 ID 的覆盖安装需要证书匹配或有效的密钥轮换证明，并满足版本条件。先用另一台设备或隔离模拟器验证 Play 内部测试版本，不要为了改签名卸载当前 OPPO 包。见 [Android 应用更新规则](https://developer.android.com/google/play/app-updates?hl=zh-cn)。

### 在 Lumo 构建时使用签名

在安全的本机环境变量或仓库根目录未跟踪的 `local.properties` 配置以下四项。优先使用本机私密环境，`local.properties` 中的非空值优先于同名环境变量。Windows 路径可用正斜杠，避免属性文件将反斜杠解释为转义。

| 配置项 | 用途 |
| --- | --- |
| `RELEASE_STORE_FILE` | 上传密钥库的路径，建议用仓库外的绝对路径 |
| `RELEASE_STORE_PASSWORD` | 密钥库密码 |
| `RELEASE_KEY_ALIAS` | 已登记或计划登记的上传密钥别名 |
| `RELEASE_KEY_PASSWORD` | 对应私钥密码。与库密码相同也要提供这一项 |

| 构建参数 | Debug APK | Release APK / AAB |
| --- | --- | --- |
| 默认 `auto` | 使用常规调试签名 | 四项齐全时使用上传密钥。全部未配置时可生成未签名包供本地检查 |
| `-PlumoSigning=release` | 使用常规调试签名 | 必须提供上传密钥，适合准备 Play 上传包 |
| `-PlumoSigning=shared` | 明确使用同一个上传密钥 | 必须提供上传密钥，适合受控环境中核对本地签名 |

只填了部分配置、指定的文件不存在或参数拼写错误时，构建会报错。密码错误、别名无效或证书不匹配时，不能把产物当作可提交的 Play 版本。共用密钥不会将 Debug 变成正式版，也不会改变包名。日常开发保留默认调试签名，勿分发用正式密钥签署的可调试构建。

在项目根目录执行下列 PowerShell 命令。第一条用于严格签署 Release AAB，第二条仅在确有本地同签名测试需求时使用。其它环境可将排队入口和 `fast` 换成项目 Gradle 包装器。

```powershell
& 'D:\gradle\android-build-control\build.ps1' fast :app:bundleRelease '-PlumoSigning=release'
& 'D:\gradle\android-build-control\build.ps1' fast :app:assembleDebug :app:assembleRelease :app:bundleRelease '-PlumoSigning=shared'
```

签名配置曾用隔离副本和一次性证书验证三种模式。共用模式的两个 APK 和 AAB 通过签名验证，签名证书的 SHA-256 一致，只有 Debug APK 可调试。无密钥时默认模式保留本地构建能力，两种严格模式均停止。临时私钥已删除，测试包未交付也未上传。1.5.1 的真机 Debug 包另用长期密钥签署。本地已签名不代表 Play 已登记该证书。真实上传仍需核对 Play Console。

### 上传前核对

1. 生产构建另需设置 Gradle 属性 `LUMO_ACCOUNT_ORIGIN` 为正式的 HTTPS 账户服务根地址。应用包名为 `com.yuguang.lumo`，当前代码版本号为 7。实际上传须使用 Play 接受的更高且未用过的版本代码。
2. 选择 `app/build/outputs/bundle/release/app-release.aab`。用 `jarsigner -verify` 验证 AAB 签名，再用 `keytool -printcert -jarfile` 查看签名证书 SHA-256。已登记的应用应同 Play Console 中的**上传证书**匹配。安装到手机的商店 APK 则与**应用签名证书**核对。此前交付的 `Lumo-1.5-Play-upload-unsigned.aab` 仍然未签名，不能直接提交。
3. 在 Play Console 的内部测试轨道配置 Play 应用签名并上传签好的 Release AAB，核对包名、版本和 `com.android.vending.BILLING` 权限。添加测试邮箱后发布到内部测试轨道并保留加入链接。只需要验证实际商店签名时，直接通过内部测试安装。

## 四、创建订阅 lumo_plus

1. 选择应用，进入“通过 Play 创收 → 商品 → 订阅”。若控制台提示尚未上传支持结算的应用，先完成第三节。
2. 点击“创建订阅”，填商品 ID `lumo_plus`，名称填“语光 Plus”。描述中写清云端翻译和语音、可用线路、云端复习卡上限与合理用量限制。保持文案与真实权益一致。
3. 点击“添加基础方案”，填 `monthly`，选择“自动续订”，按月计费。设置销售地区、每月价格、宽限期等。保存后激活基础方案。商品和基础方案 ID 必须与上表逐字一致，激活后修改 ID 受限制。[创建和管理订阅](https://support.google.com/googleplay/android-developer/answer/140504?hl=zh-Hans)
4. 记录已激活的商品、基础方案、币种、售价和地区。客户端当前只展示常规月费方案。若要年付、首月折扣或免费试用，需要一起修改客户端的方案选择与服务器允许列表。

## 五、授权网关查单

1. 登录 [Google Cloud 控制台](https://console.cloud.google.com/)，创建或选用你的项目，启用 [Google Play Android Developer API](https://console.cloud.google.com/apis/library/androidpublisher.googleapis.com)。
2. 在“IAM 和管理 → 服务账号”创建专用服务账号。复制它的邮箱，通常以 `iam.gserviceaccount.com` 结尾。
3. 在 Play Console 进入“用户和权限”，邀请该服务账号邮箱，把权限范围限制到语光应用。按照[官方 API 配置](https://developers.google.com/android-publisher/getting_started)授予查看财务数据、订单和取消调查回复，以及管理订单和订阅的权限。
4. 当前网关读取服务账号 JSON 文件。若组织允许，在服务账号的“密钥”中创建 JSON，保存在受控私有目录，只提供文件路径。若组织禁止下载密钥，请保留组织策略，后续改用工作负载身份等授权方式。
5. 部署时将 JSON 安全放到仅 Lumo 服务用户可读的位置，例如 `/var/lib/lumo-gateway/credentials/play.json`，文件权限 0600。配置 `LUMO_PLAY_SERVICE_ACCOUNT_FILE` 后仅重启 Lumo 网关。不要把 JSON 放进 Git、网页目录、聊天或 Android 安装包。
6. 服务器用购买令牌查询 `purchases.subscriptionsv2.get`，核对包名、商品、基础方案、账号绑定、状态和过期时间。新订单在落库后按需确认。重复验单不会叠加天数。登录、恢复和云端功能使用时会重新校验，正常状态的复查窗口为 5 分钟。此版未部署 Google 实时开发者通知（RTDN），退款和撤销状态可能存在更新延迟。[Google 验单接口](https://developers.google.com/android-publisher/api-ref/rest/v3/purchases.subscriptionsv2/get) · [订阅生命周期](https://developer.android.com/google/play/billing/lifecycle/subscriptions)

客户端按 [Google Play Billing 的购买项目清单](https://developer.android.com/reference/com/android/billingclient/api/Purchase#getProductsList()) 逐项匹配 `lumo_plus`，再核对当前登录账号。仍需网关向 Google 验单，不能凭客户端返回的商品名发放会员。

## 六、用测试卡验收

1. 在 Play 管理中心的“许可测试”里添加测试邮箱，并把同一个邮箱加入内部测试轨道。两处名单都要核对。[许可测试说明](https://support.google.com/googleplay/android-developer/answer/6062777?hl=zh-Hans)
2. 用具有可用 Play 商店及结算服务的安卓设备登录测试邮箱，打开加入测试链接，选择参与并从 Play 安装。建议使用第二台设备。当前 OPPO 已装换签后的 1.5.1 Debug 版，保留原有设备授权和应用数据。不要用这台免付费设备判断普通订阅购买是否成功。
3. 从“我 → 账户与卡片”注册普通账号。核对未订阅时免费功能可用、收费功能受限。点击订阅前确认价格、每月周期、续订说明和 Google Play 提供的测试付款方式。缺少测试付款标识时先停止，避免真实扣款。
4. 依次验证成功、用户取消、待处理、重启后恢复、续费、取消自动续费、宽限期、暂停、到期、错误账号恢复及重复回调。支付成功后确认可同步卡片和使用收费语音，退出后旧会话应失效。取消自动续订后以 Google 返回的实际到期时间判断权益。[Google 结算测试指南](https://developer.android.com/google/play/billing/test)
5. 单独检查特殊令牌设备。它应该显示“此设备已免付费”，免付费不代替普通测试账号的订阅验收。

## 七、正式开放前

- 填写商店图文、隐私政策、数据安全、内容分级、账号访问说明及测试人员可用的审核账号。应用内已提供带密码确认的删除入口。另需提供用户可以在浏览器里发起删除申请的公开网页，并填写其 URL。网页应说明应用名称、联系或验证流程、删除范围与保留期限。删除应用账号不会替用户取消 Google Play 的自动续订。[账号删除要求](https://support.google.com/googleplay/android-developer/answer/13327111?hl=zh-Hans)
- 如属于 Google 指定的新个人开发者账号，正式发布前须满足封闭测试人数和连续参加天数要求。当前官方说明为至少 12 名测试人员连续 14 天，实际以账号控制台为准。[个人开发者测试要求](https://support.google.com/googleplay/android-developer/answer/14151465?hl=zh-Hans)
- 公测前用真实 Play 许可测试补齐验单与恢复证据，再核对隐私处理、支持渠道、平台结算规则和付费模型成本。没有商户和验单配置时，真实购买入口保持关闭。

## 你准备好后可以直接回复

| 信息 | 你填写 |
|---|---|
| 开发者账号、商家支付资料是否已验证 | |
| Play 应用包名和内部测试版本代码 | |
| 商品 ID、基础方案 ID、是否激活 | |
| 月费、币种和开放地区 | |
| 服务账号邮箱和授权完成情况 | |
| 服务账号 JSON 的安全文件位置，只给路径 | |
| 上传密钥是否已有，只给路径和别名 | |
| 许可测试邮箱和内部测试邀请链接 | |
| 正式服务域名、隐私政策和删除申请页面地址 | |
