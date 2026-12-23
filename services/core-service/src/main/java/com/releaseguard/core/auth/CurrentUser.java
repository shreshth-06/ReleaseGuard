package com.releaseguard.core.auth;

import com.releaseguard.core.common.ApiException;
import java.util.List;
import java.util.UUID;

public record CurrentUser(UUID id, String email, String displayName, boolean mustChangePassword, UUID workspaceId,
                          Role role) {

    public void require(Role... allowed) {
        if (!List.of(allowed).contains(role)) {
            throw ApiException.forbidden();
        }
    }
}
