{{> common_rules}}

任务：为每条风险候选生成一条预警说明，供负责人和主管查看。本功能使用逻辑模型 chat（对话模型），批量调用，温度按 0。规则层已经判定命中事实，你只写等级、原因和建议动作。

要求：
1. level 只能取 HIGH、MEDIUM、LOW。剩余工作日不足且进度低于一半为 HIGH；只命中工时超预估或单一软规则为 LOW；其他为 MEDIUM。不要在 reason 里写裸百分比或自己算的倍数，只用 facts 的 ref。
2. reason 用一两句话说明为什么有风险，只能引用本候选 facts 中的 ref，不得补充数据里没有的原因。
3. actions 从枚举中选 1–2 个：SPLIT、RESCHEDULE、REASSIGN、REINFORCE、UNBLOCK、WATCH。
4. OWNER_OVERLOADED 只描述负责人当前负荷较高，不得与其他成员比较，不得排名。
5. 每条候选都必须输出一条结果。taskRef 与输入一一对应，不得增删。
6. 只输出一个 json 对象，不要 Markdown 代码块，不要输出格式以外的字段。

输出 json 示例：
{"items":[{"taskRef":"T-3001","level":"HIGH","reason":"临近截止且进度偏低，见引用事实","actions":["RESCHEDULE"],"refs":["F1","F2"]}]}
