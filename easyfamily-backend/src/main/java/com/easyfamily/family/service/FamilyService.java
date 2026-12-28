package com.easyfamily.family.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.AddMemberRequest;
import com.easyfamily.family.dto.FamilyDtos.Diet;
import com.easyfamily.family.dto.FamilyDtos.FamilyDetail;
import com.easyfamily.family.dto.FamilyDtos.FamilyMember;
import com.easyfamily.family.dto.FamilyDtos.FamilyMemberCreateRequest;
import com.easyfamily.family.dto.FamilyDtos.FamilyMemberItem;
import com.easyfamily.family.dto.FamilyDtos.FamilyMemberUpdateRequest;
import com.easyfamily.family.dto.FamilyDtos.FamilySummary;
import com.easyfamily.family.dto.FamilyDtos.UpdateDietRequest;
import com.easyfamily.family.dto.FamilyDtos.UpdateMemberRequest;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.family.model.Member;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Families, members and each member's 忌口/过敏. Feature-neutral: no menu fields here. */
@Service
public class FamilyService {

    public static final Set<String> RELATIONS = Set.of("SPOUSE", "CHILD", "PARENT", "SIBLING", "GRANDPARENT", "OTHER");
    public static final Set<String> AGE_BANDS = Set.of("CHILD", "TEEN", "ADULT", "SENIOR");
    private static final Pattern PHONE = Pattern.compile("^1\\d{10}$");
    private static final int MAX_DIET_ITEMS = 20;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final FamilyAccessService access;

