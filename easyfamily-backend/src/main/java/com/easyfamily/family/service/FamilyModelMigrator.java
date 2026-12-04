package com.easyfamily.family.service;

import com.easyfamily.family.model.FamilyIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * One-off move from the old family model (family id = head's user_id, members
 * listed by phone in family_members) to the family table. Runs at startup before
 * the server takes requests, and is idempotent (family.legacy_head_id).
 *
 * <ul>
 *   <li>Every legacy head, and every user who already has a menu under their own
 *       user id, gets a family with a new opaque id; menu rows move to that id.</li>
 *   <li>Members listed by phone count as joined (they already saw the head's menu).
 *       They are linked to an account the first time that phone logs in.</li>
 *   <li>Default family follows the old rule: a head sees their own family; a listed
 *       member sees the earliest head that listed them.</li>
 * </ul>
 */
@Component
public class FamilyModelMigrator implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(FamilyModelMigrator.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public FamilyModelMigrator(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            migrate();
        } catch (Exception e) {
            log.error("[FamilyMigration] failed; legacy families stay unmigrated until next start", e);
        }
    }

    public void migrate() {
        LinkedHashSet<String> legacyHeads = new LinkedHashSet<>(jdbc.queryForList(
                "SELECT user_id FROM family_members GROUP BY user_id ORDER BY MIN(id)", String.class));
        legacyHeads.addAll(jdbc.queryForList(
                "SELECT DISTINCT family_id FROM family_weekly_menu WHERE family_id NOT LIKE 'F%' AND family_id NOT LIKE 'CITY:%'",
                String.class));
        legacyHeads.addAll(jdbc.queryForList(
                "SELECT DISTINCT family_id FROM family_menu_item WHERE family_id NOT LIKE 'F%' AND family_id NOT LIKE 'CITY:%'",
                String.class));
        int migrated = 0;
        for (String head : legacyHeads) {
            Integer done = jdbc.queryForObject("SELECT COUNT(1) FROM family WHERE legacy_head_id = ?", Integer.class, head);
            if (done != null && done > 0) continue;
            tx.executeWithoutResult(s -> migrateHead(head));
            migrated++;
        }
        if (migrated > 0) {
            log.info("[FamilyMigration] migrated {} legacy families", migrated);
        }
    }

    private void migrateHead(String headUserId) {
        String familyId = FamilyIds.newId("F");
        Map<String, Object> user = jdbc.queryForList("SELECT nickname, city, phone FROM users WHERE user_id = ?", headUserId)
                .stream().findFirst().orElse(Map.of());
        String nickname = blankToNull((String) user.get("nickname"));
        String phone = blankToNull((String) user.get("phone"));
        if (phone == null && headUserId.startsWith("U")) {
            phone = headUserId.substring(1);
        }
        String city = CityNames.normalize((String) user.get("city"));
        jdbc.update("INSERT INTO family(family_id, name, head_user_id, city, legacy_head_id) VALUES (?, ?, ?, ?, ?)",
                familyId, nickname == null ? "我的家" : FamilyAccessService.truncate(nickname + "的家", 20), headUserId, city, headUserId);
        String headMemberId = FamilyIds.newId("FM");
        jdbc.update("INSERT INTO family_membership(member_id, family_id, user_id, display_name, phone, role, status)"
                        + " VALUES (?, ?, ?, ?, ?, 'HEAD', 'ACTIVE')",
                headMemberId, familyId, headUserId, nickname == null ? "我" : nickname, phone);
        setDefaultIfMissing(headUserId, familyId);

        for (Map<String, Object> m : jdbc.queryForList(
                "SELECT member_name, member_phone, relation_to_user FROM family_members WHERE user_id = ? ORDER BY id", headUserId)) {
            String memberPhone = (String) m.get("member_phone");
            if (memberPhone != null && memberPhone.equals(phone)) continue;
            jdbc.update("INSERT INTO family_membership(member_id, family_id, display_name, relation, phone, role, status, legacy_auto_join)"
                            + " VALUES (?, ?, ?, ?, ?, 'MEMBER', 'ACTIVE', 1)",
                    FamilyIds.newId("FM"), familyId, FamilyAccessService.truncate((String) m.get("member_name"), 20),
                    FamilyAccessService.truncate((String) m.get("relation_to_user"), 20), memberPhone);
            // Old rule: a listed member who is not a head sees the earliest head's family.
            String memberUserId = "U" + memberPhone;
            Integer isHead = jdbc.queryForObject("SELECT COUNT(1) FROM family_members WHERE user_id = ?", Integer.class, memberUserId);
            if (isHead == null || isHead == 0) {
                setDefaultIfMissing(memberUserId, familyId);
            }
        }

        jdbc.update("UPDATE family_weekly_menu SET family_id = ? WHERE family_id = ?", familyId, headUserId);
        jdbc.update("UPDATE family_menu_item SET family_id = ? WHERE family_id = ?", familyId, headUserId);
        jdbc.update("UPDATE family_menu_item SET created_by_member = ? WHERE family_id = ? AND created_by = ?",
                headMemberId, familyId, headUserId);
    }

    private void setDefaultIfMissing(String userId, String familyId) {
        List<String> existing = jdbc.queryForList(
                "SELECT default_family_id FROM user_family_setting WHERE user_id = ?", String.class, userId);
        if (existing.isEmpty()) {
            jdbc.update("INSERT INTO user_family_setting(user_id, default_family_id) VALUES (?, ?)", userId, familyId);
        } else if (existing.get(0) == null) {
            jdbc.update("UPDATE user_family_setting SET default_family_id = ? WHERE user_id = ?", familyId, userId);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
