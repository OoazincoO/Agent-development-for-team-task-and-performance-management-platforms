package com.teamtask.user;

import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.ActiveAccountLoader;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;

@Service
public class ActiveAccountLoaderImpl implements ActiveAccountLoader {

    private final UserRepository users;

    public ActiveAccountLoaderImpl(UserRepository users) {
        this.users = users;
    }

    @Override
    @Transactional
    public Optional<ActiveAccount> load(long tenantId, long userId) {
        return users.find(tenantId, userId).map(row -> new ActiveAccount(
                row.id(),
                row.tenantId(),
                row.deptId(),
                row.name(),
                row.status(),
                row.scopeVer(),
                row.platformAdmin(),
                Set.copyOf(users.rolesOf(tenantId, userId)),
                Set.copyOf(users.permissionsOf(tenantId, userId))));
    }
}
