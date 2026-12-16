package com.easyfamily.security;

import com.easyfamily.common.exception.BusinessException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class AuthContext {

    private AuthContext() {
    }

    /** The logged-in user. Device tokens are rejected here, so only user-facing endpoints accept them explicitly. */
    public static UserPrincipal currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
            throw new BusinessException("UNAUTHORIZED", "login required");
        }
        return principal;
    }

    /** The bound device, or null when the caller is not a device. */
    public static DevicePrincipal currentDeviceOrNull() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof DevicePrincipal principal) {
            return principal;
        }
        return null;
    }
}
