package com.teamtask.app.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoleProvisionerTest {

    @Test
    void refusesABlankPasswordOrTheGroupRoleNameBeforeOpeningAConnection() {
        RoleProvisioner provisioner = new RoleProvisioner();
        assertThatThrownBy(() -> provisioner.ensure(null, "app_login", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_DB_PASSWORD");
        assertThatThrownBy(() -> provisioner.ensure(null, "app_login", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_DB_PASSWORD");
        assertThatThrownBy(() -> provisioner.ensure(null, "app_rw", "local-demo-only"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_DB_USER");
    }
}
