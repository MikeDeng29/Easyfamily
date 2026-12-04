package com.easyfamily.menu.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.family.model.Member;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.menu.dto.MealDtos.AffectedMeal;
import com.easyfamily.menu.dto.MealDtos.CreateMealChangeRequest;
import com.easyfamily.menu.dto.MealDtos.MealChange;
import com.easyfamily.menu.dto.MealDtos.MealChangeResult;
import com.easyfamily.menu.dto.MealDtos.MealFlags;
import com.easyfamily.menu.dto.MealDtos.MemberSchedule;
import com.easyfamily.menu.dto.MealDtos.ScheduleResponse;
import com.easyfamily.menu.dto.MealDtos.UpdateScheduleRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who eats at home: each member's weekday/weekend schedule plus one-off changes
 * (someone away, someone extra at home, guests). Drives headcount and dish count.
 */
@Service
public class MealPlanService {

    public static final List<String> MEALS = List.of("BREAKFAST", "LUNCH", "DINNER");
    private static final Map<String, LocalTime> CUTOFF = Map.of(
            "BREAKFAST", LocalTime.of(10, 0),
            "LUNCH", LocalTime.of(14, 0),
            "DINNER", LocalTime.of(20, 0));
    public static final int BREAKFAST_DISHES = 2;
    public static final int MIN_MAIN_DISHES = 2;
    /** Guest city menus assume a family of three. */
    public static final int DEFAULT_HEADCOUNT = 3;

    private final JdbcTemplate jdbc;
    private final FamilyAccessService access;
    private final Clock clock;

    public MealPlanService(JdbcTemplate jdbc, FamilyAccessService access, Clock menuClock) {
        this.jdbc = jdbc;
        this.access = access;
        this.clock = menuClock;
    }

    // ------------------------------------------------------------ dish rules

    /** Breakfast is always 2 items; lunch/dinner = people eating (soup counts), at least 2; nobody home = 0. */
    public static int targetDishCount(String mealType, int headcount) {
        if (headcount <= 0) return 0;
        if ("BREAKFAST".equals(mealType)) return BREAKFAST_DISHES;
        return Math.max(MIN_MAIN_DISHES, headcount);
    }

    public boolean isPast(LocalDate date, String mealType) {
        return !LocalDateTime.of(date, CUTOFF.get(mealType)).isAfter(LocalDateTime.now(clock));
    }

    // -------------------------------------------------------------- headcount

    /** A family's plan for a range of days: who eats each meal. */
    public Plan plan(String familyId, LocalDate from, LocalDate to) {
        List<Member> members = access.listMembers(familyId, false);
        List<ChangeRow> changes = loadChanges(familyId, from, to);
        return new Plan(members, changes);
    }

    public final class Plan {
        private final List<Member> members;
        private final List<ChangeRow> changes;

        Plan(List<Member> members, List<ChangeRow> changes) {
            this.members = members;
            this.changes = changes;
        }

        public List<Member> eaters(LocalDate date, String meal) {
            List<Member> out = new ArrayList<>();
            for (Member m : members) {
                boolean eats = scheduled(m, date, meal);
                for (ChangeRow c : changes) {
                    if (c.covers(date, meal) && m.memberId().equals(c.memberId)) {
                        if ("AWAY".equals(c.type)) eats = false;
                        if ("HOME".equals(c.type)) eats = true;
                    }
                }
                if (eats) out.add(m);
            }
            return out;
        }

        public int guests(LocalDate date, String meal) {
            return changes.stream().filter(c -> "GUESTS".equals(c.type) && c.covers(date, meal))
                    .mapToInt(c -> c.guestCount == null ? 0 : c.guestCount).sum();
        }

        public int headcount(LocalDate date, String meal) {
            return eaters(date, meal).size() + guests(date, meal);
        }
    }

    private static boolean scheduled(Member m, LocalDate date, String meal) {
        boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
        return parseMeals(weekend ? m.weekendMeals() : m.weekdayMeals()).contains(meal);
    }

    private static Set<String> parseMeals(String csv) {
        if (csv == null) return Set.copyOf(MEALS); // default: always at home
        if (csv.isBlank()) return Set.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(MEALS::contains).collect(Collectors.toSet());
    }

    // --------------------------------------------------------------- schedule

