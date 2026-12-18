package com.teamtask.common.security;

import java.util.Collection;

public enum DataScope {
    SELF,
    DEPT_AND_SUB,
    ALL;

    public static DataScope widest(Collection<String> roles) {
        DataScope best = SELF;
        if (roles == null) {
            return best;
        }
        for (String role : roles) {
            DataScope scope = BuiltinRoles.scopeOf(role);
            if (scope == ALL) {
                return ALL;
            }
            if (scope == DEPT_AND_SUB) {
                best = DEPT_AND_SUB;
            }
        }
        return best;
    }
}
