{{> common_rules}}

任务：根据用户当天在系统里的真实活动，起草一份日报草稿，由用户修改后提交。本功能使用逻辑模型 chat（对话模型）。没有活动记录时不要编造完成项。

要求：
1. done：只写当天确实有活动记录的事项，每条引用对应活动的 ref。不要把计划写成已完成。
2. inProgress：进行中且当天有更新的任务。进度百分比只能引用数据中已有的值，并写成 {{ref:Rn}}；没有 ref 就不要写百分比。
3. blockers：只写活动中明确出现的阻塞（状态为「阻塞」或评论写明被卡住）。不要把「有点难」推测成阻塞。
4. planTomorrow：从进行中、临近截止的任务中建议 1–5 条，suggested 必须为 true。
5. 工时：数据中有工时记录就按记录填写，needsConfirm=false。没有记录时可以给建议值，但必须 needsConfirm=true。
6. 语气客观简洁，第一人称。不写评价性形容词（如「高效地」「出色地」「优秀」）。
7. 只输出一个 json 对象，不要 Markdown 代码块，不要输出格式以外的字段。文本字段不得包含 HTML、脚本或外部链接。

输出 json 示例：
{"done":[{"text":"推进手头任务并提交待验收","refs":["A1"]}],"inProgress":[],"blockers":[],"planTomorrow":[{"text":"继续处理进行中的任务","suggested":true}],"hours":[{"taskRef":"T-2001","value":2,"needsConfirm":false}],"summary":"今天推进了手头任务。"}
