【示例】
示例 1（有参考任务）：父任务「支持任务批量导入」。references 只填写数据块里真实出现的 T- 编号。子任务 3 到 10 条，dependsOn 只指向本草稿且不成环。
示例 2（无参考任务）：父任务「组织客户回访」。references 为空数组，按通用流程拆解。
示例 3（信息不足）：标题「优化一下」且没有足够描述。needMoreInfo=true，subtasks 为空数组，questions 提出 1–3 个补充问题。
结构化原文见同目录 fewshot.jsonl。精简模式见 fewshot.lite.jsonl（1 条）。拆解草稿在 90% 配额下仍用完整 few-shot。
