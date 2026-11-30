package com.teamtask.app;

import com.teamtask.common.crypto.Totp;
import com.teamtask.common.security.Roles;
import com.teamtask.user.AccountProvisioner;

import java.time.Instant;

public final class DirectorySeed {

    public final String tenantCode;
    public final long tenantId;
    public final long rootDeptId;
    public final long engineeringDeptId;
    public final long salesDeptId;
    public final long adminId;
    public final String adminEmail;
    public final String adminTotp;
    public final long leaderId;
    public final String leaderEmail;
    public final long engineerId;
    public final String engineerEmail;
    public final long salesId;
    public final String salesEmail;
    public final String password = "Passw0rd!";

    private DirectorySeed(
            String tenantCode,
            long tenantId,
            long rootDeptId,
            long engineeringDeptId,
            long salesDeptId,
            long adminId,
            String adminEmail,
            String adminTotp,
            long leaderId,
            String leaderEmail,
            long engineerId,
            String engineerEmail,
            long salesId,
            String salesEmail) {
        this.tenantCode = tenantCode;
        this.tenantId = tenantId;
        this.rootDeptId = rootDeptId;
        this.engineeringDeptId = engineeringDeptId;
        this.salesDeptId = salesDeptId;
        this.adminId = adminId;
        this.adminEmail = adminEmail;
        this.adminTotp = adminTotp;
        this.leaderId = leaderId;
        this.leaderEmail = leaderEmail;
        this.engineerId = engineerId;
        this.engineerEmail = engineerEmail;
        this.salesId = salesId;
        this.salesEmail = salesEmail;
    }

    public static DirectorySeed create(AccountProvisioner provisioner, String prefix) {
        String tenantCode = (prefix + Long.toUnsignedString(System.nanoTime(), 36)).toLowerCase();
        long tenantId = provisioner.createTenant(tenantCode, "测试租户");
        long rootId = provisioner.createDepartment(tenantId, null, "总部");
        long engineeringId = provisioner.createDepartment(tenantId, rootId, "研发");
        long salesId = provisioner.createDepartment(tenantId, rootId, "销售");
        String adminEmail = "admin@" + tenantCode + ".example";
        String leaderEmail = "leader@" + tenantCode + ".example";
        String engineerEmail = "eng@" + tenantCode + ".example";
        String salesEmail = "sales@" + tenantCode + ".example";
        AccountProvisioner.CreatedUser admin = provisioner.createUser(
                tenantId, engineeringId, adminEmail, "超管", "Passw0rd!", Roles.SUPER_ADMIN, true);
        AccountProvisioner.CreatedUser leader = provisioner.createUser(
                tenantId, engineeringId, leaderEmail, "负责人", "Passw0rd!", Roles.DEPT_LEADER, false);
        AccountProvisioner.CreatedUser engineer = provisioner.createUser(
                tenantId, engineeringId, engineerEmail, "工程师", "Passw0rd!", Roles.EMPLOYEE, false);
        AccountProvisioner.CreatedUser sales = provisioner.createUser(
                tenantId, salesId, salesEmail, "销售", "Passw0rd!", Roles.EMPLOYEE, false);
        return new DirectorySeed(
                tenantCode, tenantId, rootId, engineeringId, salesId,
                admin.id(), adminEmail, admin.totpSecret(),
                leader.id(), leaderEmail,
                engineer.id(), engineerEmail,
                sales.id(), salesEmail);
    }

    public String adminOtp() {
        int code = Totp.code(Totp.decodeBase32(adminTotp), Instant.now().getEpochSecond() / 30);
        return "%06d".formatted(code);
    }
}
