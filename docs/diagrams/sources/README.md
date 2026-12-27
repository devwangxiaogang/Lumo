# 语光架构图的源文件

[返回图集](../index.html) · [查看模块依赖](../../gitnexus/index.html)

这六份 JSON 对应 [语光 1.6 的代码版本](https://github.com/devwangxiaogang/Lumo/tree/c2cf8b25872a78827147c9aceb9e8dab2d592581)。每份文件都保留了相应的源码路径、版本和行号。图集预览是浏览器渲染的真实图表。

| 源文件 | 用途 |
| --- | --- |
| [应用架构](lumo-architecture.json) | 从首页和语音页到本机数据库、网关和直连服务，查看每个模块的职责。 |
| [连续追问与流式回答](lumo-chat-sse.json) | 跟随一条消息，查看提问、空回复、逐段显示和最终保存的顺序。 |
| [实时语音的一轮问答](lumo-realtime-voice.json) | 看清麦克风何时开启、回答何时播完，以及下一轮开始的条件。 |
| [实时语音状态切换](lumo-voice-states.json) | 定位等候、打断、漏听恢复、分段对话和挂断的分支。 |
| [从启动到选择服务](lumo-startup-keys.json) | 了解首屏、数据库预热、首次引导和密钥处理如何配合。 |
| [本机数据流](lumo-local-data.json) | 查看对话、翻译、闪念和服务配置分别存到哪里、由谁读取。 |

## 更新步骤

1. 先提交代码。在干净的工作树里核对分支、提交哈希和仓库地址。逐个检查每个节点指向的文件和代码行，特别注意函数移动、数据版本和异常分支。
2. 在新的图表目录下准备候选 JSON，按新版本更新 `meta.repository.revision`、`meta.output` 和各节点的 `sources`。保留真实源文件路径，避免提交本机路径、账户或凭据。
3. 本次使用 Archify 3.2.0。以项目根目录为工作目录，PowerShell 中令 `$archify` 指向工具入口 `bin/archify.mjs`，`$candidate` 指向候选 JSON，执行以下命令。

```powershell
$spec = Get-Content -Encoding utf8 -Raw -LiteralPath $candidate | ConvertFrom-Json
node $archify finalize $spec.diagram_type $candidate $spec.meta.output --repo-root . --quality showcase --json
```

4. 检查输出状态、连线、文字及浏览器渲染。点击节点，确认 GitHub 打开的是预期版本和行号。将验证后的 HTML、源 JSON、预览 PNG 和入口页同步更新。仅清除发布副本空白行上的多余空格，保留工具的原始交付记录在本机。
5. GitNexus 代码图谱按[图谱说明](../../gitnexus/README.md#更新)独立生成。图表、截图和图谱目录已在 `.gitnexusignore` 中排除，避免将生成物重新纳入统计。
