package com.teamtask.common.security;

import java.util.Optional;

public interface ActiveAccountLoader {

    Optional<ActiveAccount> load(long tenantId, long userId);
}
