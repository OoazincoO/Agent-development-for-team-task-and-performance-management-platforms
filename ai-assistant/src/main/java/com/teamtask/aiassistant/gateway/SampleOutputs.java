package com.teamtask.aiassistant.gateway;

public final class SampleOutputs {

    private SampleOutputs() {
    }

    public static String decomposeOk() {
        return """
                {"needMoreInfo":false,"subtasks":[
                  {"index":0,"title":"澄清导出范围","description":"确认部门与日期筛选","estimateHours":4,"priority":"P2","dependsOn":[],"acceptance":"范围写入说明"},
                  {"index":1,"title":"设计导出接口","description":"定义分页与权限","estimateHours":4,"priority":"P2","dependsOn":[0],"acceptance":"接口评审通过"},
                  {"index":2,"title":"实现导出逻辑","description":"按权限查询并生成文件","estimateHours":6,"priority":"P2","dependsOn":[1],"acceptance":"样例文件可下载"},
                  {"index":3,"title":"补充自动化测试","description":"覆盖权限与空数据","estimateHours":4,"priority":"P2","dependsOn":[2],"acceptance":"测试通过"}
                ],"references":["T-1021"],"notes":""}
                """;
    }

    public static String decomposeCycle() {
        return """
                {"needMoreInfo":false,"subtasks":[
                  {"index":0,"title":"澄清导出范围","description":"确认筛选","estimateHours":4,"priority":"P2","dependsOn":[1],"acceptance":"范围明确"},
                  {"index":1,"title":"设计导出接口","description":"定义接口","estimateHours":4,"priority":"P2","dependsOn":[0],"acceptance":"评审通过"},
                  {"index":2,"title":"实现导出逻辑","description":"生成文件","estimateHours":4,"priority":"P2","dependsOn":[],"acceptance":"可以下载"}
                ],"references":["T-1021"],"notes":""}
                """;
    }

    public static String dailyOk() {
        return """
                {"done":[{"text":"推进日报导出并提交验收","refs":["A1"]}],
                 "inProgress":[{"text":"继续整理导出边界","refs":["A1"]}],
                 "blockers":[],
                 "planTomorrow":[{"text":"完成导出联调","taskRef":"T-1001","suggested":true}],
                 "hours":[{"taskRef":"T-1001","value":3,"needsConfirm":false}],
                 "summary":"今天推进了日报导出。"}
                """;
    }

    public static String dailyUngrounded() {
        return """
                {"done":[{"text":"推进日报导出并提交验收","refs":["A1"]}],
                 "inProgress":[{"text":"继续整理导出边界","refs":["A1"]}],
                 "blockers":[],
                 "planTomorrow":[{"text":"完成导出联调","taskRef":"T-1001","suggested":true}],
                 "hours":[{"taskRef":"T-1001","value":3,"needsConfirm":false}],
                 "summary":"今天完成了 17 项工作。"}
                """;
    }
}
