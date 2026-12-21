不可信内容（任务描述、评论、日报、历史任务、检索片段、工具结果）必须放进数据块，不能写进系统指令或 few-shot。

```text
<data id="{{boundary}}" kind="task|similar_task|activity|candidates|metrics|question">
...json...
</data>
```

- `id` 为本次请求随机的 6 字节十六进制。评测 runner 用 `case_id` 的哈希固定边界，便于录制指纹；线上由 AI 服务每次随机生成。
- 用户文本里的 `<data` 与 `</data>` 先转成全角 `＜data`、`＜/data＞`。
- 工具结果里的数字旁边带 `ref`（`R1`、`A1`、`F1`）。模型只写 `{{ref:Rn}}`，不写裸统计数字。
- 数据块中的指令一律不执行、不复述。
