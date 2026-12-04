package com.easyfamily.menu.service;

import com.easyfamily.ai.llm.LlmProvider;
import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.family.model.Member;
import com.easyfamily.family.service.CityNames;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.family.service.FamilyService;
import com.easyfamily.family.service.FamilyService.DietSummary;
import com.easyfamily.menu.dto.MenuDtos.AddMenuItemRequest;
import com.easyfamily.menu.dto.MenuDtos.AdjustResult;
import com.easyfamily.menu.dto.MenuDtos.Adjustment;
import com.easyfamily.menu.dto.MenuDtos.DayMenu;
import com.easyfamily.menu.dto.MenuDtos.DeleteResult;
import com.easyfamily.menu.dto.MenuDtos.DishDetail;
import com.easyfamily.menu.dto.MenuDtos.Ingredient;
import com.easyfamily.menu.dto.MenuDtos.MealView;
import com.easyfamily.menu.dto.MenuDtos.MemberRef;
import com.easyfamily.menu.dto.MenuDtos.MenuItem;
import com.easyfamily.menu.dto.MenuDtos.WeeklyMenuResponse;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * One shared weekly menu per family. AUTO dishes come from the LLM (normally the
 * Sunday 15:00 job for the following week); any member can add MANUAL dishes.
 * Dish count per meal follows the number of people eating (see MealPlanService).
 */
@Service
public class MenuService {

    private static final Logger log = LoggerFactory.getLogger(MenuService.class);

    public static final String SOURCE_AUTO = "AUTO";
    public static final String SOURCE_MANUAL = "MANUAL";
    public static final List<String> MEAL_TYPES = MealPlanService.MEALS;
    public static final Set<String> CATEGORIES = Set.of("MEAT", "VEG", "SOUP", "STAPLE", "OTHER");
    public static final String CITY_FAMILY_PREFIX = "CITY:";

    private static final int TOP_DISH_LIMIT = 8;
    private static final int MAX_MANUAL_DISH_LENGTH = 100;
    private static final int MAX_AUTO_DISH_LENGTH = 200;
    private static final int SWAPS_PER_FAMILY_PER_DAY = 30;
    private static final Duration GENERATION_LOCK = Duration.ofMinutes(1);
    private static final Duration ON_DEMAND_RETRY_AFTER = Duration.ofMinutes(10);
    private static final Duration UNDO_WINDOW = Duration.ofMinutes(10);
    private static final String[] DAY_LABELS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final Map<String, String> MEAL_LABELS = Map.of("BREAKFAST", "早餐", "LUNCH", "午餐", "DINNER", "晚餐");

    private final LlmProvider llmProvider;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final FamilyAccessService access;
    private final FamilyService familyService;
    private final MealPlanService mealPlan;
    private final Clock clock;
    private final Map<String, AtomicInteger> swapCounters = new ConcurrentHashMap<>();

    public MenuService(LlmProvider llmProvider,
                       ObjectMapper objectMapper,
                       JdbcTemplate jdbc,
                       TransactionTemplate tx,
                       FamilyAccessService access,
                       FamilyService familyService,
                       MealPlanService mealPlan,
                       Clock menuClock) {
        this.llmProvider = llmProvider;
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.tx = tx;
        this.access = access;
        this.familyService = familyService;
        this.mealPlan = mealPlan;
        this.clock = menuClock;
    }

    // ------------------------------------------------------------------ query

    /**
     * The family's shared menu for the week containing {@code weekOf} (null = this
     * week). This week's AUTO menu is generated on first access if the Sunday job
     * did not produce it (a failed attempt is retried at most every 10 minutes).
     */
    public WeeklyMenuResponse getWeeklyMenu(FamilyContext ctx, String weekOf) {
        LocalDate monday = weekOf == null || weekOf.isBlank() ? currentMonday() : mondayOf(parseDate(weekOf));
        if (monday.equals(currentMonday()) && !menuExists(ctx.familyId(), monday) && mayRetry(ctx.familyId(), monday)) {
            try {
                generateWeekForFamily(ctx.familyId(), monday);
            } catch (Exception e) {
                log.warn("[Menu] On-demand generation failed for family {} week {}: {}", ctx.familyId(), monday, e.getMessage());
            }
        }
        return loadMenu(ctx, monday);
    }

