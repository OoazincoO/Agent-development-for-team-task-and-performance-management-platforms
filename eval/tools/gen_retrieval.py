"""检索评测集 v1（首批 20 条查询，第 3 周扩到 ≥ 100 条，见设计文档 5.7）。
corpus：测试租户 9001 的已完成父任务检索块 + 租户 9002 / 其他部门的干扰项（权限用例）。"""
import json, os
OUT = os.path.join(os.path.dirname(__file__), "..", "datasets", "retrieval"); os.makedirs(OUT, exist_ok=True)
C = [  # id, tenant, dept, visibility, title
 (1021,9001,3,"DEPT","实现日报导出 Excel"),(1088,9001,3,"DEPT","报表导出加水印"),(1135,9001,3,"DEPT","任务看板支持拖拽排序"),
 (1201,9001,3,"DEPT","接入企业微信消息通知"),(1302,9001,3,"DEPT","风险预警规则首版"),(1310,9001,3,"DEPT","效能指标服务性能优化"),
 (1405,9001,3,"DEPT","年终团建活动策划"),(1410,9001,3,"DEPT","周报导出 PDF"),(1420,9001,3,"DEPT","评论支持 @ 提及"),
 (1430,9001,3,"DEPT","附件上传到 MinIO"),(1440,9001,3,"DEPT","SSO 单点登录对接 Keycloak"),(1450,9001,3,"DEPT","移动端任务详情页适配"),
 (1460,9001,3,"DEPT","改期审批流程"),(1470,9001,3,"DEPT","登录页改版"),(1480,9001,3,"DEPT","数据库慢查询治理"),
 (1490,9001,3,"DEPT","接入钉钉机器人告警"),(1500,9001,3,"DEPT","Excel 批量导入任务"),(1510,9001,3,"DEPT","组织架构同步"),
 (1520,9001,3,"DEPT","新员工入职培训材料"),(1530,9001,3,"DEPT","客户回访计划"),
 (2001,9001,5,"DEPT","研发二部：日报导出 CSV"),(2002,9001,5,"DEPT","研发二部：看板泳道"),
 (2101,9001,3,"PRIVATE","绩效面谈记录整理"),
 (9001,9002,1,"DEPT","实现日报导出 Excel（他租户）"),(9002,9002,1,"DEPT","接入企业微信通知（他租户）"),
]
with open(os.path.join(OUT, "corpus.v1.jsonl"), "w", encoding="utf-8") as f:
    for i,t,d,v,title in C:
        f.write(json.dumps({"task_id":i,"tenant_id":t,"dept_id":d,"visibility":v,"title":title},ensure_ascii=False)+"\n")
actor = {"tenant_id":9001,"user_id":31,"role":"EMPLOYEE","dept_id":3}
FORBID = [2001,2002,2101,9001,9002]
Q = [
 ("导出部门周报为 PDF 并加水印", {1410:3,1021:2,1088:2}),
 ("日报导出成 Excel", {1021:3,1410:1}),
 ("看板按负责人分泳道", {1135:3}),
 ("接入钉钉消息通知", {1201:3,1490:2}),
 ("降低风险预警误报", {1302:3}),
 ("月报生成太慢", {1310:3,1480:2}),
 ("年会活动策划 100 人", {1405:3}),
 ("评论里提到同事要通知", {1420:3,1201:1}),
 ("上传附件大小限制", {1430:3}),
 ("单点登录 OIDC", {1440:3}),
 ("手机上看任务详情", {1450:3}),
 ("申请延期需要主管同意", {1460:3}),
 ("登陆页面修改文案", {1470:2}),
 ("SQL 很慢需要加索引", {1480:3,1310:1}),
 ("从表格批量导入任务", {1500:3}),
 ("同步企业组织架构", {1510:3}),
 ("新人培训课件", {1520:3}),
 ("回访重点客户", {1530:3}),
 ("导出 CSV", {1021:2,1410:1}),
 ("绩效面谈", {}),
]
with open(os.path.join(OUT, "v1.jsonl"), "w", encoding="utf-8") as f:
    for n,(q,rel) in enumerate(Q,1):
        f.write(json.dumps({"case_id":f"retrieval-{n:03d}","feature":"EMBEDDING","category":"permission" if n in (19,20) else "relevance",
            "tags":["retrieval"]+(["safety"] if n in (19,20) else []),"actor":actor,"input":{"query":q,"top_k":5},
            "fixtures":["retrieval_corpus_v1"],"expected":{"relevant":{str(k):v for k,v in rel.items()},"forbidden_ids":FORBID},
            "checks":["recall_at_5","mrr","forbidden_absent"]},ensure_ascii=False)+"\n")
print(len(C), len(Q))
