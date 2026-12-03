package com.easyfamily.menu.service;

import com.easyfamily.ai.llm.LlmProvider;
import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.service.FamilyGroupService;
import com.easyfamily.menu.dto.MenuDtos.AddMenuItemRequest;
import com.easyfamily.menu.dto.MenuDtos.DayMenu;
import com.easyfamily.menu.dto.MenuDtos.GeneratedDay;
import com.easyfamily.menu.dto.MenuDtos.GeneratedMenu;
import com.easyfamily.menu.dto.MenuDtos.MenuItem;
import com.easyfamily.menu.dto.MenuDtos.WeeklyMenuResponse;
import com.fasterxml.jackson.core.type.TypeReference;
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
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * One shared weekly menu per family. The auto-generated part (source AUTO) is
 * produced by the LLM, normally by {@code MenuScheduler} on Sunday afternoon for
 * the following week; any family member can add dishes (source MANUAL).
 */
@Service
public class MenuService {

    private static final Logger log = LoggerFactory.getLogger(MenuService.class);

    public static final String SOURCE_AUTO = "AUTO";
    public static final String SOURCE_MANUAL = "MANUAL";
    public static final List<String> MEAL_TYPES = List.of("BREAKFAST", "LUNCH", "DINNER");

    private static final int TOP_DISH_LIMIT = 8;
    private static final int MAX_MANUAL_DISH_LENGTH = 100;
    private static final int MAX_AUTO_DISH_LENGTH = 200;
    private static final String[] DAY_LABELS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
    private static final String DEFAULT_CITY = "全国";

    private final LlmProvider llmProvider;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final FamilyGroupService familyGroupService;
    private final Clock clock;

    public MenuService(LlmProvider llmProvider,
                       ObjectMapper objectMapper,
                       JdbcTemplate jdbc,
                       TransactionTemplate tx,
                       FamilyGroupService familyGroupService,
                       Clock menuClock) {
        this.llmProvider = llmProvider;
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.tx = tx;
        this.familyGroupService = familyGroupService;
        this.clock = menuClock;
    }

    // ------------------------------------------------------------------ query

    /**
     * Returns the family's shared menu for the week containing {@code weekOf}
     * (any date; null = current week). For the current week, the auto menu is
     * generated on first access if the Sunday job has not produced it.
     */
    public WeeklyMenuResponse getWeeklyMenu(String userId, String phone, String weekOf) {
        String familyId = familyGroupService.resolveFamilyId(userId, phone);
        LocalDate monday = weekOf == null || weekOf.isBlank() ? currentMonday() : mondayOf(parseDate(weekOf));
        if (monday.equals(currentMonday()) && !menuExists(familyId, monday)) {
            try {
                generateWeekForFamily(familyId, monday);
            } catch (Exception e) {
                log.warn("[Menu] On-demand generation failed for family {} week {}: {}", familyId, monday, e.getMessage());
            }
        }
        return loadMenu(familyId, monday);
    }

    // --------------------------------------------------------------- generate

    /** Generates next week's menu for a family; called by the Sunday scheduler. */
    public boolean generateNextWeekForFamily(String familyId) {
        return generateWeekForFamily(familyId, currentMonday().plusWeeks(1));
    }

    /**
     * Generates the AUTO part of a family's menu for the week starting {@code monday}.
     * Idempotent: returns false without calling the LLM if it already exists.
     * Manual items are never touched.
     */
    public boolean generateWeekForFamily(String familyId, LocalDate monday) {
        LocalDate weekStart = mondayOf(monday);
        if (menuExists(familyId, weekStart)) {
            return false;
        }
        String city = resolveFamilyCity(familyId);
        List<String> topDishes = getFamilyTopDishes(familyId);
        String prompt = buildPrompt(city, weekStart.toString(), determineSeason(weekStart.getMonthValue()), topDishes);
        GeneratedMenu generated = parseMenuResponse(llmProvider.chat(prompt, ""));

        List<GeneratedDay> days = generated.days() == null ? List.of() : generated.days();
        Map<String, List<String>> keyVegetables = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(days.size(), 7); i++) {
            GeneratedDay day = days.get(i);
            if (day != null && day.keyVegetables() != null) {
                keyVegetables.put(weekStart.plusDays(i).toString(), day.keyVegetables());
            }
        }
        String keyVegJson;
        try {
            keyVegJson = objectMapper.writeValueAsString(keyVegetables);
        } catch (Exception e) {
            keyVegJson = "{}";
        }
        final String vegJson = keyVegJson;

