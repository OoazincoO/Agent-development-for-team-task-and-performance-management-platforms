package com.teamtask.app.web;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class SecurityMetrics {

    private final Counter identityMismatch;
    private final Counter missingTenant;

    public SecurityMetrics(MeterRegistry registry) {
        this.identityMismatch = Counter.builder("gateway.identity.mismatch")
                .description("Tenant or department header disagreed with the access token")
                .register(registry);
        this.missingTenant = Counter.builder("db.tenant.context.missing")
                .description("Query failed because app.tenant_id was not set")
                .register(registry);
    }

    public void identityMismatch() {
        identityMismatch.increment();
    }

    public void missingTenant() {
        missingTenant.increment();
    }
}
