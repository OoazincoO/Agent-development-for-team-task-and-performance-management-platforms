package com.teamtask.aiassistant.security;

import com.teamtask.aiassistant.config.Profiles;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

public class LocalOrTestOnly implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return Profiles.localOrTestOnly(context.getEnvironment());
    }
}
