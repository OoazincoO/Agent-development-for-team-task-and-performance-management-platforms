package com.teamtask.app.bootstrap;

import com.teamtask.app.config.AppProperties;
import com.teamtask.auth.LoginRepository;
import com.teamtask.common.crypto.PasswordPolicy;
import com.teamtask.common.security.Roles;
import com.teamtask.user.AccountProvisioner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

@Component
@Profile("local")
@ConditionalOnProperty(prefix = "app.bootstrap", name = "enabled", havingValue = "true")
public class LocalDirectorySeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LocalDirectorySeeder.class);
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private final AppProperties properties;
    private final AccountProvisioner provisioner;
    private final LoginRepository logins;

    public LocalDirectorySeeder(AppProperties properties, AccountProvisioner provisioner, LoginRepository logins) {
        this.properties = properties;
        this.provisioner = provisioner;
        this.logins = logins;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        AppProperties.Bootstrap bootstrap = properties.getBootstrap();
        if (logins.findTenantId(bootstrap.getTenantCode()).isPresent()) {
            log.info("local directory already exists for tenant {}", bootstrap.getTenantCode());
            return;
        }
        String password = bootstrap.getPassword();
        if (password == null || password.isBlank()) {
            password = generatePassword();
        }
        PasswordPolicy.check(password);
        long tenantId = provisioner.createTenant(bootstrap.getTenantCode(), bootstrap.getTenantName());
        long rootId = provisioner.createDepartment(tenantId, null, "总部");
        long engineeringId = provisioner.createDepartment(tenantId, rootId, "研发部");
        AccountProvisioner.CreatedUser admin = provisioner.createUser(
                tenantId, rootId, bootstrap.getAdminEmail(), "系统管理员", password, Roles.SUPER_ADMIN, true);
        provisioner.createUser(
                tenantId, engineeringId, bootstrap.getLeaderEmail(), "部门负责人", password, Roles.DEPT_LEADER, false);
        provisioner.createUser(
                tenantId, engineeringId, bootstrap.getEmployeeEmail(), "员工", password, Roles.EMPLOYEE, false);
        Path path = Path.of(".local", "bootstrap-admin.txt");
        Files.createDirectories(path.getParent());
        Files.writeString(path, """
                tenant_code=%s
                password=%s
                admin_email=%s
                leader_email=%s
                employee_email=%s
                totp_secret=%s
                """.formatted(
                bootstrap.getTenantCode(),
                password,
                bootstrap.getAdminEmail(),
                bootstrap.getLeaderEmail(),
                bootstrap.getEmployeeEmail(),
                admin.totpSecret()));
        path.toFile().setReadable(false, false);
        path.toFile().setReadable(true, true);
        log.info("local bootstrap credentials written to {}", path.toAbsolutePath());
    }

    private static String generatePassword() {
        SecureRandom random = new SecureRandom();
        StringBuilder value = new StringBuilder("Aa1");
        for (int i = 0; i < 17; i++) {
            value.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return value.toString();
    }
}
