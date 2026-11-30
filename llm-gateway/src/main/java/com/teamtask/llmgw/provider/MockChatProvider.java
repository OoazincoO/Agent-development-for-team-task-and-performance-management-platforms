package com.teamtask.llmgw.provider;

import org.springframework.stereotype.Component;

@Component
public class MockChatProvider implements ChatProvider {

    public static final String INVALID_MARKER = "MOCK_INVALID_JSON";
    public static final String REPAIR_MARKER = "请只输出修正后的完整 json";

    @Override
    public ProviderResult complete(ProviderChatRequest request) {
        boolean repair = request.messages().stream().anyMatch(message -> contains(message, REPAIR_MARKER));
        boolean invalid = request.expectJson() && request.messages().stream().anyMatch(message -> contains(message, INVALID_MARKER));
        String content;
        if (repair) {
            content = "{\"repaired\":true}";
        } else if (invalid) {
            content = "   ";
        } else if (request.thinkingEnabled()) {
            content = "【模拟推理模型】这是一条模拟回复。";
        } else {
            content = "【模拟对话模型】这是一条模拟回复。";
        }
        int reasoning = request.thinkingEnabled() ? 16 : 0;
        int visible = content.codePointCount(0, content.length());
        return new ProviderResult(content, "stop", 4, 6, visible + reasoning, reasoning,
                request.thinkingEnabled(), false);
    }

    private static boolean contains(ChatMessage message, String marker) {
        return message.content() != null && message.content().contains(marker);
    }
}