package com.easyfamily.family.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Resolves which family a user belongs to. A family is identified by the
 * head's user_id:
 * <ol>
 *   <li>A user who owns rows in {@code family_members} is a head: family = self.</li>
 *   <li>Otherwise, a user whose phone is listed as some head's
 *       {@code family_members.member_phone} belongs to that head's family
 *       (earliest-added row wins if listed by several heads).</li>
 *   <li>Otherwise the user is a family of one: family = self.</li>
 * </ol>
 */
@Service
public class FamilyGroupService {

    private final JdbcTemplate jdbc;

    public FamilyGroupService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String resolveFamilyId(String userId, String phone) {
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(1) FROM family_members WHERE user_id = ?", Integer.class, userId);
        if (owned != null && owned > 0) {
            return userId;
        }
        if (phone != null && !phone.isBlank()) {
            List<String> heads = jdbc.queryForList(
                    "SELECT user_id FROM family_members WHERE member_phone = ? AND user_id <> ? ORDER BY created_at ASC, id ASC LIMIT 1",
                    String.class, phone, userId);
            if (!heads.isEmpty()) {
                return heads.get(0);
            }
        }
        return userId;
    }

    /** User ids of everyone in the family: the head plus registered users whose phone the head listed. */
    public List<String> listFamilyUserIds(String familyId) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        ids.add(familyId);
        ids.addAll(jdbc.queryForList("""
                SELECT u.user_id FROM users u
                JOIN family_members f ON f.member_phone = u.phone
                WHERE f.user_id = ? AND u.user_id <> ?
                """, String.class, familyId, familyId));
        return new ArrayList<>(ids);
    }

    /**
     * One id per family: every head in {@code family_members} (whether or not
     * they have a users row yet, since login alone does not create one), plus
     * active users who are neither a head nor listed as anyone's member.
     */
    public List<String> listAllFamilyIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>(jdbc.queryForList(
                "SELECT DISTINCT user_id FROM family_members ORDER BY user_id", String.class));
        ids.addAll(jdbc.queryForList("""
                SELECT u.user_id FROM users u
                WHERE u.status = 'ACTIVE'
                  AND NOT EXISTS (SELECT 1 FROM family_members f WHERE f.member_phone = u.phone)
                ORDER BY u.id ASC
                """, String.class));
        return new ArrayList<>(ids);
    }
}