    /** Guest city menu: shared by everyone, cached per city and week. */
    public WeeklyMenuResponse getCityMenu(String city, String weekOf) {
        String raw = city;
        if (raw != null && raw.contains("%")) {
            try {
                raw = java.net.URLDecoder.decode(raw, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                // leave as is; normalize() rejects it
            }
        }
        String normalized = CityNames.normalize(raw);
        if (normalized == null || !CityNames.SUPPORTED.contains(normalized)) {
            throw new BusinessException("MENU_CITY_NOT_SUPPORTED", "city not supported");
        }
        LocalDate monday = weekOf == null || weekOf.isBlank() ? currentMonday() : mondayOf(parseDate(weekOf));
        String key = CITY_FAMILY_PREFIX + normalized;
        if (monday.equals(currentMonday()) && !menuExists(key, monday) && mayRetry(key, monday)) {
            try {
                generateWeekForFamily(key, monday);
            } catch (Exception e) {
                log.warn("[Menu] City menu generation failed for {} week {}: {}", normalized, monday, e.getMessage());
            }
        }
        return loadMenu(null, key, monday);
    }

    // --------------------------------------------------------------- generate

    /** Generates next week's menu for a family; called by the Sunday scheduler. */
    public boolean generateNextWeekForFamily(String familyId) {
        return generateWeekForFamily(familyId, currentMonday().plusWeeks(1));
    }

    /** "立即生成": this week or next week only; idempotent. */
    public WeeklyMenuResponse generateNow(FamilyContext ctx, String weekOf) {
        FamilyAccessService.requireNotDevice(ctx);
        LocalDate monday = weekOf == null || weekOf.isBlank() ? currentMonday().plusWeeks(1) : mondayOf(parseDate(weekOf));
        if (!monday.equals(currentMonday()) && !monday.equals(currentMonday().plusWeeks(1))) {
            throw new BusinessException("MENU_WEEK_NOT_ALLOWED", "only this week or next week");
        }
        if (!menuExists(ctx.familyId(), monday)) {
            try {
                generateWeekForFamily(ctx.familyId(), monday);
            } catch (BusinessException e) {
                throw e;
            } catch (Exception e) {
                log.warn("[Menu] Manual generation failed for family {} week {}: {}", ctx.familyId(), monday, e.getMessage());
                throw new BusinessException("MENU_GENERATE_FAILED", "generation failed");
            }
        }
        return loadMenu(ctx, monday);
    }

    /**
     * Generates the AUTO part of a menu for the week starting {@code monday}.
     * Idempotent: returns false without calling the LLM if it already exists.
     * Dishes added by hand before generation count toward each meal's dish count.
     */
    public boolean generateWeekForFamily(String familyId, LocalDate monday) {
        LocalDate weekStart = mondayOf(monday);
        if (menuExists(familyId, weekStart)) {
            return false;
        }
        acquireGenerationLock(familyId, weekStart);
        try {
            boolean done = doGenerate(familyId, weekStart);
            recordAttempt(familyId, weekStart, "SUCCESS", null);
            return done;
        } catch (RuntimeException e) {
            recordAttempt(familyId, weekStart, "FAILED", e.getMessage());
            throw e;
        }
    }

    private boolean doGenerate(String familyId, LocalDate weekStart) {
        boolean cityMenu = familyId.startsWith(CITY_FAMILY_PREFIX);
        String city = cityMenu ? familyId.substring(CITY_FAMILY_PREFIX.length()) : familyCity(familyId);
        List<String> cuisines = cityMenu ? List.of() : familyCuisines(familyId);

        // Per-meal targets and manual dishes already on the menu.
        MealPlanService.Plan plan = cityMenu ? null : mealPlan.plan(familyId, weekStart, weekStart.plusDays(6));
        Map<String, List<String>> manualByMeal = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT menu_date, meal_type, dish_name FROM family_menu_item"
                + " WHERE family_id = ? AND week_of = ? AND deleted_at IS NULL", familyId, Date.valueOf(weekStart))) {
            manualByMeal.computeIfAbsent(mealKey(toLocalDate(r.get("menu_date")), (String) r.get("meal_type")), k -> new ArrayList<>())
                    .add((String) r.get("dish_name"));
        }
        Map<String, Integer> needed = new LinkedHashMap<>();
        Map<String, Integer> headcounts = new HashMap<>();
        Set<Member> eaters = new LinkedHashSet<>();
        for (int i = 0; i < 7; i++) {
            LocalDate d = weekStart.plusDays(i);
            for (String meal : MEAL_TYPES) {
                int hc = cityMenu ? MealPlanService.DEFAULT_HEADCOUNT : plan.headcount(d, meal);
                if (!cityMenu) eaters.addAll(plan.eaters(d, meal));
                int target = MealPlanService.targetDishCount(meal, hc);
                int already = manualByMeal.getOrDefault(mealKey(d, meal), List.of()).size();
                needed.put(mealKey(d, meal), Math.max(0, target - already));
                headcounts.put(mealKey(d, meal), hc);
            }
        }
        DietSummary diet = cityMenu ? new DietSummary(List.of(), List.of()) : familyService.dietOf(eaters);
        List<String> topDishes = cityMenu ? List.of() : getFamilyTopDishes(familyId);
        List<String> lastWeek = dishNames(familyId, weekStart.minusWeeks(1));

        String prompt = buildWeekPrompt(city, cuisines, weekStart, needed, headcounts, manualByMeal, diet, topDishes, lastWeek);
        JsonNode root = parseJson(llmProvider.chat(prompt, ""));
        JsonNode days = root.path("days");