    public ScheduleResponse schedule(FamilyContext ctx) {
        List<MemberSchedule> rows = access.listMembers(ctx.familyId(), false).stream()
                .map(m -> new MemberSchedule(m.memberId(), m.displayName(),
                        canEdit(ctx, m), flags(m.weekdayMeals()), flags(m.weekendMeals())))
                .toList();
        return new ScheduleResponse(rows);
    }

    public ScheduleResponse updateSchedule(FamilyContext ctx, String memberId, UpdateScheduleRequest req) {
        Member m = access.findMember(ctx.familyId(), memberId);
        if (m == null || !m.isActive()) {
            throw new BusinessException("FAMILY_MEMBER_NOT_FOUND", "family member not found");
        }
        if (!canEdit(ctx, m)) {
            throw new BusinessException("FAMILY_EDIT_FORBIDDEN", "can only edit your own schedule");
        }
        if (req.weekday() == null || req.weekend() == null) {
            throw new BusinessException("MEAL_CHANGE_INVALID", "weekday and weekend required");
        }
        jdbc.update("UPDATE family_membership SET weekday_meals = ?, weekend_meals = ?, updated_at = CURRENT_TIMESTAMP WHERE member_id = ?",
                csv(req.weekday()), csv(req.weekend()), memberId);
        return schedule(ctx);
    }

    private static boolean canEdit(FamilyContext ctx, Member m) {
        return ctx.isHead() || m.memberId().equals(ctx.memberId());
    }

    private static MealFlags flags(String csv) {
        Set<String> s = parseMeals(csv);
        return new MealFlags(s.contains("BREAKFAST"), s.contains("LUNCH"), s.contains("DINNER"));
    }

    private static String csv(MealFlags f) {
        List<String> out = new ArrayList<>();
        if (f.breakfast()) out.add("BREAKFAST");
        if (f.lunch()) out.add("LUNCH");
        if (f.dinner()) out.add("DINNER");
        return String.join(",", out);
    }

    // ---------------------------------------------------------- one-off changes

    public List<MealChange> listChanges(FamilyContext ctx, String from, String to) {
        LocalDate start = from == null || from.isBlank() ? LocalDate.now(clock) : parse(from);
        LocalDate end = to == null || to.isBlank() ? start.plusDays(13) : parse(to);
        Map<String, String> names = access.memberNames(ctx.familyId());
        return loadChanges(ctx.familyId(), start, end).stream().map(c -> toView(c, ctx, names)).toList();
    }

