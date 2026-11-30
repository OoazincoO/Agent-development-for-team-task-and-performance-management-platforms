package com.teamtask.user;

import com.teamtask.common.crypto.FieldCrypto;
import com.teamtask.common.crypto.PasswordPolicy;
import com.teamtask.common.crypto.Totp;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.teamtask.common.security.Roles;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.org.DeptRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Set;

@Service
public class AccountProvisioner {

    public record CreatedUser(long id, String totpSecret) {
    }

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final UserRepository users;
    private final DeptRepository depts;
    private final FieldCrypto crypto;
    private final PasswordEncoder passwords;
    private final SnowflakeIdGenerator ids;
    private final TransactionTemplate required;
    private final TransactionTemplate requiresNew;

    public AccountProvisioner(
            UserRepository users,
            DeptRepository depts,
            FieldCrypto crypto,
            PasswordEncoder passwords,
            SnowflakeIdGenerator ids,
            PlatformTransactionManager transactions) {
        this.users = users;
        this.depts = depts;
        this.crypto = crypto;
        this.passwords = passwords;
        this.ids = ids;
        this.required = new TransactionTemplate(transactions);
        this.requiresNew = new TransactionTemplate(transactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public long createTenant(String code, String name) {
        String normalized = code.trim().toLowerCase(Locale.ROOT);
        long tenantId = ids.next();
        Long previous = TenantContext.get();
        TenantContext.set(tenantId);
        try {
            return requiresNew.execute(status -> {
                users.insertTenant(tenantId, normalized, name.trim());
                users.seedBuiltinPermissions(tenantId);
                return tenantId;
            });
        } catch (DataIntegrityViolationException ex) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "租户编码已存在");
        } finally {
            restore(previous);
        }
    }

    public long createDepartment(long tenantId, Long parentId, String name) {
        long id = ids.next();
        inTenant(tenantId, () -> depts.insert(tenantId, id, parentId, name.trim()));
        return id;
    }

    public CreatedUser createUser(
            long tenantId,
            long deptId,
            String email,
            String name,
            String password,
            String roleCode,
            boolean platformAdmin) {
        PasswordPolicy.check(password);
        if (!Set.of(Roles.SUPER_ADMIN, Roles.DEPT_LEADER, Roles.EMPLOYEE).contains(roleCode)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "角色不合法");
        }
        String trimmedName = name == null ? "" : name.trim();
        if (trimmedName.isEmpty() || trimmedName.length() > 100) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "姓名长度必须在 1 到 100 之间");
        }
        String normalizedEmail = FieldCrypto.normalizeEmail(email);
        if (!normalizedEmail.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "邮箱格式不正确");
        }
        boolean privileged = Roles.SUPER_ADMIN.equals(roleCode) || platformAdmin;
        String secret = privileged ? Totp.randomSecret() : null;
        byte[] totpEnc = secret == null ? null : crypto.encrypt(secret);
        long userId = ids.next();
        inTenant(tenantId, () -> {
            users.insertUser(
                    tenantId,
                    userId,
                    crypto.hmac(normalizedEmail),
                    crypto.encrypt(normalizedEmail),
                    trimmedName,
                    passwords.encode(password),
                    deptId,
                    platformAdmin,
                    secret != null,
                    totpEnc,
                    LocalDate.now(BUSINESS_ZONE));
            users.insertRole(tenantId, userId, roleCode);
        });
        return new CreatedUser(userId, secret);
    }

    private void inTenant(long tenantId, Runnable work) {
        Long previous = TenantContext.get();
        TenantContext.set(tenantId);
        try {
            required.executeWithoutResult(status -> work.run());
        } finally {
            restore(previous);
        }
    }

    private static void restore(Long previous) {
        if (previous == null) {
            TenantContext.clear();
        } else {
            TenantContext.set(previous);
        }
    }
}