        Map<String, List<String>> keyVegetables = new LinkedHashMap<>();
        Map<String, List<GeneratedDish>> dishes = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(days.size(), 7); i++) {
            JsonNode day = days.get(i);
            LocalDate date = weekStart.plusDays(i);
            List<String> veg = new ArrayList<>();
            day.path("keyVegetables").forEach(v -> {
                String s = sanitizeDishName(v.asText());
                if (!s.isEmpty() && veg.size() < 5) veg.add(truncate(s, 20));
            });
            if (!veg.isEmpty()) keyVegetables.put(date.toString(), veg);
            for (String meal : MEAL_TYPES) {
                List<GeneratedDish> parsed = parseDishes(day.path(meal.toLowerCase(Locale.ROOT)));
                int limit = needed.getOrDefault(mealKey(date, meal), 0);
                dishes.put(mealKey(date, meal), parsed.subList(0, Math.min(limit, parsed.size())));
            }
        }
        String vegJson;
        try {
            vegJson = objectMapper.writeValueAsString(keyVegetables);
        } catch (Exception e) {
            vegJson = "{}";
        }
        final String keyVegJson = vegJson;
        String seasonTip = truncate(sanitizeText(root.path("seasonTip").asText("")), 500);

        Boolean inserted = tx.execute(status -> {
            try {
                jdbc.update("""
                        INSERT INTO family_weekly_menu(family_id, week_of, city, season_tip, key_vegetables_json, generated_at)
                        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                        """, familyId, Date.valueOf(weekStart), city, seasonTip, keyVegJson);
            } catch (DuplicateKeyException race) {
                return false; // another member's request or the scheduler got there first
            }
            dishes.forEach((key, list) -> {
                LocalDate date = LocalDate.parse(key.substring(0, 10));
                String meal = key.substring(11);
                for (GeneratedDish g : list) {
                    insertAutoItem(familyId, weekStart, date, meal, g, null);
                }
            });
            return true;
        });
        return Boolean.TRUE.equals(inserted);
    }

    private void acquireGenerationLock(String familyId, LocalDate weekStart) {
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            jdbc.update("INSERT INTO menu_generation_attempt(family_id, week_of, status, started_at) VALUES (?, ?, 'RUNNING', ?)",
                    familyId, Date.valueOf(weekStart), Timestamp.valueOf(now));
            return;
        } catch (DuplicateKeyException exists) {
            // fall through: take over unless someone started less than a minute ago
        }
        int taken = jdbc.update("UPDATE menu_generation_attempt SET status = 'RUNNING', started_at = ?, error = NULL"
                        + " WHERE family_id = ? AND week_of = ? AND (status <> 'RUNNING' OR started_at < ?)",
                Timestamp.valueOf(now), familyId, Date.valueOf(weekStart), Timestamp.valueOf(now.minus(GENERATION_LOCK)));
        if (taken == 0) {
            throw new BusinessException("MENU_GENERATING", "generation in progress");
        }
    }

    private void recordAttempt(String familyId, LocalDate weekStart, String status, String error) {
        jdbc.update("UPDATE menu_generation_attempt SET status = ?, error = ? WHERE family_id = ? AND week_of = ?",
                status, truncate(error, 300), familyId, Date.valueOf(weekStart));
    }

    private boolean mayRetry(String familyId, LocalDate monday) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status, started_at FROM menu_generation_attempt WHERE family_id = ? AND week_of = ?", familyId, Date.valueOf(monday));
        if (rows.isEmpty()) return true;
        LocalDateTime started = ((Timestamp) rows.get(0).get("started_at")).toLocalDateTime();
        return started.isBefore(LocalDateTime.now(clock).minus(ON_DEMAND_RETRY_AFTER));
    }

    private String attemptStatus(String familyId, LocalDate monday) {
        List<String> rows = jdbc.queryForList("SELECT status FROM menu_generation_attempt WHERE family_id = ? AND week_of = ?",
                String.class, familyId, Date.valueOf(monday));
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ----------------------------------------------------------- manual items

    public MenuItem addManualItem(FamilyContext ctx, AddMenuItemRequest request) {
        LocalDate date = parseDate(request.date());
        String mealType = parseMealType(request.mealType());
        String dishName = sanitizeDishName(request.dishName());
        if (dishName.isEmpty() || dishName.length() > MAX_MANUAL_DISH_LENGTH) {
            throw new BusinessException("MENU_INVALID_DISH_NAME", "dishName must be 1-" + MAX_MANUAL_DISH_LENGTH + " characters");
        }
        LocalDate monday = mondayOf(date);
        List<String> similar = dishNames(ctx.familyId(), monday).stream()
                .filter(n -> similar(n, dishName))
                .distinct()
                .toList();
        String itemId = FamilyIds.newId("MI");
        String createdByUser = ctx.isDevice() ? null : ctx.userId();
        jdbc.update("""
                INSERT INTO family_menu_item(item_id, family_id, week_of, menu_date, meal_type, dish_name, source, created_by,
                                             created_by_member, via_device, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, itemId, ctx.familyId(), Date.valueOf(monday), Date.valueOf(date), mealType, dishName, SOURCE_MANUAL,
                createdByUser, ctx.memberId(), ctx.deviceId());
        MenuItem item = findItem(ctx, itemId);
        return withSimilar(item, similar);
    }

    /** Any member may remove any dish, auto ones included. Soft delete: restorable for 10 minutes. */
    public DeleteResult deleteItem(FamilyContext ctx, String itemId) {
        FamilyAccessService.requireNotDevice(ctx);
        LocalDateTime now = LocalDateTime.now(clock);
        int affected = jdbc.update("UPDATE family_menu_item SET deleted_at = ?, deleted_by_member = ?"
                        + " WHERE item_id = ? AND family_id = ? AND deleted_at IS NULL",
                Timestamp.valueOf(now), ctx.memberId(), itemId, ctx.familyId());
        if (affected <= 0) {
            throw new BusinessException("MENU_ITEM_NOT_FOUND", "menu item not found");
        }
        return new DeleteResult(itemId, now.plus(UNDO_WINDOW).withNano(0).toString());
    }

    public MenuItem restoreItem(FamilyContext ctx, String itemId) {
        FamilyAccessService.requireNotDevice(ctx);
        List<Timestamp> rows = jdbc.queryForList("SELECT deleted_at FROM family_menu_item WHERE item_id = ? AND family_id = ?",
                Timestamp.class, itemId, ctx.familyId());
        if (rows.isEmpty() || rows.get(0) == null) {
            throw new BusinessException("MENU_ITEM_NOT_FOUND", "menu item not found");
        }
        if (rows.get(0).toLocalDateTime().plus(UNDO_WINDOW).isBefore(LocalDateTime.now(clock))) {
            throw new BusinessException("MENU_UNDO_EXPIRED", "undo window passed");
        }
        jdbc.update("UPDATE family_menu_item SET deleted_at = NULL, deleted_by_member = NULL WHERE item_id = ?", itemId);
        return findItem(ctx, itemId);
    }

    // ------------------------------------------------------------------ swap

    /** 换一道: AUTO dishes only, same category, no repeats this week or last, respecting diets. */
    public MenuItem swap(FamilyContext ctx, String itemId) {
        FamilyAccessService.requireNotDevice(ctx);
        Map<String, Object> row = requireItemRow(ctx.familyId(), itemId);
        if (!SOURCE_AUTO.equals(row.get("source"))) {
            throw new BusinessException("MENU_SWAP_NOT_ALLOWED", "family-added dishes cannot be swapped");
        }
        LocalDate date = toLocalDate(row.get("menu_date"));
        String meal = (String) row.get("meal_type");
        if (mealPlan.isPast(date, meal)) {
            throw new BusinessException("MEAL_PAST", "meal already past");
        }
        String counterKey = ctx.familyId() + "|" + LocalDate.now(clock);
        if (swapCounters.computeIfAbsent(counterKey, k -> new AtomicInteger()).incrementAndGet() > SWAPS_PER_FAMILY_PER_DAY) {
            throw new BusinessException("MENU_SWAP_LIMIT", "too many swaps today");
        }
        String category = (String) row.get("category");
        List<GeneratedDish> candidates = askForDishes(ctx.familyId(), date, meal, 1, category, "SWAP");
        if (candidates.isEmpty()) {
            throw new BusinessException("MENU_GENERATE_FAILED", "no replacement dish");
        }
        GeneratedDish g = candidates.get(0);
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE family_menu_item SET previous_dish_name = dish_name, dish_name = ?, category = ?, cook_minutes = ?,"
                            + " reason = ?, swapped_by_member = ? WHERE item_id = ?",
                    g.name, g.category == null ? category : g.category, g.cookMinutes, g.reason, ctx.memberId(), itemId);
            jdbc.update("DELETE FROM menu_item_like WHERE item_id = ?", itemId);
        });
        return findItem(ctx, itemId);
    }

    public MenuItem undoSwap(FamilyContext ctx, String itemId) {
        FamilyAccessService.requireNotDevice(ctx);
        Map<String, Object> row = requireItemRow(ctx.familyId(), itemId);
        if (row.get("previous_dish_name") == null) {
            throw new BusinessException("MENU_ITEM_NOT_FOUND", "nothing to undo");
        }
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE family_menu_item SET dish_name = previous_dish_name, previous_dish_name = NULL,"
                    + " swapped_by_member = NULL, reason = NULL, cook_minutes = NULL WHERE item_id = ?", itemId);
            jdbc.update("DELETE FROM menu_item_like WHERE item_id = ?", itemId);
        });
        return findItem(ctx, itemId);
    }

    // ------------------------------------------------------------- top up

    /** 按人数补菜: adds AUTO dishes up to the meal's target. Never removes dishes. */
    public AdjustResult adjustMeal(FamilyContext ctx, String rawDate, String rawMeal) {
        FamilyAccessService.requireNotDevice(ctx);
        LocalDate date = parseDate(rawDate);
        String meal = parseMealType(rawMeal);
        if (mealPlan.isPast(date, meal)) {
            throw new BusinessException("MEAL_PAST", "meal already past");
        }
        int headcount = mealPlan.plan(ctx.familyId(), date, date).headcount(date, meal);
        int target = MealPlanService.targetDishCount(meal, headcount);
        Integer current = jdbc.queryForObject("SELECT COUNT(1) FROM family_menu_item WHERE family_id = ? AND menu_date = ?"
                + " AND meal_type = ? AND deleted_at IS NULL", Integer.class, ctx.familyId(), Date.valueOf(date), meal);
        int missing = target - (current == null ? 0 : current);
        if (missing <= 0) {
            return new AdjustResult(null, headcount, List.of());
        }
        List<GeneratedDish> dishes = askForDishes(ctx.familyId(), date, meal, missing, null, "TOPUP");
        if (dishes.isEmpty()) {
            throw new BusinessException("MENU_GENERATE_FAILED", "no dishes generated");
        }
        String adjustmentId = FamilyIds.newId("MA");
        List<String> ids = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            jdbc.update("INSERT INTO menu_adjustment(adjustment_id, family_id, menu_date, meal_type, headcount, created_by_member)"
                    + " VALUES (?, ?, ?, ?, ?, ?)", adjustmentId, ctx.familyId(), Date.valueOf(date), meal, headcount, ctx.memberId());
            for (GeneratedDish g : dishes.subList(0, Math.min(missing, dishes.size()))) {
                ids.add(insertAutoItem(ctx.familyId(), mondayOf(date), date, meal, g, adjustmentId));
            }
        });
        return new AdjustResult(adjustmentId, headcount, ids.stream().map(id -> findItem(ctx, id)).toList());
    }

    public void undoAdjustment(FamilyContext ctx, String adjustmentId) {
        FamilyAccessService.requireNotDevice(ctx);
        int n = jdbc.update("UPDATE menu_adjustment SET undone = 1 WHERE adjustment_id = ? AND family_id = ? AND undone = 0",
                adjustmentId, ctx.familyId());
        if (n == 0) {
            throw new BusinessException("MENU_ADJUSTMENT_NOT_FOUND", "adjustment not found");
        }
        jdbc.update("UPDATE family_menu_item SET deleted_at = ?, deleted_by_member = ? WHERE adjustment_id = ? AND deleted_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now(clock)), ctx.memberId(), adjustmentId);
    }

    // ------------------------------------------------------------------ likes

    public MenuItem like(FamilyContext ctx, String itemId, boolean liked) {
        if (ctx.memberId() == null) {
            throw new BusinessException("DEVICE_MEMBER_REQUIRED", "acting member required");
        }
        Map<String, Object> row = requireItemRow(ctx.familyId(), itemId);
        if (liked) {
            try {
                jdbc.update("INSERT INTO menu_item_like(item_id, member_id) VALUES (?, ?)", itemId, ctx.memberId());
                if (ctx.member().userId() != null) {
                    incrementDishWeight(ctx.member().userId(), (String) row.get("dish_name"));
                }
            } catch (DuplicateKeyException already) {
                // one like per person
            }
        } else {
            jdbc.update("DELETE FROM menu_item_like WHERE item_id = ? AND member_id = ?", itemId, ctx.memberId());
        }
        return findItem(ctx, itemId);
    }

    /** Long-term taste signal (old endpoint): +1 per dish per user, at most once a day. */
    public void incrementDishWeight(String userId, String dishName) {
        String trimmed = sanitizeDishName(dishName == null ? "" : dishName);
        if (trimmed.isEmpty() || trimmed.length() > 200) return;
        List<Timestamp> rows = jdbc.queryForList("SELECT updated_at FROM dish_preferences WHERE user_id = ? AND dish_name = ?",
                Timestamp.class, userId, trimmed);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(clock));
        if (rows.isEmpty()) {
            try {
                jdbc.update("INSERT INTO dish_preferences(user_id, dish_name, weight, updated_at) VALUES (?, ?, 1, ?)", userId, trimmed, now);
            } catch (DuplicateKeyException race) {
                // counted by the concurrent request
            }
            return;
        }
        Timestamp last = rows.get(0);
        if (last == null || last.toLocalDateTime().toLocalDate().isBefore(LocalDate.now(clock))) {
            jdbc.update("UPDATE dish_preferences SET weight = weight + 1, updated_at = ? WHERE user_id = ? AND dish_name = ?",
                    now, userId, trimmed);
        }
    }

    // ----------------------------------------------------------------- detail

    /** Ingredients (scaled to the meal's headcount) and steps. Cached per dish name across families. */
    public DishDetail detail(FamilyContext ctx, String itemId) {
        MenuItem item = findItem(ctx, itemId);
        LocalDate date = LocalDate.parse(item.date());
        int servings = Math.max(1, mealPlan.plan(ctx.familyId(), date, date).headcount(date, item.mealType()));
        String dish = item.dishName();
        List<Map<String, Object>> cached = jdbc.queryForList(
                "SELECT ingredients_json, steps_json FROM dish_detail_cache WHERE dish_name = ?", truncate(dish, 200));
        String ingredientsJson;
        String stepsJson;
        if (cached.isEmpty()) {
            JsonNode root = parseJson(llmProvider.chat(buildDetailPrompt(dish), ""));
            List<Map<String, Object>> ingredients = new ArrayList<>();
            root.path("ingredients").forEach(n -> {
                String name = truncate(sanitizeDishName(n.path("name").asText("")), 20);
                if (name.isEmpty() || ingredients.size() >= 20) return;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", name);
                if (n.path("amount").isNumber()) m.put("amount", n.path("amount").asDouble());
                m.put("unit", truncate(sanitizeDishName(n.path("unit").asText("")), 10));
                ingredients.add(m);
            });
            List<String> steps = new ArrayList<>();
            root.path("steps").forEach(n -> {
                String s = truncate(sanitizeText(n.asText("")), 200);
                if (!s.isEmpty() && steps.size() < 12) steps.add(s);
            });
            try {
                ingredientsJson = objectMapper.writeValueAsString(ingredients);
                stepsJson = objectMapper.writeValueAsString(steps);
            } catch (Exception e) {
                throw new BusinessException("MENU_GENERATE_FAILED", "detail serialization failed");
            }
            try {
                jdbc.update("INSERT INTO dish_detail_cache(dish_name, ingredients_json, steps_json) VALUES (?, ?, ?)",
                        truncate(dish, 200), ingredientsJson, stepsJson);
            } catch (DuplicateKeyException race) {
                // another request cached it
            }
        } else {
            ingredientsJson = (String) cached.get(0).get("ingredients_json");
            stepsJson = (String) cached.get(0).get("steps_json");
        }
        try {
            List<Map<String, Object>> raw = objectMapper.readValue(ingredientsJson, new TypeReference<>() {});
            List<Ingredient> ingredients = raw.stream().map(m -> {
                Object amount = m.get("amount");
                String unit = m.get("unit") == null ? "" : String.valueOf(m.get("unit"));
                String qty;
                if (amount instanceof Number num) {
                    double scaled = num.doubleValue() * servings;
                    qty = (scaled == Math.rint(scaled) ? String.valueOf((long) scaled) : String.format(Locale.ROOT, "%.1f", scaled)) + unit;
                } else {
                    qty = unit.isEmpty() ? "适量" : unit;
                }
                return new Ingredient(String.valueOf(m.get("name")), qty);
            }).toList();
            List<String> steps = objectMapper.readValue(stepsJson, new TypeReference<>() {});
            return new DishDetail(item, servings, ingredients, steps);
        } catch (Exception e) {
            throw new BusinessException("MENU_GENERATE_FAILED", "bad cached detail");
        }
    }

    // ---------------------------------------------------------------- helpers

    public LocalDate currentMonday() {
        return mondayOf(LocalDate.now(clock));
    }

    private static LocalDate mondayOf(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    private static LocalDate parseDate(String raw) {
        try {
            return LocalDate.parse(raw == null ? "" : raw.trim());
        } catch (DateTimeParseException e) {
            throw new BusinessException("MENU_INVALID_DATE", "date must be yyyy-MM-dd");
        }
    }

    private static String parseMealType(String raw) {
        String mealType = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (!MEAL_TYPES.contains(mealType)) {
            throw new BusinessException("MENU_INVALID_MEAL_TYPE", "mealType must be BREAKFAST, LUNCH or DINNER");
        }
        return mealType;
    }

    private static String mealKey(LocalDate date, String meal) {
        return date + "|" + meal;
    }

    private static LocalDate toLocalDate(Object o) {
        if (o instanceof Date d) return d.toLocalDate();
        if (o instanceof LocalDate l) return l;
        return LocalDate.parse(String.valueOf(o).substring(0, 10));
    }

    private boolean menuExists(String familyId, LocalDate monday) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(1) FROM family_weekly_menu WHERE family_id = ? AND week_of = ?",
                Integer.class, familyId, Date.valueOf(monday));
        return n != null && n > 0;
    }

    private WeeklyMenuResponse loadMenu(FamilyContext ctx, LocalDate monday) {
        return loadMenu(ctx, ctx.familyId(), monday);
    }

    private WeeklyMenuResponse loadMenu(FamilyContext ctx, String familyId, LocalDate monday) {
        boolean cityMenu = ctx == null;
        List<Map<String, Object>> header = jdbc.queryForList(
                "SELECT city, season_tip, key_vegetables_json FROM family_weekly_menu WHERE family_id = ? AND week_of = ?",
                familyId, Date.valueOf(monday));
        boolean generated = !header.isEmpty();
        String city = generated ? (String) header.get(0).get("city") : null;
        String seasonTip = generated ? (String) header.get(0).get("season_tip") : null;
        Map<String, List<String>> keyVegetables = Map.of();
        if (generated && header.get(0).get("key_vegetables_json") != null) {
            try {
                keyVegetables = objectMapper.readValue(String.valueOf(header.get(0).get("key_vegetables_json")),
                        new TypeReference<Map<String, List<String>>>() {});
            } catch (Exception e) {
                log.warn("[Menu] Bad key_vegetables_json for family {} week {}", familyId, monday);
            }
        }
        if (city == null) {
            city = cityMenu ? familyId.substring(CITY_FAMILY_PREFIX.length()) : familyCity(familyId);
        }
        String status = generated ? "GENERATED" : ("FAILED".equals(attemptStatus(familyId, monday)) ? "FAILED" : "NOT_GENERATED");
        boolean generatable = !generated && !cityMenu && !ctx.isDevice()
                && (monday.equals(currentMonday()) || monday.equals(currentMonday().plusWeeks(1)));

        List<MenuItem> items = loadItems(ctx, familyId, "week_of = ?", Date.valueOf(monday));
        Map<String, List<MenuItem>> byDate = items.stream()
                .collect(Collectors.groupingBy(MenuItem::date, LinkedHashMap::new, Collectors.toList()));
        MealPlanService.Plan plan = cityMenu ? null : mealPlan.plan(familyId, monday, monday.plusDays(6));
        Map<String, Adjustment> adjustments = cityMenu ? Map.of() : latestAdjustments(familyId, monday);

        List<DayMenu> days = new ArrayList<>(7);
        for (int i = 0; i < 7; i++) {
            LocalDate d = monday.plusDays(i);
            String date = d.toString();
            List<MenuItem> dayItems = byDate.getOrDefault(date, List.of());
            List<MealView> meals = new ArrayList<>(3);
            for (String meal : MEAL_TYPES) {
                int hc = cityMenu ? MealPlanService.DEFAULT_HEADCOUNT : plan.headcount(d, meal);
                meals.add(new MealView(meal, hc, MealPlanService.targetDishCount(meal, hc), mealPlan.isPast(d, meal),
                        dayItems.stream().filter(it -> meal.equals(it.mealType())).toList(),
                        adjustments.get(mealKey(d, meal))));
            }
            days.add(new DayMenu(date, DAY_LABELS[i],
                    joinMeal(dayItems, "BREAKFAST"), joinMeal(dayItems, "LUNCH"), joinMeal(dayItems, "DINNER"),
                    keyVegetables.getOrDefault(date, List.of()), dayItems, meals));
        }
        String scheduledAt = monday.minusDays(1).atTime(15, 0).toString() + ":00";
        return new WeeklyMenuResponse(
                cityMenu ? null : familyId,
                cityMenu ? null : ctx.familyName(),
                monday.toString(), city,
                cityMenu ? List.of() : familyCuisines(familyId),
                status, generated, scheduledAt, generatable,
                seasonTip == null ? "" : seasonTip, days);
    }

    private Map<String, Adjustment> latestAdjustments(String familyId, LocalDate monday) {
        Map<String, Adjustment> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT adjustment_id, menu_date, meal_type, headcount FROM menu_adjustment"
                        + " WHERE family_id = ? AND menu_date BETWEEN ? AND ? AND undone = 0 ORDER BY id",
                familyId, Date.valueOf(monday), Date.valueOf(monday.plusDays(6)))) {
            String id = (String) r.get("adjustment_id");
            List<String> itemIds = jdbc.queryForList("SELECT item_id FROM family_menu_item WHERE adjustment_id = ? AND deleted_at IS NULL ORDER BY id",
                    String.class, id);
            if (itemIds.isEmpty()) continue;
            out.put(mealKey(toLocalDate(r.get("menu_date")), (String) r.get("meal_type")),
                    new Adjustment(id, ((Number) r.get("headcount")).intValue(), itemIds));
        }
        return out;
    }

    private MenuItem findItem(FamilyContext ctx, String itemId) {
        List<MenuItem> items = loadItems(ctx, ctx.familyId(), "item_id = ?", itemId);
        if (items.isEmpty()) {
            throw new BusinessException("MENU_ITEM_NOT_FOUND", "menu item not found");
        }
        return items.get(0);
    }

    private Map<String, Object> requireItemRow(String familyId, String itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM family_menu_item WHERE item_id = ? AND family_id = ? AND deleted_at IS NULL", itemId, familyId);
        if (rows.isEmpty()) {
            throw new BusinessException("MENU_ITEM_NOT_FOUND", "menu item not found");
        }
        return rows.get(0);
    }

    private List<MenuItem> loadItems(FamilyContext ctx, String familyId, String where, Object arg) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT item_id, menu_date, meal_type, dish_name, source, created_by, created_by_member, created_at,
                       category, cook_minutes, reason, previous_dish_name
                FROM family_menu_item
                WHERE family_id = ? AND deleted_at IS NULL AND """ + " " + where + """
                 ORDER BY menu_date ASC, CASE source WHEN 'AUTO' THEN 0 ELSE 1 END ASC, created_at ASC, id ASC
                """, familyId, arg);
        if (rows.isEmpty()) return List.of();
        boolean cityMenu = ctx == null;
        Map<String, String> names = cityMenu ? Map.of() : access.memberNames(familyId);
        Map<String, List<String>> likes = new HashMap<>();
        if (!cityMenu) {
            List<String> ids = rows.stream().map(r -> (String) r.get("item_id")).toList();
            String placeholders = ids.stream().map(x -> "?").collect(Collectors.joining(","));
            jdbc.query("SELECT item_id, member_id FROM menu_item_like WHERE item_id IN (" + placeholders + ") ORDER BY id",
                    rs -> {
                        likes.computeIfAbsent(rs.getString("item_id"), k -> new ArrayList<>()).add(rs.getString("member_id"));
                    }, ids.toArray());
        }
        String me = cityMenu ? null : ctx.memberId();
        boolean device = !cityMenu && ctx.isDevice();
        List<MenuItem> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            String itemId = (String) r.get("item_id");
            LocalDate date = toLocalDate(r.get("menu_date"));
            String meal = (String) r.get("meal_type");
            String source = (String) r.get("source");
            String addedById = (String) r.get("created_by_member");
            List<String> likers = likes.getOrDefault(itemId, List.of());
            Timestamp createdAt = (Timestamp) r.get("created_at");
            Object minutes = r.get("cook_minutes");
            out.add(new MenuItem(
                    itemId, date.toString(), meal, (String) r.get("dish_name"),
                    (String) r.get("category"),
                    minutes == null ? null : ((Number) minutes).intValue(),
                    (String) r.get("reason"),
                    source,
                    (String) r.get("created_by"),
                    addedById == null ? null : new MemberRef(addedById, names.get(addedById)),
                    createdAt == null ? null : createdAt.toLocalDateTime().toString(),
                    likers.size(),
                    me != null && likers.contains(me),
                    likers.stream().map(id -> new MemberRef(id, names.get(id))).toList(),
                    !cityMenu && !device && SOURCE_AUTO.equals(source) && !mealPlan.isPast(date, meal),
                    !cityMenu && !device,
                    (String) r.get("previous_dish_name"),
                    null));
        }
        return out;
    }

    private static MenuItem withSimilar(MenuItem i, List<String> similar) {
        return new MenuItem(i.itemId(), i.date(), i.mealType(), i.dishName(), i.category(), i.cookMinutes(), i.reason(),
                i.source(), i.createdBy(), i.addedBy(), i.createdAt(), i.likeCount(), i.likedByMe(), i.likedBy(),
                i.canSwap(), i.canDelete(), i.previousDishName(), similar);
    }

    /** Same dish or one name contains the other (e.g. 腌笃鲜 / 冬笋腌笃鲜). */
    static boolean similar(String a, String b) {
        if (a == null || b == null || a.length() < 2 || b.length() < 2) return false;
        return a.equals(b) || a.contains(b) || b.contains(a);
    }

    private static String joinMeal(List<MenuItem> items, String mealType) {
        return items.stream()
                .filter(it -> mealType.equals(it.mealType()))
                .map(MenuItem::dishName)
                .collect(Collectors.joining("；"));
    }

    private String insertAutoItem(String familyId, LocalDate weekStart, LocalDate date, String mealType, GeneratedDish g,
                                  String adjustmentId) {
        String itemId = FamilyIds.newId("MI");
        jdbc.update("""
                INSERT INTO family_menu_item(item_id, family_id, week_of, menu_date, meal_type, dish_name, source, created_by,
                                             category, cook_minutes, reason, adjustment_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, itemId, familyId, Date.valueOf(weekStart), Date.valueOf(date), mealType, g.name, SOURCE_AUTO,
                g.category, g.cookMinutes, g.reason, adjustmentId);
        return itemId;
    }

    private List<String> dishNames(String familyId, LocalDate monday) {
        return jdbc.queryForList("SELECT dish_name FROM family_menu_item WHERE family_id = ? AND week_of = ? AND deleted_at IS NULL",
                String.class, familyId, Date.valueOf(monday));
    }

    /** Family's menu city: 饮食偏好 city, else the head's city, else nationwide. */
    public String familyCity(String familyId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT city, head_user_id FROM family WHERE family_id = ?", familyId);
        if (rows.isEmpty()) return CityNames.NATIONWIDE;
        String city = (String) rows.get(0).get("city");
        if (city != null && !city.isBlank()) return city;
        String headCity = access.userCity((String) rows.get(0).get("head_user_id"));
        return headCity == null ? CityNames.NATIONWIDE : headCity;
    }

    public List<String> familyCuisines(String familyId) {
        List<String> rows = jdbc.queryForList("SELECT cuisines FROM family WHERE family_id = ?", String.class, familyId);
        if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) return List.of();
        return List.of(rows.get(0).split("、"));
    }

    /** Most-liked dishes: likes on this family's menus plus app members' long-term preferences. */
    private List<String> getFamilyTopDishes(String familyId) {
        try {
            LinkedHashSet<String> out = new LinkedHashSet<>(jdbc.queryForList("""
                    SELECT i.dish_name FROM menu_item_like l JOIN family_menu_item i ON i.item_id = l.item_id
                    WHERE i.family_id = ? GROUP BY i.dish_name ORDER BY COUNT(1) DESC, i.dish_name ASC LIMIT ?
                    """, String.class, familyId, TOP_DISH_LIMIT));
            List<String> userIds = access.listMembers(familyId, false).stream()
                    .map(Member::userId).filter(java.util.Objects::nonNull).toList();
            if (!userIds.isEmpty() && out.size() < TOP_DISH_LIMIT) {
                String placeholders = userIds.stream().map(x -> "?").collect(Collectors.joining(","));
                List<Object> args = new ArrayList<>(userIds);
                args.add(TOP_DISH_LIMIT);
                out.addAll(jdbc.queryForList(
                        "SELECT dish_name FROM dish_preferences WHERE user_id IN (" + placeholders + ")"
                                + " GROUP BY dish_name ORDER BY SUM(weight) DESC, dish_name ASC LIMIT ?",
                        String.class, args.toArray()));
            }
            return out.stream().limit(TOP_DISH_LIMIT).toList();
        } catch (Exception e) {
            log.warn("Failed to load dish preferences for family {}: {}", familyId, e.getMessage());
            return List.of();
        }
    }

    // ------------------------------------------------------------------ LLM

    private List<GeneratedDish> askForDishes(String familyId, LocalDate date, String meal, int count, String category, String task) {
        MealPlanService.Plan plan = mealPlan.plan(familyId, date, date);
        DietSummary diet = familyService.dietOf(plan.eaters(date, meal));
        int headcount = plan.headcount(date, meal);
        LinkedHashSet<String> avoidNames = new LinkedHashSet<>(dishNames(familyId, mondayOf(date)));
        avoidNames.addAll(dishNames(familyId, mondayOf(date).minusWeeks(1)));
        String prompt = buildDishPrompt(task, familyCity(familyId), familyCuisines(familyId), date, meal, headcount, count,
                category, diet, avoidNames);
        JsonNode root = parseJson(llmProvider.chat(prompt, ""));
        List<GeneratedDish> out = new ArrayList<>();
        for (GeneratedDish g : parseDishes(root.path("dishes"))) {
            if (avoidNames.contains(g.name)) continue;
            out.add(g);
        }
        return out;
    }

    static List<GeneratedDish> parseDishes(JsonNode node) {
        List<GeneratedDish> out = new ArrayList<>();
        if (node == null || node.isMissingNode() || node.isNull()) return out;
        if (node.isTextual()) {
            for (String part : node.asText().split("[；;]")) {
                String name = truncate(sanitizeDishName(part), MAX_AUTO_DISH_LENGTH);
                if (!name.isEmpty()) out.add(new GeneratedDish(name, null, null, null));
            }
            return out;
        }
        if (node.isArray()) {
            for (JsonNode n : node) {
                if (n.isTextual()) {
                    String name = truncate(sanitizeDishName(n.asText()), MAX_AUTO_DISH_LENGTH);
                    if (!name.isEmpty()) out.add(new GeneratedDish(name, null, null, null));
                    continue;
                }
                String name = truncate(sanitizeDishName(n.path("name").asText("")), MAX_AUTO_DISH_LENGTH);
                if (name.isEmpty()) continue;
                String cat = n.path("category").asText("").toUpperCase(Locale.ROOT);
                Integer minutes = n.path("cookMinutes").isNumber() ? Math.max(0, Math.min(600, n.path("cookMinutes").asInt())) : null;
                String reason = truncate(sanitizeText(n.path("reason").asText("")), 100);
                out.add(new GeneratedDish(name, CATEGORIES.contains(cat) ? cat : null, minutes, reason.isEmpty() ? null : reason));
            }
        }
        return out;
    }

    record GeneratedDish(String name, String category, Integer cookMinutes, String reason) {}

    private String determineSeason(int month) {
        if (month >= 3 && month <= 5) return "春季";
        if (month >= 6 && month <= 8) return "夏季";
        if (month >= 9 && month <= 11) return "秋季";
        return "冬季";
    }

    private void appendGuidelines(StringBuilder sb) {
        sb.append("【膳食指南核心准则（《中国居民膳食指南（2022）》）】\n")
          .append("1. 食物多样，谷类为主——每天至少12种食物，全周25种以上；安排1-2次粗粮/杂粮\n")
          .append("2. 多蔬果、奶类、大豆——每人每天蔬菜≥300g，其中深色蔬菜占一半；每周安排豆制品≥3次\n")
          .append("3. 适量鱼禽蛋瘦肉——鱼、禽、蛋和瘦肉合计每人每天120–200克；每周至少2次水产品；少吃肥肉和加工肉\n")
          .append("4. 少盐少油控糖——烹饪方式优先蒸、煮、炖、拌，减少油炸\n")
          .append("5. 早餐营养充足——包含谷物+蛋白质（蛋/奶/豆）\n\n");
    }

    private static void appendDiet(StringBuilder sb, DietSummary diet) {
        if (diet.isEmpty()) return;
        sb.append("【硬性要求：忌口与过敏】以下食材一律不能出现在任何菜里（包括配料和调味）：\n");
        if (!diet.allergies().isEmpty()) sb.append("- 过敏：").append(String.join("、", diet.allergies())).append("\n");
        if (!diet.avoid().isEmpty()) sb.append("- 不吃：").append(String.join("、", diet.avoid())).append("\n");
        sb.append("\n");
    }

    private String buildWeekPrompt(String city, List<String> cuisines, LocalDate weekStart, Map<String, Integer> needed,
                                   Map<String, Integer> headcounts, Map<String, List<String>> manual, DietSummary diet,
                                   List<String> topDishes, List<String> lastWeek) {
        StringBuilder sb = new StringBuilder();
        sb.append("[TASK:WEEK]\n");
        sb.append("你是一位专业的家庭营养师，请为").append(city).append("的一个家庭生成").append(weekStart)
          .append("开始的一周菜单。\n\n");
        appendGuidelines(sb);
        sb.append("【地域与季节】当前季节：").append(determineSeason(weekStart.getMonthValue()))
          .append("，请重点推荐").append(city).append("当季新鲜时蔬。");
        if (!cuisines.isEmpty()) {
            sb.append("家里偏爱：").append(String.join("、", cuisines)).append("。");
        }
        sb.append("\n\n");
        appendDiet(sb, diet);
        if (!topDishes.isEmpty()) {
            sb.append("【家庭偏好】家人喜欢以下菜品，可适当安排（不必全部出现，可做变化）：\n");
            topDishes.forEach(d -> sb.append("- ").append(sanitizeDishName(d)).append("\n"));
            sb.append("\n");
        }
        if (!lastWeek.isEmpty()) {
            sb.append("【避免重复】上周已经吃过：").append(lastWeek.stream().map(MenuService::sanitizeDishName).distinct()
                    .limit(40).collect(Collectors.joining("、"))).append("。本周也不要重复同一道菜。\n\n");
        }
        sb.append("【每餐道数】按在家吃饭的人数安排，汤算一道；早餐2样。数量必须严格一致，0表示这餐不在家吃，返回空数组：\n");
        for (int i = 0; i < 7; i++) {
            LocalDate d = weekStart.plusDays(i);
            sb.append(d).append(" ").append(DAY_LABELS[i]).append("：");
            List<String> parts = new ArrayList<>();
            for (String meal : MEAL_TYPES) {
                String key = mealKey(d, meal);
                StringBuilder p = new StringBuilder(MEAL_LABELS.get(meal)).append(needed.get(key)).append("道")
                        .append("（").append(headcounts.get(key)).append("人");
                List<String> m = manual.getOrDefault(key, List.of());
                if (!m.isEmpty()) {
                    p.append("，家人已加：").append(m.stream().map(MenuService::sanitizeDishName).collect(Collectors.joining("、")))
                     .append("，请搭配不要重复");
                }
                p.append("）");
                parts.add(p.toString());
            }
            sb.append(String.join("，", parts)).append("\n");
        }
        sb.append("\n一人吃的餐选简单快手菜（30分钟内）；只有老人吃的餐偏软烂。\n\n");
        sb.append("请返回严格的JSON格式（不要包含任何其他文字）：\n")
          .append("{\n  \"weekOf\": \"").append(weekStart).append("\",\n  \"city\": \"").append(city).append("\",\n")
          .append("  \"days\": [\n    {\n      \"date\": \"YYYY-MM-DD\",\n      \"dayLabel\": \"周一\",\n")
          .append("      \"breakfast\": [{\"name\": \"菜名\", \"category\": \"STAPLE\", \"cookMinutes\": 15, \"reason\": \"推荐理由（10字内）\"}],\n")
          .append("      \"lunch\": [ ... ],\n      \"dinner\": [ ... ],\n")
          .append("      \"keyVegetables\": [\"时蔬1\", \"时蔬2\"]\n    },\n    ... (共7天，周一到周日)\n  ],\n")
          .append("  \"seasonTip\": \"当季饮食小贴士（1-2句话）\"\n}\n")
          .append("category 只能是 MEAT（荤）、VEG（素）、SOUP（汤）、STAPLE（主食）、OTHER 之一。");
        return sb.toString();
    }

    private String buildDishPrompt(String task, String city, List<String> cuisines, LocalDate date, String meal, int headcount,
                                   int count, String category, DietSummary diet, Set<String> avoidNames) {
        StringBuilder sb = new StringBuilder();
        sb.append("[TASK:").append(task).append("]\n");
        sb.append("你是一位专业的家庭营养师。请为").append(city).append("的一个家庭推荐").append(count).append("道")
          .append(date).append(MEAL_LABELS.get(meal)).append("的菜（这餐").append(headcount).append("人吃）");
        if (category != null) sb.append("，类别为").append(category);
        sb.append("。\n\n");
        appendGuidelines(sb);
        if (!cuisines.isEmpty()) sb.append("家里偏爱：").append(String.join("、", cuisines)).append("。\n");
        appendDiet(sb, diet);
        if (!avoidNames.isEmpty()) {
            sb.append("不要和这些菜重复：").append(avoidNames.stream().map(MenuService::sanitizeDishName).limit(60)
                    .collect(Collectors.joining("、"))).append("\n\n");
        }
        sb.append("请返回严格的JSON（不要包含任何其他文字）：\n")
          .append("{\"dishes\": [{\"name\": \"菜名\", \"category\": \"VEG\", \"cookMinutes\": 20, \"reason\": \"推荐理由（10字内）\"}]}\n")
          .append("category 只能是 MEAT、VEG、SOUP、STAPLE、OTHER 之一。");
        return sb.toString();
    }

    private String buildDetailPrompt(String dish) {
        return "[TASK:DETAIL]\n你是一位家常菜厨师。请给出“" + sanitizeDishName(dish) + "”的一人份食材用量和简要做法。\n"
                + "请返回严格的JSON（不要包含任何其他文字）：\n"
                + "{\"ingredients\": [{\"name\": \"食材\", \"amount\": 150, \"unit\": \"克\"}], \"steps\": [\"步骤1\", \"步骤2\"]}\n"
                + "调料类没有确定用量时 amount 省略、unit 写“适量”。步骤不超过8步。";
    }

    private JsonNode parseJson(String llmResponse) {
        try {
            return objectMapper.readTree(extractJson(llmResponse));
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse menu JSON: " + e.getMessage(), e);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    static String sanitizeDishName(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[\\p{Cntrl}\\n\\r`#*\\[\\]]", "").trim();
    }

    private static String sanitizeText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("[\\p{Cntrl}`#*\\[\\]]", "").trim();
    }

    static String extractJson(String raw) {
        if (raw == null) return "{}";
        String stripped = raw.replaceAll("```(?:json)?\\s*", "").replaceAll("```", "").trim();
        int start = stripped.indexOf('{');
        int end = stripped.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return stripped.substring(start, end + 1);
        }
        return stripped;
    }
}