    public MealChangeResult createChange(FamilyContext ctx, CreateMealChangeRequest req) {
        String type = req.type() == null ? "" : req.type().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("AWAY", "HOME", "GUESTS").contains(type)) {
            throw new BusinessException("MEAL_CHANGE_INVALID", "type must be AWAY, HOME or GUESTS");
        }
        String memberId = null;
        Integer guests = null;
        if ("GUESTS".equals(type)) {
            if (req.guestCount() == null || req.guestCount() < 1 || req.guestCount() > 30) {
                throw new BusinessException("MEAL_CHANGE_INVALID", "guestCount must be 1-30");
            }
            guests = req.guestCount();
        } else {
            Member m = req.memberId() == null ? null : access.findMember(ctx.familyId(), req.memberId());
            if (m == null || !m.isActive()) {
                throw new BusinessException("FAMILY_MEMBER_NOT_FOUND", "family member not found");
            }
            memberId = m.memberId();
        }
        LocalDate start = parse(req.startDate());
        LocalDate end = req.endDate() == null || req.endDate().isBlank() ? start : parse(req.endDate());
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) > 30) {
            throw new BusinessException("MEAL_CHANGE_INVALID", "date range must be 1-31 days");
        }
        LinkedHashSet<String> meals = new LinkedHashSet<>();
        for (String raw : req.meals() == null ? List.<String>of() : req.meals()) {
            String m = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
            if (!MEALS.contains(m)) {
                throw new BusinessException("MENU_INVALID_MEAL_TYPE", "invalid meal");
            }
            meals.add(m);
        }
        if (meals.isEmpty()) {
            throw new BusinessException("MEAL_CHANGE_INVALID", "meals required");
        }
        // Every meal in the range must still be ahead of us; partially past ranges are rejected.
        String firstMeal = MEALS.stream().filter(meals::contains).findFirst().orElseThrow();
        if (isPast(start, firstMeal)) {
            throw new BusinessException("MEAL_PAST", "meal already past");
        }
        String note = req.note() == null ? null : req.note().replaceAll("\\p{Cntrl}", "").trim();
        if (note != null && note.length() > 50) {
            throw new BusinessException("MEAL_CHANGE_INVALID", "note too long");
        }
        String changeId = FamilyIds.newId("MC");
        List<String> ordered = MEALS.stream().filter(meals::contains).toList();
        jdbc.update("INSERT INTO meal_change(change_id, family_id, change_type, member_id, guest_count, start_date, end_date, meals, note, created_by_member)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                changeId, ctx.familyId(), type, memberId, guests, Date.valueOf(start), Date.valueOf(end),
                String.join(",", ordered), note == null || note.isEmpty() ? null : note, ctx.memberId());

        Plan plan = plan(ctx.familyId(), start, end);
        List<AffectedMeal> affected = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            for (String meal : ordered) {
                if (isPast(d, meal)) continue;
                int hc = plan.headcount(d, meal);
                affected.add(new AffectedMeal(d.toString(), meal, hc, targetDishCount(meal, hc), countDishes(ctx.familyId(), d, meal)));
            }
        }
        Map<String, String> names = access.memberNames(ctx.familyId());
        ChangeRow row = loadChanges(ctx.familyId(), start, end).stream().filter(c -> c.changeId.equals(changeId)).findFirst().orElseThrow();
        return new MealChangeResult(toView(row, ctx, names), affected);
    }

    public void deleteChange(FamilyContext ctx, String changeId) {
        List<String> creators = jdbc.queryForList("SELECT created_by_member FROM meal_change WHERE change_id = ? AND family_id = ?",
                String.class, changeId, ctx.familyId());
        if (creators.isEmpty()) {
            throw new BusinessException("MEAL_CHANGE_NOT_FOUND", "change not found");
        }
        if (!ctx.isHead() && !creators.get(0).equals(ctx.memberId())) {
            throw new BusinessException("FAMILY_EDIT_FORBIDDEN", "only the creator or head can delete");
        }
        jdbc.update("DELETE FROM meal_change WHERE change_id = ?", changeId);
    }

    private int countDishes(String familyId, LocalDate date, String meal) {
        Integer n = jdbc.queryForObject("SELECT COUNT(1) FROM family_menu_item WHERE family_id = ? AND menu_date = ? AND meal_type = ? AND deleted_at IS NULL",
                Integer.class, familyId, Date.valueOf(date), meal);
        return n == null ? 0 : n;
    }

    private MealChange toView(ChangeRow c, FamilyContext ctx, Map<String, String> names) {
        return new MealChange(c.changeId, c.type, c.memberId, c.memberId == null ? null : names.get(c.memberId), c.guestCount,
                c.start.toString(), c.end.toString(), List.of(c.meals.split(",")), c.note, c.createdBy, names.get(c.createdBy),
                ctx.isHead() || c.createdBy.equals(ctx.memberId()));
    }

    private List<ChangeRow> loadChanges(String familyId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT * FROM meal_change WHERE family_id = ? AND start_date <= ? AND end_date >= ? ORDER BY start_date, id",
                (rs, n) -> new ChangeRow(rs.getString("change_id"), rs.getString("change_type"), rs.getString("member_id"),
                        rs.getObject("guest_count", Integer.class),
                        rs.getDate("start_date").toLocalDate(), rs.getDate("end_date").toLocalDate(),
                        rs.getString("meals"), rs.getString("note"), rs.getString("created_by_member")),
                familyId, Date.valueOf(to), Date.valueOf(from));
    }

    private static LocalDate parse(String raw) {
        try {
            return LocalDate.parse(raw == null ? "" : raw.trim());
        } catch (DateTimeParseException e) {
            throw new BusinessException("MENU_INVALID_DATE", "date must be yyyy-MM-dd");
        }
    }

    record ChangeRow(String changeId, String type, String memberId, Integer guestCount, LocalDate start, LocalDate end,
                     String meals, String note, String createdBy) {
        boolean covers(LocalDate date, String meal) {
            return !date.isBefore(start) && !date.isAfter(end) && Arrays.asList(meals.split(",")).contains(meal);
        }
    }
}
