package com.easyfamily.finance.service;

import com.easyfamily.common.exception.BusinessException;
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

    /** Value of {@code ?view=} that asks for the shared data instead of the caller's own. */
    public static final String VIEW_FAMILY = "family";

    /**
     * Resolves the finance role for the authenticated user, from the family they
     * are currently in (their default family). A grant shows up in
     * {@code headUserId} but never changes a head's role: the grantee isn't asked,
     * so it must not take anything away from them.
     */
    public FinanceRole resolveRole(String userId, String phone) {
        String familyId = familyAccessService.ensureUserHasFamily(userId, phone);
        String familyHead = familyAccessService.listMembers(familyId, false).stream()
                .filter(Member::isHead).map(Member::userId).findFirst().orElse(null);
        String sharedBy = sharedBy(userId, phone, familyHead);
        if (userId.equals(familyHead)) {
            return new FinanceRole("head", sharedBy);
        }
        return new FinanceRole(sharedBy == null ? "none" : "viewer", sharedBy);
    }

    /**
     * Whose finances a read request gets: the caller's own unless it asks for
     * {@code view=family}, which needs a grant.
     */
    public String dataOwner(String userId, String phone, String view) {
        if (!VIEW_FAMILY.equals(view)) {
            return userId;
        }
        String sharedBy = resolveRole(userId, phone).headUserId();
        if (sharedBy == null) {
            throw new BusinessException("FINANCE_ACCESS_DENIED", "no access to family finance");
        }
        return sharedBy;
    }

    /** The person who granted this phone access; the head of the user's own family comes first. */
    private String sharedBy(String userId, String phone, String familyHead) {
        List<String> grantedBy = jdbcTemplate.queryForList(
                "SELECT head_user_id FROM family_finance_permission WHERE viewer_phone = ? AND head_user_id <> ?" +
                " ORDER BY created_at ASC",
                String.class,
                phone,
                userId
        );
        if (grantedBy.isEmpty()) {
            return null;
        }
        return grantedBy.contains(familyHead) ? familyHead : grantedBy.get(0);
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
