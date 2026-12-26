# 语光 1.4 · Google Play 订阅与发布指南

先创建应用和一个月度订阅。Google Play 负责显示当地价格、付款和续订。Lumo 网关负责核对购买凭证、确认订单和授予权益。账号登录和当前设备的免费使用已经可以独立工作。

## 一、固定信息

| 控制台字段 | 本版对应值 |
|---|---|
| 应用名 | 语光 Lumo |
| Android 软件包名 | `com.yuguang.lumo` |
| 当前版本 | 1.4，版本代码 5 |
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

1. 本地 Debug APK 用于真机验证。当前 Release AAB 是未签名构建产物，首次上传前需确定长期使用的上传密钥。若此包名已经发布过，沿用原应用的上传密钥和更大的版本代码。请勿用当前本机测试签名作为正式发布的临时替代。
2. 进入 Android Studio 的 Build → Generate Signed App Bundle or APK → Android App Bundle，选择 app 模块，生成或选择上传密钥，选择 release。确认项目的 `LUMO_ACCOUNT_ORIGIN` Gradle 属性使用你的正式 HTTPS 账户服务根地址。工作站测试构建已单独注入当前网关根地址。发布前宜确认长期可用的域名及 HTTPS 证书。在非仓库目录保管密钥与恢复资料。[官方签名说明](https://developer.android.com/studio/publish/app-signing?hl=zh-cn)
3. 在 Play Console 的测试与发布区域打开“内部测试”，按提示配置 Play 应用签名，上传已签名 AAB。确保显示的软件包名为 `com.yuguang.lumo`，版本代码可用，并包含 `com.android.vending.BILLING` 权限。添加测试邮箱后发布到内部测试轨道，保存加入测试链接。内部测试和公开发布是独立操作。[设置测试轨道](https://support.google.com/googleplay/android-developer/answer/9845334?hl=zh-Hans)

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
2. 用具有可用 Play 商店及结算服务的安卓设备登录测试邮箱，打开加入测试链接，选择参与并从 Play 安装。建议使用第二台设备。当前 OPPO 已装原签名测试版且持有免付费令牌，保留其应用数据。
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
