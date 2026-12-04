package com.easyfamily.family.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.CreateInviteRequest;
import com.easyfamily.family.dto.FamilyDtos.FamilyDetail;
import com.easyfamily.family.dto.FamilyDtos.Invite;
import com.easyfamily.family.dto.FamilyDtos.InvitePreview;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.family.model.Member;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Invite links confirmed in WeChat. Decided 2026-12-04: no phone check on accept
 * for now, so links are single-use and expire after 24 hours.
 */
@Service
public class InviteService {

    static final Duration INVITE_TTL = Duration.ofHours(24);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final FamilyAccessService access;
    private final FamilyService familyService;
    private final Clock clock;
    private final String baseUrl;

    public InviteService(JdbcTemplate jdbc, TransactionTemplate tx, FamilyAccessService access, FamilyService familyService,
                         Clock menuClock, @Value("${easyfamily.invite.base-url:https://api.easyfamily.com/invite/}") String baseUrl) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.access = access;
        this.familyService = familyService;
        this.clock = menuClock;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
    }

    public Invite create(FamilyContext head, CreateInviteRequest req) {
        String memberId;
        boolean created;
        String phone;
        if (req.memberId() != null && !req.memberId().isBlank()) {
            Member m = familyService.requireMember(head.familyId(), req.memberId().trim());
            if (m.userId() != null) {
                throw new BusinessException("FAMILY_ALREADY_MEMBER", "member already has the app");
            }
            memberId = m.memberId();
            created = false;
            phone = req.phone() == null ? m.phone() : FamilyService.validPhone(req.phone());
            // Any earlier link for this member stops working.
            jdbc.update("UPDATE family_invite SET status = 'REVOKED' WHERE member_id = ? AND status = 'PENDING'", memberId);
        } else {
            memberId = familyService.addPendingMember(head, req.displayName(), req.relation(), req.ageBand(), req.phone(),
                    req.guardianConsent());
            created = true;
            phone = FamilyService.validPhone(req.phone());
        }
        String code = FamilyIds.randomCode(32);
        LocalDateTime expires = LocalDateTime.now(clock).plus(INVITE_TTL).withNano(0);
        jdbc.update("INSERT INTO family_invite(code, family_id, member_id, created_member, invited_by, phone, status, expires_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)",
                code, head.familyId(), memberId, created ? 1 : 0, head.memberId(), phone, Timestamp.valueOf(expires));
        return load(code);
    }

    public List<Invite> listPending(FamilyContext head) {
        return jdbc.queryForList("SELECT code FROM family_invite WHERE family_id = ? AND status = 'PENDING' AND expires_at > ? ORDER BY id DESC",
                        String.class, head.familyId(), Timestamp.valueOf(LocalDateTime.now(clock)))
                .stream().map(this::load).toList();
    }

    public void revoke(FamilyContext head, String code) {
        Map<String, Object> row = findRow(code);
        if (row == null || !head.familyId().equals(row.get("family_id"))) {
            throw new BusinessException("INVITE_NOT_FOUND", "invite not found");
        }
        close(row, "REVOKED", null);
    }

    public InvitePreview preview(String code) {
        Invite i = load(code);
        return new InvitePreview(i.familyName(), i.inviterName(), i.displayName(), i.status(), i.expiresAt());
    }

    /** Invites whose phone equals my login phone, for the "切换家庭" page. */
    public List<Invite> mine(String phone) {
        if (phone == null) return List.of();
        return jdbc.queryForList("SELECT code FROM family_invite WHERE phone = ? AND status = 'PENDING' AND expires_at > ? ORDER BY id DESC",
                        String.class, phone, Timestamp.valueOf(LocalDateTime.now(clock)))
                .stream().map(this::load).toList();
    }

    public FamilyDetail accept(String userId, String phone, String code, boolean setDefault) {
        access.ensureUserHasFamily(userId, phone);
        Map<String, Object> row = requireUsable(code);
        String familyId = (String) row.get("family_id");
        String memberId = (String) row.get("member_id");
        if (access.findActiveMembershipOfUser(familyId, userId) != null) {
            throw new BusinessException("FAMILY_ALREADY_MEMBER", "already a member");
        }
        Boolean ok = tx.execute(s -> {
            int claimed = jdbc.update("UPDATE family_invite SET status = 'ACCEPTED', responded_by = ?, responded_at = ?"
                            + " WHERE code = ? AND status = 'PENDING'",
                    userId, Timestamp.valueOf(LocalDateTime.now(clock)), code);
            if (claimed == 0) {
                return false; // someone else used it a moment ago
            }
            jdbc.update("UPDATE family_membership SET user_id = ?, status = 'ACTIVE', updated_at = CURRENT_TIMESTAMP WHERE member_id = ?",
                    userId, memberId);
            return true;
        });
        if (!Boolean.TRUE.equals(ok)) {
            throw new BusinessException("INVITE_USED", "invite already used");
        }
        if (setDefault) {
            access.setDefaultFamily(userId, familyId);
        }
        return familyService.detail(access.forUser(userId, phone, familyId));
    }

    public void decline(String userId, String code) {
        Map<String, Object> row = requireUsable(code);
        close(row, "DECLINED", userId);
    }

    // ---------------------------------------------------------------- helpers

    private void close(Map<String, Object> row, String status, String userId) {
        tx.executeWithoutResult(s -> {
            int n = jdbc.update("UPDATE family_invite SET status = ?, responded_by = ?, responded_at = ? WHERE code = ? AND status = 'PENDING'",
                    status, userId, Timestamp.valueOf(LocalDateTime.now(clock)), row.get("code"));
            if (n > 0 && ((Number) row.get("created_member")).intValue() == 1) {
                jdbc.update("UPDATE family_membership SET status = 'REMOVED', updated_at = CURRENT_TIMESTAMP"
                        + " WHERE member_id = ? AND status = 'PENDING'", row.get("member_id"));
            }
        });
    }

    private Map<String, Object> requireUsable(String code) {
        Map<String, Object> row = findRow(code);
        if (row == null) {
            throw new BusinessException("INVITE_NOT_FOUND", "invite not found");
        }
        String status = effectiveStatus(row);
        if ("EXPIRED".equals(status)) {
            throw new BusinessException("INVITE_EXPIRED", "invite expired");
        }
        if (!"PENDING".equals(status)) {
            throw new BusinessException("INVITE_USED", "invite no longer valid");
        }
        return row;
    }

    private Map<String, Object> findRow(String code) {
        if (code == null || code.length() > 64) return null;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM family_invite WHERE code = ?", code);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String effectiveStatus(Map<String, Object> row) {
        String status = (String) row.get("status");
        LocalDateTime expires = ((Timestamp) row.get("expires_at")).toLocalDateTime();
        if ("PENDING".equals(status) && !expires.isAfter(LocalDateTime.now(clock))) {
            return "EXPIRED";
        }
        return status;
    }

    private Invite load(String code) {
        Map<String, Object> row = findRow(code);
        if (row == null) {
            throw new BusinessException("INVITE_NOT_FOUND", "invite not found");
        }
        String familyId = (String) row.get("family_id");
        Map<String, String> names = access.memberNames(familyId);
        return new Invite(
                code,
                baseUrl + code,
                familyId,
                access.familyName(familyId),
                (String) row.get("member_id"),
                names.get((String) row.get("member_id")),
                names.get((String) row.get("invited_by")),
                FamilyIds.maskPhone((String) row.get("phone")),
                effectiveStatus(row),
                ((Timestamp) row.get("expires_at")).toLocalDateTime().toString());
    }
}