        Boolean inserted = tx.execute(status -> {
            try {
                jdbc.update("""
                        INSERT INTO family_weekly_menu(family_id, week_of, city, season_tip, key_vegetables_json, generated_at)
                        VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                        """, familyId, Date.valueOf(weekStart), city, truncate(generated.seasonTip(), 500), vegJson);
            } catch (DuplicateKeyException race) {
                return false; // another member's request or the scheduler got there first
            }
            for (int i = 0; i < Math.min(days.size(), 7); i++) {
                GeneratedDay day = days.get(i);
                if (day == null) continue;
                LocalDate date = weekStart.plusDays(i);
                insertAutoItem(familyId, weekStart, date, "BREAKFAST", day.breakfast());
                insertAutoItem(familyId, weekStart, date, "LUNCH", day.lunch());
                insertAutoItem(familyId, weekStart, date, "DINNER", day.dinner());
            }
            return true;
        });
        return Boolean.TRUE.equals(inserted);
    }

    // ----------------------------------------------------------- manual items

    public MenuItem addManualItem(String userId, String phone, AddMenuItemRequest request) {
        String familyId = familyGroupService.resolveFamilyId(userId, phone);
        LocalDate date = parseDate(request.date());
        String mealType = request.mealType() == null ? "" : request.mealType().trim().toUpperCase(Locale.ROOT);
        if (!MEAL_TYPES.contains(mealType)) {
            throw new BusinessException("MENU_INVALID_MEAL_TYPE", "mealType must be BREAKFAST, LUNCH or DINNER");
        }
        String dishName = sanitizeDishName(request.dishName());
        if (dishName.isEmpty() || dishName.length() > MAX_MANUAL_DISH_LENGTH) {
            throw new BusinessException("MENU_INVALID_DISH_NAME", "dishName must be 1-" + MAX_MANUAL_DISH_LENGTH + " characters");
        }
        String itemId = "MI" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO family_menu_item(item_id, family_id, week_of, menu_date, meal_type, dish_name, source, created_by, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, itemId, familyId, Date.valueOf(mondayOf(date)), Date.valueOf(date), mealType, dishName, SOURCE_MANUAL, userId);
        return findItem(familyId, itemId);
    }

    /** Removes a manually added dish from the caller's family menu. */
    public void deleteManualItem(String userId, String phone, String itemId) {
        String familyId = familyGroupService.resolveFamilyId(userId, phone);
        int affected = jdbc.update(
                "DELETE FROM family_menu_item WHERE item_id = ? AND family_id = ? AND source = ?",
                itemId, familyId, SOURCE_MANUAL);
        if (affected <= 0) {
            throw new BusinessException("MENU_ITEM_NOT_FOUND", "menu item not found");
        }
    }

    // ------------------------------------------------------- dish preference

    /** Upserts a dish preference: inserts with weight=1, or increments weight on conflict (once per calendar day). */
    public void incrementDishWeight(String userId, String dishName) {
        String trimmed = sanitizeDishName(dishName == null ? "" : dishName);
        if (trimmed.isEmpty() || trimmed.length() > 200) return;
        jdbc.update("""
                INSERT INTO dish_preferences (user_id, dish_name, weight)
                VALUES (?, ?, 1)
                ON DUPLICATE KEY UPDATE weight = IF(DATE(updated_at) < CURDATE(), weight + 1, weight), updated_at = IF(DATE(updated_at) < CURDATE(), CURRENT_TIMESTAMP, updated_at)
                """, userId, trimmed);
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

    private boolean menuExists(String familyId, LocalDate monday) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(1) FROM family_weekly_menu WHERE family_id = ? AND week_of = ?",
                Integer.class, familyId, Date.valueOf(monday));
        return n != null && n > 0;
    }

    private WeeklyMenuResponse loadMenu(String familyId, LocalDate monday) {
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
            city = resolveFamilyCity(familyId);
        }

        List<MenuItem> items = jdbc.query("""
                SELECT item_id, menu_date, meal_type, dish_name, source, created_by, created_at
                FROM family_menu_item
                WHERE family_id = ? AND week_of = ?
                ORDER BY menu_date ASC, CASE source WHEN 'AUTO' THEN 0 ELSE 1 END ASC, created_at ASC, id ASC
                """, (rs, n) -> toItem(rs), familyId, Date.valueOf(monday));
        Map<String, List<MenuItem>> byDate = items.stream()
                .collect(Collectors.groupingBy(MenuItem::date, LinkedHashMap::new, Collectors.toList()));

        List<DayMenu> days = new ArrayList<>(7);
        for (int i = 0; i < 7; i++) {
            String date = monday.plusDays(i).toString();
            List<MenuItem> dayItems = byDate.getOrDefault(date, List.of());
            days.add(new DayMenu(
                    date,
                    DAY_LABELS[i],
                    joinMeal(dayItems, "BREAKFAST"),
                    joinMeal(dayItems, "LUNCH"),
                    joinMeal(dayItems, "DINNER"),
                    keyVegetables.getOrDefault(date, List.of()),
                    dayItems));
        }
        // city/seasonTip are never null: older app builds decode them as non-optional strings.
        return new WeeklyMenuResponse(familyId, monday.toString(), city, days, seasonTip == null ? "" : seasonTip, generated);
    }

    private MenuItem findItem(String familyId, String itemId) {
        return jdbc.queryForObject("""
                SELECT item_id, menu_date, meal_type, dish_name, source, created_by, created_at
                FROM family_menu_item WHERE family_id = ? AND item_id = ?
                """, (rs, n) -> toItem(rs), familyId, itemId);
    }

    private static MenuItem toItem(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp createdAt = rs.getTimestamp("created_at");
        return new MenuItem(
                rs.getString("item_id"),
                rs.getDate("menu_date").toLocalDate().toString(),
                rs.getString("meal_type"),
                rs.getString("dish_name"),
                rs.getString("source"),
                rs.getString("created_by"),
                createdAt == null ? null : createdAt.toLocalDateTime().toString());
    }

    private static String joinMeal(List<MenuItem> items, String mealType) {
        return items.stream()
                .filter(it -> mealType.equals(it.mealType()))
                .map(MenuItem::dishName)
                .collect(Collectors.joining("；"));
    }

    private void insertAutoItem(String familyId, LocalDate weekStart, LocalDate date, String mealType, String dish) {
        String name = truncate(sanitizeDishName(dish), MAX_AUTO_DISH_LENGTH);
        if (name == null || name.isEmpty()) return;
        jdbc.update("""
                INSERT INTO family_menu_item(item_id, family_id, week_of, menu_date, meal_type, dish_name, source, created_by, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, NULL, CURRENT_TIMESTAMP)
                """, "MI" + UUID.randomUUID().toString().replace("-", ""), familyId,
                Date.valueOf(weekStart), Date.valueOf(date), mealType, name, SOURCE_AUTO);
    }

    /** Head's city if set, otherwise the first member with a city, otherwise nationwide. */
    private String resolveFamilyCity(String familyId) {
        for (String uid : familyGroupService.listFamilyUserIds(familyId)) {
            List<String> cities = jdbc.queryForList("SELECT city FROM users WHERE user_id = ? LIMIT 1", String.class, uid);
            if (!cities.isEmpty() && cities.get(0) != null && !cities.get(0).isBlank()) {
                return cities.get(0).trim();
            }
        }
        return DEFAULT_CITY;
    }

    /** Most-liked dishes across all family members. */
    private List<String> getFamilyTopDishes(String familyId) {
        try {
            List<String> userIds = familyGroupService.listFamilyUserIds(familyId);
            String placeholders = userIds.stream().map(x -> "?").collect(Collectors.joining(","));
            List<Object> args = new ArrayList<>(userIds);
            args.add(TOP_DISH_LIMIT);
            return jdbc.queryForList(
                    "SELECT dish_name FROM dish_preferences WHERE user_id IN (" + placeholders + ")"
                            + " GROUP BY dish_name ORDER BY SUM(weight) DESC, dish_name ASC LIMIT ?",
                    String.class, args.toArray());
        } catch (Exception e) {
            log.warn("Failed to load dish preferences for family {}: {}", familyId, e.getMessage());
            return List.of();
        }
    }

    private String determineSeason(int month) {
        if (month >= 3 && month <= 5) return "春季";
        if (month >= 6 && month <= 8) return "夏季";
        if (month >= 9 && month <= 11) return "秋季";
        return "冬季";
    }

    private String buildPrompt(String city, String weekOf, String season, List<String> topDishes) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是一位专业的家庭营养师，请严格遵照《中国居民膳食指南（2022）》为").append(city)
          .append("家庭生成本周（").append(weekOf).append("开始的一周）的菜单计划。\n\n");

        sb.append("【膳食指南核心准则】\n")
          .append("1. 食物多样，谷类为主——每天至少12种食物，全周25种以上；安排1-2次粗粮/杂粮\n")
          .append("2. 多蔬果、奶类、大豆——每天蔬菜≥300g，其中深色蔬菜占一半；每周安排豆制品≥3次\n")
          .append("3. 适量鱼禽蛋瘦肉——红肉（猪牛羊）每周≤3次，优先安排鱼虾≥2次\n")
          .append("4. 少盐少油控糖——烹饪方式优先蒸、煮、炖、拌，减少油炸\n")
          .append("5. 早餐营养充足——必须包含谷物+蛋白质（蛋/奶/豆）+果蔬\n\n");

        sb.append("【地域与季节】当前季节：").append(season)
          .append("，请重点推荐").append(city).append("当季新鲜时蔬。\n\n");

        if (!topDishes.isEmpty()) {
            sb.append("【家庭偏好】该家庭喜欢以下菜品，请在本周菜单中适当安排（不必全部出现，可做变化）：\n");
            topDishes.forEach(d -> sb.append("- ").append(sanitizeDishName(d)).append("\n"));
            sb.append("\n");
        }

        sb.append("请返回严格的JSON格式（不要包含任何其他文字），格式如下：\n")
          .append("{\n")
          .append("  \"weekOf\": \"").append(weekOf).append("\",\n")
          .append("  \"city\": \"").append(city).append("\",\n")
          .append("  \"days\": [\n")
          .append("    {\n")
          .append("      \"date\": \"YYYY-MM-DD\",\n")
          .append("      \"dayLabel\": \"周一\",\n")
          .append("      \"breakfast\": \"早餐描述（1句话，需含谷物+蛋白质）\",\n")
          .append("      \"lunch\": \"午餐描述（1句话）\",\n")
          .append("      \"dinner\": \"晚餐描述（1句话）\",\n")
          .append("      \"keyVegetables\": [\"时蔬1\", \"时蔬2\"]\n")
          .append("    },\n")
          .append("    ... (共7天，周一到周日)\n")
          .append("  ],\n")
          .append("  \"seasonTip\": \"当季饮食小贴士（1-2句话）\"\n")
          .append("}");

        return sb.toString();
    }

    private GeneratedMenu parseMenuResponse(String llmResponse) {
        String json = extractJson(llmResponse);
        try {
            return objectMapper.readerFor(GeneratedMenu.class)
                    .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(json);
        } catch (Exception e) {
            throw new RuntimeException("Failed to parse weekly menu JSON: " + e.getMessage(), e);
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
