package com.teamtask.llmgw.chat;

import com.teamtask.llmgw.provider.ChatMessage;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ChatSessionStore {

    private final ConcurrentHashMap<String, ChatSession> sessions = new ConcurrentHashMap<>();

    public void save(ChatSession session) {
        sessions.put(session.gatewayRequestId(), session);
    }

    public ChatSession get(String gatewayRequestId) {
        return sessions.get(gatewayRequestId);
    }

    public void clear() {
        sessions.clear();
    }
}

record ChatSession(
        String gatewayRequestId,
        String budgetKey,
        String feature,
        long tenantId,
        Long deptId,
        Long userId,
        String traceId,
        String promptId,
        String promptVersion,
        String userAction,
        String sensitivity,
        String trigger,
        RouteSnapshot route,
        List<ChatMessage> messages,
        String lastContent,
        boolean expectJson,
        int repairLimit
) {
}

record RouteSnapshot(String requestedLogical, String logicalModel, String actualModel, boolean thinking, String reasoningEffort,
                     double temperature, int maxTokens, int configVersion) {
}