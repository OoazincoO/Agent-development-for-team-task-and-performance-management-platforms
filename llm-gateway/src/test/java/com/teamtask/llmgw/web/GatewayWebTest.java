package com.teamtask.llmgw.web;

import com.teamtask.llmgw.chat.ChatSessionStore;
import com.teamtask.llmgw.chat.RepairBudget;
import com.teamtask.llmgw.config.RuntimeSettings;
import com.teamtask.llmgw.credential.InMemoryCredentialAudit;
import com.teamtask.llmgw.credential.InMemoryModelCredentialRepository;
import com.teamtask.llmgw.credential.UpstreamHealth;
import com.teamtask.llmgw.provider.ReplayStore;
import com.teamtask.llmgw.usage.InMemoryLlmUsageStore;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class GatewayWebTest {

    @Autowired
    MockMvc mockMvc;
    @Autowired
    RuntimeSettings settings;
    @Autowired
    InMemoryModelCredentialRepository credentials;
    @Autowired
    InMemoryLlmUsageStore usage;
    @Autowired
    ChatSessionStore sessions;
    @Autowired
    RepairBudget repairs;
    @Autowired
    UpstreamHealth upstreamHealth;
    @Autowired
    ReplayStore replayStore;
    @Autowired
    InMemoryCredentialAudit credentialAudit;

    @BeforeEach
    void resetGateway() {
        settings.restoreFactoryDefaults();
        credentials.clear();
        usage.clear();
        sessions.clear();
        repairs.clear();
        upstreamHealth.clear();
        replayStore.clear();
        credentialAudit.clear();
    }
}