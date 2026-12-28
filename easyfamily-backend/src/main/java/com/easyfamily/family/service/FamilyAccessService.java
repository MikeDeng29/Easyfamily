package com.easyfamily.family.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.family.model.Member;
import com.easyfamily.security.AuthContext;
import com.easyfamily.security.DevicePrincipal;
import com.easyfamily.security.UserPrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

/**
 * Family membership lookups and the "who is acting on which family" resolution
 * every family-aware endpoint goes through.
 */
@Service
public class FamilyAccessService {

    public static final String ACTING_MEMBER_HEADER = "X-Acting-Member";

    static final String MEMBER_COLUMNS =
            "member_id, family_id, user_id, display_name, relation, age_band, phone, role, status, weekday_meals, weekend_meals";

    static final RowMapper<Member> MEMBER_MAPPER = (rs, n) -> new Member(
            rs.getString("member_id"),
            rs.getString("family_id"),
            rs.getString("user_id"),
            rs.getString("display_name"),
            rs.getString("relation"),
            rs.getString("age_band"),
            rs.getString("phone"),
            rs.getString("role"),
            rs.getString("status"),
            rs.getString("weekday_meals"),
            rs.getString("weekend_meals"));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public FamilyAccessService(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    // ------------------------------------------------------------- resolution

    /** Logged-in user acting on {@code familyId} (null/blank/"current" = default family). */
    public FamilyContext forUser(String userId, String phone, String familyId) {
        String defaultFamily = ensureUserHasFamily(userId, phone);
        String target = familyId == null || familyId.isBlank() || "current".equals(familyId) ? defaultFamily : familyId.trim();
        Member me = findActiveMembershipOfUser(target, userId);
        if (me == null) {
            throw new BusinessException("FAMILY_NOT_FOUND", "family not found");
        }
        return new FamilyContext(target, familyName(target), userId, null, me);
    }

    public FamilyContext forHead(String userId, String phone, String familyId) {
        FamilyContext ctx = forUser(userId, phone, familyId);
        if (!ctx.isHead()) {
            throw new BusinessException("FAMILY_HEAD_REQUIRED", "only the head can do this");
        }
        return ctx;
    }

    /** Current caller: a user (with optional familyId) or a bound device (with optional acting member). */
    public FamilyContext currentActor(String familyId, String actingMemberId, boolean requireActingMember) {
        DevicePrincipal device = AuthContext.currentDeviceOrNull();
        if (device != null) {
            Member acting = null;
            if (actingMemberId != null && !actingMemberId.isBlank()) {
                acting = findMember(device.familyId(), actingMemberId.trim());
                if (acting == null || !acting.isActive()) {
                    throw new BusinessException("DEVICE_MEMBER_REQUIRED", "acting member not in family");
                }
            } else if (requireActingMember) {
                throw new BusinessException("DEVICE_MEMBER_REQUIRED", "X-Acting-Member required");
            }
            return new FamilyContext(device.familyId(), familyName(device.familyId()), null, device.deviceId(), acting);
        }
        UserPrincipal user = AuthContext.currentUser();
        return forUser(user.userId(), user.phone(), familyId);
    }

    /** Rejects device callers for actions only people on their own phones may take. */
    public static void requireNotDevice(FamilyContext ctx) {
        if (ctx.isDevice()) {
            throw new BusinessException("DEVICE_ACTION_NOT_ALLOWED", "not allowed on shared device");
        }
    }

    // --------------------------------------------------------------- bootstrap

    /**
     * Makes sure the user belongs to at least one family and has a valid default.
     * First call for a brand-new user creates "<昵称>的家" with them as head.
     * Returns the default family id.
     */
    public String ensureUserHasFamily(String userId, String phone) {
        claimLegacyMemberships(userId, phone);
        String current = validDefaultFamily(userId);
        return current != null ? current : tx.execute(s -> pickOrCreateFamily(userId, phone));
    }

    /** The default family, or null when none is set or the user is no longer in it. */
    private String validDefaultFamily(String userId) {
        String current = defaultFamilyOf(userId);
        return current != null && findActiveMembershipOfUser(current, userId) != null ? current : null;
    }

    /**
     * The app sends several requests at once on first launch, and each may get here.
     * The settings row is written first so they queue on it: the first one creates
     * the family, the others then find it.
     */
    private String pickOrCreateFamily(String userId, String phone) {
        jdbc.update("INSERT INTO user_family_setting(user_id) VALUES (?) ON DUPLICATE KEY UPDATE updated_at = CURRENT_TIMESTAMP", userId);
        String current = validDefaultFamily(userId);
        if (current != null) {
            return current;
        }
        List<Member> mine = jdbc.query("SELECT " + MEMBER_COLUMNS
                + " FROM family_membership WHERE user_id = ? AND status = 'ACTIVE' ORDER BY CASE role WHEN 'HEAD' THEN 0 ELSE 1 END, id",
                MEMBER_MAPPER, userId);
        if (mine.isEmpty()) {
            String created = createFamily(userId, phone, null);
            setDefaultFamily(userId, created);
            return created;
        }
        String pick = mine.get(0).familyId(); // head family first
        setDefaultFamily(userId, pick);
        return pick;
    }

    /** Legacy members listed by phone before the revamp count as joined: link them on first sight. */
    private void claimLegacyMemberships(String userId, String phone) {
        if (phone == null || phone.isBlank()) {
            return;
        }
        // Read first, then update by id: MySQL can't update a table it also reads in a subquery.
        List<String> unclaimed = jdbc.queryForList("""
                SELECT m.member_id FROM family_membership m
                WHERE m.user_id IS NULL AND m.phone = ? AND m.legacy_auto_join = 1 AND m.status = 'ACTIVE'
                  AND NOT EXISTS (SELECT 1 FROM family_membership o WHERE o.family_id = m.family_id AND o.user_id = ?)
                """, String.class, phone, userId);
        for (String memberId : unclaimed) {
            jdbc.update("UPDATE family_membership SET user_id = ?, updated_at = CURRENT_TIMESTAMP WHERE member_id = ? AND user_id IS NULL",
                    userId, memberId);
        }
    }

    public String createFamily(String userId, String phone, String name) {
        String familyName = name;
        if (familyName == null || familyName.isBlank()) {
            String nick = nicknameOf(userId);
            familyName = nick == null ? "我的家" : nick + "的家";
        }
        String headName = nicknameOf(userId);
        String familyId = FamilyIds.newId("F");
        String city = userCity(userId);
        final String fname = familyName;
        tx.executeWithoutResult(s -> {
            jdbc.update("INSERT INTO family(family_id, name, head_user_id, city) VALUES (?, ?, ?, ?)",
                    familyId, truncate(fname, 20), userId, city);
            jdbc.update("INSERT INTO family_membership(member_id, family_id, user_id, display_name, phone, role, status)"
                            + " VALUES (?, ?, ?, ?, ?, 'HEAD', 'ACTIVE')",
                    FamilyIds.newId("FM"), familyId, userId, headName == null ? "我" : headName, phone);
        });
        return familyId;
    }

    // ----------------------------------------------------------------- lookups

    public String familyName(String familyId) {
        List<String> names = jdbc.queryForList("SELECT name FROM family WHERE family_id = ?", String.class, familyId);
        return names.isEmpty() ? null : names.get(0);
    }

    public Member findMember(String familyId, String memberId) {
        List<Member> rows = jdbc.query("SELECT " + MEMBER_COLUMNS + " FROM family_membership WHERE family_id = ? AND member_id = ?",
                MEMBER_MAPPER, familyId, memberId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Member findActiveMembershipOfUser(String familyId, String userId) {
        List<Member> rows = jdbc.query("SELECT " + MEMBER_COLUMNS
                        + " FROM family_membership WHERE family_id = ? AND user_id = ? AND status = 'ACTIVE'",
                MEMBER_MAPPER, familyId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Active and pending members, head first. */
    public List<Member> listMembers(String familyId, boolean includePending) {
        return jdbc.query("SELECT " + MEMBER_COLUMNS + " FROM family_membership WHERE family_id = ? AND status IN ("
                        + (includePending ? "'ACTIVE','PENDING'" : "'ACTIVE'")
                        + ") ORDER BY CASE role WHEN 'HEAD' THEN 0 ELSE 1 END, id",
                MEMBER_MAPPER, familyId);
    }

    /**
     * Member id to user id for legacy members who haven't opened the app since the
     * revamp, so {@link #claimLegacyMemberships} hasn't linked them yet. The id is
     * the one login gives that phone; there may be no users row for it.
     * Not for other members: anyone could type a stranger's phone there.
     */
    public Map<String, String> unclaimedLegacyAccounts(String familyId) {
        Map<String, String> accounts = new java.util.HashMap<>();
        for (Map<String, Object> m : jdbc.queryForList("SELECT member_id, phone FROM family_membership WHERE family_id = ?"
                + " AND user_id IS NULL AND legacy_auto_join = 1 AND status = 'ACTIVE' AND phone IS NOT NULL AND phone <> ''", familyId)) {
            String userId = "U" + m.get("phone");
            if (findActiveMembershipOfUser(familyId, userId) == null) {
                accounts.put((String) m.get("member_id"), userId);
            }
        }
        return accounts;
    }

    /** Display names for member ids (any status, so departed members still show on dishes they added). */
    public Map<String, String> memberNames(String familyId) {
        Map<String, String> names = new java.util.HashMap<>();
        jdbc.query("SELECT member_id, display_name FROM family_membership WHERE family_id = ?",
                rs -> {
                    names.put(rs.getString("member_id"), rs.getString("display_name"));
                }, familyId);
        return names;
    }

    public String defaultFamilyOf(String userId) {
        List<String> rows = jdbc.queryForList(
                "SELECT default_family_id FROM user_family_setting WHERE user_id = ?", String.class, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public void setDefaultFamily(String userId, String familyId) {
        int n = jdbc.update("UPDATE user_family_setting SET default_family_id = ?, updated_at = CURRENT_TIMESTAMP WHERE user_id = ?",
                familyId, userId);
        if (n == 0) {
            jdbc.update("INSERT INTO user_family_setting(user_id, default_family_id) VALUES (?, ?)", userId, familyId);
        }
    }

    /**
     * Families someone actually looks at: the default family of at least one active
     * app member. A user's untouched auto-created family (e.g. after they joined
     * another one) is skipped, so the Sunday job doesn't pay for menus nobody sees.
     */
    public List<String> listFamiliesInUse() {
        return jdbc.queryForList("""
                SELECT f.family_id FROM family f
                WHERE EXISTS (SELECT 1 FROM user_family_setting s
                              JOIN family_membership m ON m.user_id = s.user_id AND m.family_id = s.default_family_id
                              WHERE s.default_family_id = f.family_id AND m.status = 'ACTIVE')
                   OR EXISTS (SELECT 1 FROM family_membership m
                              WHERE m.family_id = f.family_id AND m.status = 'ACTIVE' AND m.user_id IS NULL AND m.legacy_auto_join = 1)
                ORDER BY f.id
                """, String.class);
    }

    public String nicknameOf(String userId) {
        List<String> rows = jdbc.queryForList("SELECT nickname FROM users WHERE user_id = ?", String.class, userId);
        String n = rows.isEmpty() ? null : rows.get(0);
        return n == null || n.isBlank() ? null : n.trim();
    }

    public String userCity(String userId) {
        List<String> rows = jdbc.queryForList("SELECT city FROM users WHERE user_id = ?", String.class, userId);
        String c = rows.isEmpty() ? null : rows.get(0);
        return c == null || c.isBlank() ? null : CityNames.normalize(c);
    }

    static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
