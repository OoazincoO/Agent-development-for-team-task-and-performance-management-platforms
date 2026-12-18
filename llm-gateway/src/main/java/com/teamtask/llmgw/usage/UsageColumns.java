package com.teamtask.llmgw.usage;

import java.util.Locale;

/**
 * 只转换写入 {@code obs.llm_usage} 的列。对外 API 仍使用小写逻辑名。
 */
final class UsageColumns {

    private UsageColumns() {
    }

    /**
     * 度量约束只接受 CHAT、REASONER、EMBEDDING、RULE_TEMPLATE。
     * {@code call_mode} 不在这里改，MOCK 原样写入。
     */
    static String logicalModel(String logicalModel) {
        if (logicalModel == null) {
            return null;
        }
        return logicalModel.toUpperCase(Locale.ROOT);
    }
}