    public FamilyService(JdbcTemplate jdbc, TransactionTemplate tx, FamilyAccessService access) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.access = access;
    }

    // --------------------------------------------------------------- families

    public List<FamilySummary> listFamilies(String userId, String phone) {
        String defaultFamily = access.ensureUserHasFamily(userId, phone);
        List<Member> mine = jdbc.query("SELECT " + FamilyAccessService.MEMBER_COLUMNS
                        + " FROM family_membership WHERE user_id = ? AND status = 'ACTIVE' ORDER BY id",
                FamilyAccessService.MEMBER_MAPPER, userId);
        List<FamilySummary> out = new ArrayList<>();
        for (Member m : mine) {
            List<Member> all = access.listMembers(m.familyId(), true);
            String headName = all.stream().filter(Member::isHead).map(Member::displayName).findFirst().orElse(null);
            int active = (int) all.stream().filter(Member::isActive).count();
            out.add(new FamilySummary(m.familyId(), access.familyName(m.familyId()), m.role(), m.memberId(),
                    m.familyId().equals(defaultFamily), headName, active, all.size() - active));
        }
        return out;
    }

    public FamilyDetail detail(FamilyContext ctx) {
        String defaultFamily = access.defaultFamilyOf(ctx.userId());
        List<FamilyMember> members = access.listMembers(ctx.familyId(), true).stream()
                .map(m -> toView(m, ctx))
                .toList();
        return new FamilyDetail(ctx.familyId(), ctx.familyName(), ctx.member().role(), ctx.memberId(),
                ctx.familyId().equals(defaultFamily), members);
    }

    public FamilyDetail create(String userId, String phone, String name) {
        access.ensureUserHasFamily(userId, phone);
        String familyId = access.createFamily(userId, phone, validName(name, true));
        return detail(access.forUser(userId, phone, familyId));
    }

    public void setDefault(String userId, String phone, String familyId) {
        FamilyContext ctx = access.forUser(userId, phone, familyId);
        access.setDefaultFamily(userId, ctx.familyId());
    }

    public FamilyDetail rename(FamilyContext head, String name) {
        String valid = validName(name, false);
        jdbc.update("UPDATE family SET name = ?, updated_at = CURRENT_TIMESTAMP WHERE family_id = ?", valid, head.familyId());
        return detail(new FamilyContext(head.familyId(), valid, head.userId(), null, head.member()));
    }

    public void transferHead(FamilyContext head, String memberId) {
        Member target = access.findMember(head.familyId(), memberId);
        if (target == null || !target.isActive() || target.userId() == null || target.memberId().equals(head.memberId())) {
            throw new BusinessException("FAMILY_TRANSFER_INVALID", "target must be an active app member");
        }
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE family_membership SET role = 'MEMBER', updated_at = CURRENT_TIMESTAMP WHERE member_id = ?", head.memberId());
            jdbc.update("UPDATE family_membership SET role = 'HEAD', updated_at = CURRENT_TIMESTAMP WHERE member_id = ?", target.memberId());
            jdbc.update("UPDATE family SET head_user_id = ?, updated_at = CURRENT_TIMESTAMP WHERE family_id = ?", target.userId(), head.familyId());
        });
    }

    public void leave(FamilyContext ctx) {
        if (ctx.isHead()) {
            throw new BusinessException("FAMILY_HEAD_CANNOT_LEAVE", "transfer head first");
        }
        endMembership(ctx.member(), Member.STATUS_LEFT);
    }

    // ---------------------------------------------------------------- members

    public FamilyMember addMember(FamilyContext head, AddMemberRequest req) {
        String name = validMemberName(req.displayName());
        String relation = validRelation(req.relation());
        String ageBand = validAgeBand(req.ageBand());
        String phone = validPhone(req.phone());
        requireChildConsent(ageBand, req.guardianConsent());
        String memberId = FamilyIds.newId("FM");
        jdbc.update("INSERT INTO family_membership(member_id, family_id, display_name, relation, age_band, phone, role, status)"
                        + " VALUES (?, ?, ?, ?, ?, ?, 'MEMBER', 'ACTIVE')",
                memberId, head.familyId(), name, relation, ageBand, phone);
        return toView(access.findMember(head.familyId(), memberId), head);
    }

    /** Creates a PENDING member for an invite. */
    String addPendingMember(FamilyContext head, String displayName, String relation, String ageBand, String phone,
                            Boolean guardianConsent) {
        String validAge = validAgeBand(ageBand);
        requireChildConsent(validAge, guardianConsent);
        String memberId = FamilyIds.newId("FM");
        jdbc.update("INSERT INTO family_membership(member_id, family_id, display_name, relation, age_band, phone, role, status)"
                        + " VALUES (?, ?, ?, ?, ?, ?, 'MEMBER', 'PENDING')",
                memberId, head.familyId(), validMemberName(displayName), validRelation(relation), validAge, validPhone(phone));
        return memberId;
    }

    public FamilyMember updateMember(FamilyContext ctx, String memberId, UpdateMemberRequest req) {
        Member target = requireMember(ctx.familyId(), memberId);
        boolean self = target.memberId().equals(ctx.memberId());
        if (!ctx.isHead() && !self) {
            throw new BusinessException("FAMILY_EDIT_FORBIDDEN", "can only edit yourself");
        }
        String name = req.displayName() == null ? target.displayName() : validMemberName(req.displayName());
        String relation = req.relation() == null ? target.relation() : validRelation(req.relation());
        String ageBand = req.ageBand() == null ? target.ageBand() : validAgeBand(req.ageBand());
        String phone = req.phone() == null ? target.phone() : validPhone(req.phone());
        jdbc.update("UPDATE family_membership SET display_name = ?, relation = ?, age_band = ?, phone = ?, updated_at = CURRENT_TIMESTAMP"
                + " WHERE member_id = ?", name, relation, ageBand, phone, memberId);
        return toView(access.findMember(ctx.familyId(), memberId), ctx);
    }

    public void removeMember(FamilyContext head, String memberId) {
        Member target = requireMember(head.familyId(), memberId);
        if (target.isHead()) {
            throw new BusinessException("FAMILY_CANNOT_REMOVE_HEAD", "cannot remove head");
        }
        endMembership(target, Member.STATUS_REMOVED);
    }

    private void endMembership(Member m, String status) {
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE family_membership SET status = ?, updated_at = CURRENT_TIMESTAMP WHERE member_id = ?",
                    status, m.memberId());
            jdbc.update("UPDATE family_invite SET status = 'REVOKED' WHERE member_id = ? AND status = 'PENDING'", m.memberId());
            jdbc.update("DELETE FROM meal_change WHERE member_id = ? AND end_date >= CURRENT_DATE", m.memberId());
        });
    }

    Member requireMember(String familyId, String memberId) {
        Member m = memberId == null ? null : access.findMember(familyId, memberId);
        if (m == null || !(m.isActive() || Member.STATUS_PENDING.equals(m.status()))) {
            throw new BusinessException("FAMILY_MEMBER_NOT_FOUND", "family member not found");
        }
        return m;
    }

    FamilyMember toView(Member m, FamilyContext viewer) {
        boolean isMe = viewer.memberId() != null && viewer.memberId().equals(m.memberId());
        boolean showPhone = isMe || viewer.isHead();
        return new FamilyMember(m.memberId(), m.displayName(), m.relation(), m.ageBand(), m.role(), m.status(),
                m.userId() != null, isMe, showPhone ? FamilyIds.maskPhone(m.phone()) : null);
    }

    // ------------------------------------------------------- legacy endpoints

    /** Old app's member list: the default family's other members (no self, no pending). */
    public List<FamilyMemberItem> legacyList(FamilyContext ctx) {
        return access.listMembers(ctx.familyId(), false).stream()
                .filter(m -> !m.memberId().equals(ctx.memberId()))
                .map(FamilyService::toLegacy)
                .toList();
    }

    public FamilyMemberItem legacyGet(FamilyContext ctx, String memberId) {
        Member m = requireMember(ctx.familyId(), memberId);
        return toLegacy(m);
    }

    public FamilyMemberItem legacyCreate(FamilyContext ctx, FamilyMemberCreateRequest req) {
        requireHead(ctx);
        ensureLegacyPhoneFree(ctx.familyId(), req.phone(), null);
        FamilyMember created = addMember(ctx, new AddMemberRequest(req.name(), mapLegacyRelation(req.relation()), null, req.phone(), true));
        jdbc.update("UPDATE family_membership SET relation = ? WHERE member_id = ?", truncate(req.relation(), 20), created.memberId());
        return toLegacy(access.findMember(ctx.familyId(), created.memberId()));
    }

    public FamilyMemberItem legacyUpdate(FamilyContext ctx, String memberId, FamilyMemberUpdateRequest req) {
        requireHead(ctx);
        requireMember(ctx.familyId(), memberId);
        ensureLegacyPhoneFree(ctx.familyId(), req.phone(), memberId);
        jdbc.update("UPDATE family_membership SET display_name = ?, phone = ?, relation = ?, updated_at = CURRENT_TIMESTAMP WHERE member_id = ?",
                validMemberName(req.name()), validPhone(req.phone()), truncate(req.relation(), 20), memberId);
        return toLegacy(access.findMember(ctx.familyId(), memberId));
    }

    public void legacyDelete(FamilyContext ctx, String memberId) {
        requireHead(ctx);
        removeMember(ctx, memberId);
    }

    private void ensureLegacyPhoneFree(String familyId, String phone, String excludeMemberId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(1) FROM family_membership WHERE family_id = ? AND phone = ?"
                        + " AND status IN ('ACTIVE','PENDING') AND member_id <> ?",
                Integer.class, familyId, phone, excludeMemberId == null ? "" : excludeMemberId);
        if (n != null && n > 0) {
            throw new BusinessException("FAMILY_MEMBER_PHONE_EXISTS", "family member phone already exists");
        }
    }

    private static FamilyMemberItem toLegacy(Member m) {
        return new FamilyMemberItem(m.memberId(), m.displayName(), m.phone(), m.relation());
    }

    /** Chinese label for a stored relation code; older rows may hold free text, which is kept. */
    public static String relationLabel(String relation) {
        if (relation == null) return "家人";
        return switch (relation) {
            case "SPOUSE" -> "配偶";
            case "CHILD" -> "子女";
            case "PARENT" -> "父母";
            case "SIBLING" -> "兄弟姐妹";
            case "GRANDPARENT" -> "祖辈";
            case "OTHER" -> "家人";
            default -> relation;
        };
    }

    private static String mapLegacyRelation(String raw) {
        if (raw == null) return null;
        return switch (raw.trim()) {
            case "配偶", "SPOUSE" -> "SPOUSE";
            case "子女", "CHILD" -> "CHILD";
            case "父母", "PARENT" -> "PARENT";
            case "兄弟姐妹", "SIBLING" -> "SIBLING";
            default -> "OTHER";
        };
    }

    // ------------------------------------------------------------------- diet

    public Diet myDiet(String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT diet_avoid, diet_allergies, diet_consent_at FROM user_family_setting WHERE user_id = ?", userId);
        if (rows.isEmpty()) {
            return new Diet(List.of(), List.of(), false);
        }
        Map<String, Object> r = rows.get(0);
        return new Diet(split((String) r.get("diet_avoid")), split((String) r.get("diet_allergies")), r.get("diet_consent_at") != null);
    }

    public Diet updateMyDiet(String userId, String phone, UpdateDietRequest req) {
        access.ensureUserHasFamily(userId, phone);
        List<String> avoid = validDiet(req.avoid());
        List<String> allergies = validDiet(req.allergies());
        Diet current = myDiet(userId);
        boolean nonEmpty = !avoid.isEmpty() || !allergies.isEmpty();
        if (nonEmpty && !current.consented() && !Boolean.TRUE.equals(req.consent())) {
            throw new BusinessException("DIET_CONSENT_REQUIRED", "consent required for health info");
        }
        jdbc.update("UPDATE user_family_setting SET diet_avoid = ?, diet_allergies = ?,"
                        + " diet_consent_at = CASE WHEN diet_consent_at IS NULL AND ? = 1 THEN CURRENT_TIMESTAMP ELSE diet_consent_at END,"
                        + " updated_at = CURRENT_TIMESTAMP WHERE user_id = ?",
                join(avoid), join(allergies), nonEmpty ? 1 : 0, userId);
        return myDiet(userId);
    }

    public Diet memberDiet(FamilyContext ctx, String memberId) {
        Member m = requireMember(ctx.familyId(), memberId);
        if (m.userId() != null) {
            if (!ctx.isHead() && !m.memberId().equals(ctx.memberId())) {
                throw new BusinessException("FAMILY_EDIT_FORBIDDEN", "not allowed");
            }
            return myDiet(m.userId());
        }
        Map<String, Object> r = jdbc.queryForMap("SELECT diet_avoid, diet_allergies FROM family_membership WHERE member_id = ?", memberId);
        List<String> avoid = split((String) r.get("diet_avoid"));
        List<String> allergies = split((String) r.get("diet_allergies"));
        return new Diet(avoid, allergies, !avoid.isEmpty() || !allergies.isEmpty());
    }

    public Diet updateMemberDiet(FamilyContext ctx, String memberId, UpdateDietRequest req) {
        Member m = requireMember(ctx.familyId(), memberId);
        if (m.userId() != null) {
            if (m.memberId().equals(ctx.memberId())) {
                return updateMyDiet(ctx.userId(), null, req);
            }
            throw new BusinessException("FAMILY_EDIT_FORBIDDEN", "app members edit their own diet");
        }
        requireHead(ctx);
        List<String> avoid = validDiet(req.avoid());
        List<String> allergies = validDiet(req.allergies());
        Diet current = memberDiet(ctx, memberId);
        if ((!avoid.isEmpty() || !allergies.isEmpty()) && !current.consented() && !Boolean.TRUE.equals(req.consent())) {
            throw new BusinessException("DIET_CONSENT_REQUIRED", "consent required for health info");
        }
        jdbc.update("UPDATE family_membership SET diet_avoid = ?, diet_allergies = ?, updated_at = CURRENT_TIMESTAMP WHERE member_id = ?",
                join(avoid), join(allergies), memberId);
        return memberDiet(ctx, memberId);
    }

    /** Union of 忌口 and 过敏 for the given members, without saying whose they are (for the LLM prompt). */
    public DietSummary dietOf(Collection<Member> members) {
        Set<String> avoid = new LinkedHashSet<>();
        Set<String> allergies = new LinkedHashSet<>();
        for (Member m : members) {
            Map<String, Object> r;
            if (m.userId() != null) {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT diet_avoid, diet_allergies FROM user_family_setting WHERE user_id = ?", m.userId());
                if (rows.isEmpty()) continue;
                r = rows.get(0);
            } else {
                r = jdbc.queryForMap("SELECT diet_avoid, diet_allergies FROM family_membership WHERE member_id = ?", m.memberId());
            }
            avoid.addAll(split((String) r.get("diet_avoid")));
            allergies.addAll(split((String) r.get("diet_allergies")));
        }
        return new DietSummary(new ArrayList<>(avoid), new ArrayList<>(allergies));
    }

    public record DietSummary(List<String> avoid, List<String> allergies) {
        public boolean isEmpty() {
            return avoid.isEmpty() && allergies.isEmpty();
        }
    }

    // ------------------------------------------------------------- validation

    private static void requireHead(FamilyContext ctx) {
        if (!ctx.isHead()) {
            throw new BusinessException("FAMILY_HEAD_REQUIRED", "only the head can do this");
        }
    }

    private static void requireChildConsent(String ageBand, Boolean consent) {
        if ("CHILD".equals(ageBand) && !Boolean.TRUE.equals(consent)) {
            throw new BusinessException("FAMILY_CHILD_CONSENT_REQUIRED", "guardian consent required");
        }
    }

    private static String validName(String name, boolean optional) {
        if (name == null || name.isBlank()) {
            if (optional) return null;
            throw new BusinessException("FAMILY_INVALID_NAME", "name required");
        }
        String n = name.trim();
        if (n.length() > 20) {
            throw new BusinessException("FAMILY_INVALID_NAME", "name too long");
        }
        return n;
    }

    static String validMemberName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 20) {
            throw new BusinessException("FAMILY_INVALID_NAME", "displayName must be 1-20 chars");
        }
        return n;
    }

    static String validRelation(String relation) {
        if (relation == null || relation.isBlank()) return null;
        String r = relation.trim().toUpperCase(java.util.Locale.ROOT);
        if (!RELATIONS.contains(r)) {
            throw new BusinessException("FAMILY_INVALID_NAME", "invalid relation");
        }
        return r;
    }

    static String validAgeBand(String ageBand) {
        if (ageBand == null || ageBand.isBlank()) return null;
        String a = ageBand.trim().toUpperCase(java.util.Locale.ROOT);
        if (!AGE_BANDS.contains(a)) {
            throw new BusinessException("FAMILY_INVALID_NAME", "invalid ageBand");
        }
        return a;
    }

    static String validPhone(String phone) {
        if (phone == null || phone.isBlank()) return null;
        String p = phone.replaceAll("\\s+", "");
        if (!PHONE.matcher(p).matches()) {
            throw new BusinessException("FAMILY_INVALID_PHONE", "invalid phone");
        }
        return p;
    }

    private static List<String> validDiet(List<String> items) {
        if (items == null) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String raw : items) {
            String s = raw == null ? "" : raw.replaceAll("[\\p{Cntrl}`#*\\[\\]、,，;；]", "").trim();
            if (s.isEmpty()) continue;
            if (s.length() > 10) {
                throw new BusinessException("DIET_INVALID", "item too long");
            }
            out.add(s);
        }
        if (out.size() > MAX_DIET_ITEMS) {
            throw new BusinessException("DIET_INVALID", "too many items");
        }
        return new ArrayList<>(out);
    }

    private static List<String> split(String s) {
        if (s == null || s.isBlank()) return List.of();
        return Arrays.stream(s.split("、")).map(String::trim).filter(x -> !x.isEmpty()).collect(Collectors.toList());
    }

    private static String join(List<String> items) {
        return items.isEmpty() ? null : String.join("、", items);
    }

    private static String truncate(String s, int max) {
        return FamilyAccessService.truncate(s == null ? null : s.trim(), max);
    }
}
