package com.teamtask.llmgw.credential;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
@Profile("!postgres")
public class InMemoryCredentialAudit implements CredentialAudit {

    private final CopyOnWriteArrayList<CredentialAuditEvent> events = new CopyOnWriteArrayList<>();

    @Override
    public void append(CredentialAuditEvent event) {
        events.add(event);
    }

    public List<CredentialAuditEvent> events() {
        return List.copyOf(events);
    }

    public void clear() {
        events.clear();
    }
}