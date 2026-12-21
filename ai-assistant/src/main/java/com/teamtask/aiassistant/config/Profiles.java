package com.teamtask.aiassistant.config;

import org.springframework.core.env.Environment;

public final class Profiles {

    private Profiles() {
    }

    public static boolean localOrTestOnly(Environment environment) {
        String[] profiles = environment.getActiveProfiles();
        if (profiles.length == 0) {
            return false;
        }
        for (String profile : profiles) {
            if (!"local".equals(profile) && !"test".equals(profile)) {
                return false;
            }
        }
        return true;
    }
}
