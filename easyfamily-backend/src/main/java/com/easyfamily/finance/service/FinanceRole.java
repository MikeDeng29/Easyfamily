package com.easyfamily.finance.service;

/**
 * A user's role in the finances of the family they are currently in, plus whose
 * finances were shared with them. Neither affects access to their own data.
 *
 * <ul>
 *   <li>{@code role}: {@code "head"} of their family, {@code "viewer"} (not head, but
 *       someone shared their finances with them) or {@code "none"}</li>
 *   <li>{@code headUserId}: whoever shared their finances with this user, or
 *       {@code null}. A head can have one too.</li>
 * </ul>
 */
public record FinanceRole(String role, String headUserId) {

    public boolean isHead() {
        return "head".equals(role);
    }
}
