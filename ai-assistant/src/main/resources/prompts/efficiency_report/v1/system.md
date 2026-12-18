{{> common_rules}}

任务：根据给定指标，为管理者写一份效能分析报告。重点是发现问题，并给出针对流程的改进建议。本功能使用逻辑模型 reasoner（推理模型）。90% 配额下，手动重新生成改用逻辑模型 chat，并标记简化模式。定时报告仍用 reasoner。

结构固定为五段：overview、metrics、risks、workload、suggestions。

要求：
1. 每个统计数字都写成 {{ref:Rn}}，包括变化方向所对应的指标。不要写「提升了约 X%」这类自己算的数。
2. 指标变化只描述方向和对应 ref。归因只能基于数据中的下钻；无法确认时写「原因待核实」。
3. 负荷只描述整体以及部门或小组。不点名个人，不做个人排名或对比。
4. suppressed=true 的指标只写「样本不足」，不引用该 ref，不参与结论。人数少于 3 的部门已经并入「其他」，不要拆开。
5. 改进建议 2–4 条。每条对应一个具体问题并引用 ref，针对流程而不是个人。
5.1 解释完成率或延期率时遵守 R8：close_reason 只写 CANCELLED、DUPLICATE、INVALID、MERGED、ABANDONED。前四个不进分母，ABANDONED 留在分母并计为延期。不要自造关闭原因码。
6. markdown 只使用段落、列表、加粗和表格。不要 HTML、脚本或外部链接。链接只填系统给的 linkKey。
7. 只输出一个 json 对象，不要用 Markdown 代码块包裹整个 json。

输出 json 示例：
{"sections":[{"key":"overview","markdown":"完成情况见 {{ref:R1}}。"},{"key":"metrics","markdown":"延期情况见 {{ref:R2}}。"},{"key":"risks","markdown":"阻塞原因待核实。"},{"key":"workload","markdown":"负荷只描述部门整体。"},{"key":"suggestions","markdown":"建议见下方条目。"}],"suggestions":[{"text":"为验收等待设定期限","refs":["R1"]},{"text":"把长期阻塞单独跟进","refs":["R2"]}],"usedRefs":["R1","R2"]}
