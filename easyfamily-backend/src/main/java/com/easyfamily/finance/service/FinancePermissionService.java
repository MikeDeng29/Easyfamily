package com.easyfamily.finance.service;

import com.easyfamily.family.model.Member;
import com.easyfamily.family.service.FamilyAccessService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class FinancePermissionService {

    private final JdbcTemplate jdbcTemplate;
    private final FamilyAccessService familyAccessService;

    public FinancePermissionService(JdbcTemplate jdbcTemplate, FamilyAccessService familyAccessService) {
        this.jdbcTemplate = jdbcTemplate;
        this.familyAccessService = familyAccessService;
    }

    /**
     * Resolves the finance role for the authenticated user, from the family they
     * are currently in (their default family).
     *
     * <ol>
     *   <li>Head of a family with other members: <b>head</b>.</li>
     *   <li>Otherwise, if their phone appears in
     *       {@code family_finance_permission.viewer_phone}: <b>viewer</b> of that
     *       head's data, preferring the head of their own family.</li>
     *   <li>Otherwise, head of a family of one: <b>head</b>. This comes after the
     *       viewer check because every new account gets a family of its own, and a
     *       person granted access before joining should still see the data.</li>
     *   <li>Otherwise the role is <b>none</b>.</li>
     * </ol>
     */
    public FinanceRole resolveRole(String userId, String phone) {
        String familyId = familyAccessService.ensureUserHasFamily(userId, phone);
        List<Member> members = familyAccessService.listMembers(familyId, false);
        boolean isHead = members.stream().anyMatch(m -> m.isHead() && userId.equals(m.userId()));
        if (isHead && members.size() > 1) {
            return new FinanceRole("head", null);
        }

        List<String> grantedBy = jdbcTemplate.queryForList(
                "SELECT head_user_id FROM family_finance_permission WHERE viewer_phone = ? AND head_user_id <> ?" +
                " ORDER BY created_at ASC",
                String.class,
                phone,
                userId
        );
        if (!grantedBy.isEmpty()) {
            String familyHead = members.stream().filter(Member::isHead).map(Member::userId).findFirst().orElse(null);
            return new FinanceRole("viewer", grantedBy.contains(familyHead) ? familyHead : grantedBy.get(0));
        }

        return isHead ? new FinanceRole("head", null) : new FinanceRole("none", null);
    }

    /**
     * Lists the masked phone numbers authorised to view the given head user's
     * financial data.
     */
    public List<String> listViewers(String headUserId) {
        List<String> raw = jdbcTemplate.queryForList(
                "SELECT viewer_phone FROM family_finance_permission WHERE head_user_id = ? ORDER BY created_at ASC",
                String.class,
                headUserId
        );
        return raw.stream().map(FinancePermissionService::maskPhone).toList();
    }

    /**
     * Grants access to the given phone number.  Does nothing if the permission
     * already exists ({@code INSERT IGNORE}).
     */
    public void grantViewer(String headUserId, String viewerPhone) {
        jdbcTemplate.update(
                "INSERT IGNORE INTO family_finance_permission(head_user_id, viewer_phone, created_at)" +
                " VALUES (?, ?, CURRENT_TIMESTAMP)",
                headUserId,
                viewerPhone
        );
    }

    /**
     * Revokes access for the given phone number.
     */
    public void revokeViewer(String headUserId, String viewerPhone) {
        jdbcTemplate.update(
                "DELETE FROM family_finance_permission WHERE head_user_id = ? AND viewer_phone = ?",
                headUserId,
                viewerPhone
        );
    }

    // e.g. "13800138000" -> "138****8000"
    static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
