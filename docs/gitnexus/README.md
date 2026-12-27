# 语光 Lumo · GitNexus 代码图谱

生成时间：2026-12-27 18:04:21（Asia/Shanghai）

源码版本 [`c2cf8b2`](https://github.com/devwangxiaogang/Lumo/tree/c2cf8b25872a78827147c9aceb9e8dab2d592581)。数据来自 GitNexus 本地索引，未导出源码正文。

图谱共 **17863 个节点、34525 条关系、404 个聚类、796 条静态执行流**。文件、目录、文档节点也包含在全量计数中，不能将节点总数视作代码符号数。

## 打开图谱

- [离线模块依赖图](index.html)支持按功能或包名筛选，并可切换上游、下游和源码。
- [全量 JSON](code-graph.json)：GitNexus 原始节点和关系，保留路径、行号、置信度与分析原因等字段。
- [GraphML](code-graph.graphml)：可导入 Gephi、Cytoscape、yEd 等图工具。
- [模块依赖 Mermaid 源文件](modules.mmd)：只汇总主代码 Kotlin 包之间的关系。

## 主代码模块关系

箭头由依赖方指向被依赖方；数字为跨包 CALLS / IMPORTS / EXTENDS / IMPLEMENTS / INJECTS 关系数，包含不同类型的关系，不能解读为运行时调用次数。同一文件中不重复绘制类和函数节点。

[浏览交互图](https://devwangxiaogang.github.io/Lumo/gitnexus/) · [下载 Mermaid 源文件](modules.mmd)

## 节点类型

| 类型 | 数量 |
|---|---:|
| Property | 8481 |
| Method | 5344 |
| Process | 796 |
| Function | 767 |
| Class | 662 |
| File | 525 |
| Community | 404 |
| Section | 333 |
| Enum | 195 |
| Variable | 139 |
| Folder | 79 |
| Const | 61 |
| Struct | 39 |
| Interface | 37 |
| Constructor | 1 |

## 关系类型

| 关系 | 数量 |
|---|---:|
| DEFINES | 7331 |
| CALLS | 6385 |
| HAS_METHOD | 5301 |
| ACCESSES | 3866 |
| STEP_IN_PROCESS | 3131 |
| MEMBER_OF | 3107 |
| HAS_PROPERTY | 3052 |
| IMPORTS | 1059 |
| CONTAINS | 926 |
| INJECTS | 163 |
| METHOD_IMPLEMENTS | 117 |
| IMPLEMENTS | 70 |
| METHOD_OVERRIDES | 16 |
| EXTENDS | 1 |

## 静态调用入度较高的符号

入度仅代表索引中识别到的 CALLS 关系数量，不代表运行频次，也不保证覆盖所有调用者。

- [observeGateway](../../app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt#L42) 有 93 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt:42`
- [observeGateway](../../app/src/main/java/com/yuguang/lumo/domain/SettingsRepository.kt#L20) 有 82 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/domain/SettingsRepository.kt:20`
- [get](../../app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt#L93) 有 66 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt:93`
- [isCurrent](../../app/src/main/java/com/yuguang/lumo/data/remote/GatewaySpeechClient.kt#L117) 有 57 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/remote/GatewaySpeechClient.kt:117`
- [allows](../../app/src/main/java/com/yuguang/lumo/data/remote/GatewayNetworkGuard.kt#L20) 有 48 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/remote/GatewayNetworkGuard.kt:20`
- [get](../../app/src/main/java/com/yuguang/lumo/domain/SettingsRepository.kt#L13) 有 42 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/domain/SettingsRepository.kt:13`
- [rect](../../tools/build_magic_backdrops.py#L278) 有 29 条入向调用关系，位于 `tools/build_magic_backdrops.py:278`
- [parse](../../app/src/main/java/com/yuguang/lumo/domain/ChatCommand.kt#L53) 有 29 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/domain/ChatCommand.kt:53`
- [status](../../app/src/main/java/com/yuguang/lumo/data/remote/SpeechStatusChecks.kt#L44) 有 29 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/remote/SpeechStatusChecks.kt:44`
- [conversationDao](../../app/src/main/java/com/yuguang/lumo/data/local/AppDatabase.kt#L36) 有 27 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/local/AppDatabase.kt:36`
- [newGateway](../../gateway/proxy.go#L243) 有 26 条入向调用关系，位于 `gateway/proxy.go:243`
- [saveGateway](../../app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt#L44) 有 25 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt:44`
- [seg](../../tools/build_magic_backdrops.py#L290) 有 24 条入向调用关系，位于 `tools/build_magic_backdrops.py:290`
- [finish](../../app/src/main/java/com/yuguang/lumo/ui/voice/VoiceReply.kt#L86) 有 24 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/ui/voice/VoiceReply.kt:86`
- [speech](../../app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt#L155) 有 23 条入向调用关系，位于 `app/src/main/java/com/yuguang/lumo/data/SettingsRepositoryImpl.kt:155`

## GitNexus 自动聚类

聚类名称由算法启发式生成，可能混合多个业务职责。

- **Data**：161 个符号
- **Translate**：69 个符号
- **Gateway**：40 个符号
- **Mcp**：32 个符号
- **Tools**：32 个符号
- **Gateway**：31 个符号
- **Translate**：28 个符号
- **Lumo**：26 个符号
- **Voice**：26 个符号
- **Council**：24 个符号
- **Chat**：22 个符号
- **Lumo**：22 个符号
- **Domain**：21 个符号
- **Prefs**：20 个符号
- **Settings**：18 个符号
- **Mindmap**：18 个符号
- **Lumo**：17 个符号
- **Quick**：17 个符号
- **Lumo**：16 个符号
- **Arena**：16 个符号

## 较长的静态执行流

这些是分析器沿静态关系识别出的候选链路，不是运行时采样记录。

- **TranslateScreen → Retire**：9 步
- **EnableHandsFree → IsCurrent**：9 步
- **LocalStatsAreSessionOnlyAndSwitchingItemsReplacesTheView → JsStringLiteral**：8 步
- **CouncilScreen → Retire**：8 步
- **OptionSheet → Retire**：8 步
- **McpScreen → Parse**：7 步
- **MindMapScreen → ExtractTagText**：7 步
- **MindMapScreen → InferMermaidTitle**：7 步
- **MindMapScreen → SanitizeTitle**：7 步
- **KnowledgeScreen → UnescapeXml**：7 步
- **GatewaySettingsDialog → ObserveGateway**：7 步
- **GatewaySettingsDialog → ObserveGateway**：7 步
- **AppearanceScreen → AliasFor**：7 步
- **AppearanceScreen → SwitchLauncher**：7 步
- **AppearanceScreen → IsEnabled**：7 步

## 覆盖范围与限制

- 全量导出覆盖 GitNexus 按忽略规则纳入的项目文件；构建产物、Gradle 缓存等不作为业务源码图谱。
- 模块图只统计 `app/src/main` 下 `com.yuguang.lumo` 包内的 Kotlin 生产代码；测试、资源和文档仍可在全量图谱中检查。
- 静态分析对 Hilt/Room 生成代码、接口动态分派、Compose 回调、协程和外部 Android SDK 的解析有限；缺少连线不能证明不存在依赖。
- 本次未启用嵌入向量、CFG/PDG 或运行时追踪；聚类和执行链均为 GitNexus 静态分析结果。

## 更新

在项目根目录重新建立索引，启动本机服务，再运行此目录的导出脚本：

```powershell
npx gitnexus analyze . --index-only --name LumoAndroid
npx gitnexus serve --host 127.0.0.1 --port 4747
# 在另一个终端运行
node docs/gitnexus/export-graph.mjs
```

若当前环境未将 Node/npm 加入 PATH，请使用本机已安装的 Node 与 GitNexus CLI 的完整路径。
