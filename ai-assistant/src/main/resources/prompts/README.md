# Prompt 目录约定

Prompt 与 `ai-assistant` 一起发布。版本一旦入库就不再改文件，下一版新建 `v2/`。

## 路径

```text
prompts/
├── manifest.yaml                 # 版本索引（version_id、路径、逻辑模型、Schema）
├── _common/
│   ├── rules@v1.md               # 公共规则 R1–R7
│   └── data_block@v1.md          # 不可信数据块写法
├── <feature>/
│   ├── schemas/output@v1.json    # 输出 JSON Schema（NLQ 为 answer@v1.json）
│   └── v1/
│       ├── meta.yaml
│       ├── system.md             # 系统指令。开头用 {{> common_rules}} 引用公共规则
│       ├── user.tmpl             # 只含数据槽位
│       ├── fewshot.jsonl         # 结构化 few-shot（评测与后续加载器使用）
│       ├── fewshot.lite.jsonl    # 精简模式，恰好 1 条
│       ├── fewshot.md            # 仅拆解、日报：jsonl 缺失时的回退文本
│       └── fallback.tmpl         # 100% 降级时的规则模板
├── nlq/v1/                       # planner.system.md + answer.system.md + tools.json
└── judge/v1/                     # 只允许 scores + reasonCodes
```

`<feature>` 取 `decompose`、`daily_report`、`risk_alert`、`efficiency_report`、`nlq`、`judge`。

## 版本 ID

| 短 ID（目录） | 版本 ID（`X-Prompt-Version`） | Schema ID |
|---|---|---|
| `decompose.v1` | `decompose.system@v1` | `decompose/output@v1` |
| `daily_report.v1` | `daily_report.system@v1` | `daily_report/output@v1` |
| `risk_alert.v1` | `risk_alert.system@v1` | `risk_alert/output@v1` |
| `efficiency_report.v1` | `efficiency_report.system@v1` | `efficiency_report/output@v1` |
| `nlq.v1` | `nlq.planner@v1`、`nlq.answer@v1` | `nlq/answer@v1` |
| `judge.v1` | `judge.system@v1` | `judge/output@v1` |
| — | `_common.rules@v1`、`_common.data_block@v1` | — |

精简前缀另记为 `<version_id>-lite`（例如 `nlq.answer@v1-lite`），对应 `fewshot.lite.jsonl`。拆解和日报草稿在 90% 配额下不切换到 lite。

逻辑模型只写 `chat`（对话模型）或 `reasoner`（推理模型）。这里不出现具体上游型号。

## 组装顺序

同一版本内，下面三段逐字节固定，放在本次数据之前，便于前缀缓存：

1. **system**：公共规则 + 功能指令 + 输出 json 样例
2. **tools**：仅 NLQ，按工具名排序
3. **few-shot**：`fewshot.jsonl`；精简模式只用 lite 那 1 条

其后才是本次数据：运行时上下文（日期、角色）、`<data>` 数据块、固定收尾句「请按输出格式输出 json。」。系统段里不写日期、人名、租户或随机边界。

`{{> common_rules}}` 由 Java `PromptCatalog` 和评测 runner 展开为 `_common/rules@v1.md`。加载器按 `manifest.yaml` 读取；拆解和日报优先用 `fewshot.jsonl`（渲染时补上「【示例】」）。`fewshot.md` 只在 jsonl 缺失时作为这两项功能的回退，因此仍然保留。本次不改 Java。

## 关闭原因

`close_reason` 只有 `CANCELLED`、`DUPLICATE`、`INVALID`、`MERGED`、`ABANDONED`。前四个从完成率、延期率分母剔除，`ABANDONED` 留在分母并计为延期。公共规则 R8，以及效能报告、查数的系统指令和 few-shot 都只使用这五个码。评测集 v1 里没有 `REQUIREMENT_CANCELLED`、`AI_UNDO` 等旧值。

## few-shot 文件

- `fewshot.jsonl` 是结构化来源。每行一个 JSON 对象，至少含 `output`。
- `fewshot.md` 只服务于尚未改成按版本加载的 Java 骨架，不是 prompts 根目录上的平铺副本。仓库里没有需要删除的根目录平铺 Prompt。
