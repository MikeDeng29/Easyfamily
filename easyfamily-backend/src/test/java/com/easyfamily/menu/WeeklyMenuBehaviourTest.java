package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

/**
 * Weekly menu behaviour that was implemented but had no integration test:
 * scenarios A9–A11, C4, C7–C9, D5–D8, E2, F1–F2 of the scenarios doc.
 * Every test name starts with its scenario ID.
 */
class WeeklyMenuBehaviourTest extends MenuIntegrationTestSupport {

    private String familyIdOf(Session s) throws Exception {
        return weekly(s, nextMonday).path("familyId").asText();
    }

    // ------------------------------------------------------------------
    // A: family membership edge cases
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("A: family membership")
    class Membership {

        @Test
        @DisplayName("A9: given one phone listed by two heads, when that user queries, then they see the family that listed them first")
        void a9_phoneListedByTwoHeadsBelongsToEarliest() throws Exception {
            String sharedPhone = "13900000050";
            addFamilyMember(headA, "共享成员", sharedPhone, "亲戚");
            jdbc.update("UPDATE family_members SET created_at = TIMESTAMPADD(MINUTE, -10, created_at) WHERE member_phone = ?",
                    sharedPhone);
            addFamilyMember(headB, "共享成员", sharedPhone, "亲戚");
            addItem(headA, nextMonday, "LUNCH", "A家的菜");
            addItem(headB, nextMonday, "LUNCH", "B家的菜");

            JsonNode menu = weekly(login(sharedPhone), nextMonday);

            assertEquals(familyIdOf(headA), menu.path("familyId").asText());
            assertEquals(List.of("A家的菜"), dishNames(menu));
        }

        @Test
        @DisplayName("A10: given a member who registers family members of their own, when they query, then they head their own family")
        void a10_memberWhoListsOwnMembersBecomesHead() throws Exception {
            addItem(headA, nextMonday, "LUNCH", "A家的菜");
            addFamilyMember(memberA, "小明的孩子", "13900000060", "儿子");

            JsonNode menu = weekly(memberA, nextMonday);

            assertNotEquals(familyIdOf(headA), menu.path("familyId").asText());
            assertTrue(allItems(menu).isEmpty(), "memberA no longer sees family A's menu");
        }

        @Test
        @DisplayName("A11: given a head lists a phone before its owner ever logs in, when that person logs in, then they see the head's menu straight away")
        void a11_listedBeforeFirstLoginSeesHeadsMenu() throws Exception {
            String laterPhone = "13900000070";
            addFamilyMember(headA, "外婆", laterPhone, "外婆");
            addItem(headA, nextMonday, "DINNER", "外婆爱吃的鱼");

            JsonNode menu = weekly(login(laterPhone), nextMonday);

            assertEquals(familyIdOf(headA), menu.path("familyId").asText());
            assertEquals(List.of("外婆爱吃的鱼"), dishNames(menu));
        }
    }

    // ------------------------------------------------------------------
    // C: generation
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("C: generation")
    class Generation {

        @Test
        @DisplayName("C4: given the current week has no menu, when head and member query at the same moment, then exactly one set of AUTO dishes is stored and both see it")
        void c4_concurrentFirstQueriesStoreOneMenu() throws Exception {
            CountDownLatch bothInside = new CountDownLatch(2);
            doAnswer(inv -> {
                bothInside.countDown();
                bothInside.await(2, TimeUnit.SECONDS); // let both requests pass the "exists?" check
                return llmMenuJson(thisMonday);
            }).when(llmProvider).chat(anyString(), anyString());

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Callable<JsonNode>> calls = List.of(() -> weekly(headA, null), () -> weekly(memberA, null));
                List<JsonNode> views = new ArrayList<>();
                for (Future<JsonNode> f : pool.invokeAll(calls, 30, TimeUnit.SECONDS)) {
                    views.add(f.get());
                }

                Integer headers = jdbc.queryForObject(
                        "SELECT COUNT(1) FROM family_weekly_menu WHERE week_of = ?",
                        Integer.class, java.sql.Date.valueOf(thisMonday));
                assertEquals(1, headers);
                JsonNode after = weekly(headA, null);
                assertEquals(21, countSource(after, "AUTO"), "7 days x 3 meals, no duplicates");
                assertTrue(after.path("generated").asBoolean());
                assertEquals(views.get(0).path("familyId"), views.get(1).path("familyId"));
            } finally {
                pool.shutdownNow();
            }
        }

        @Test
        @DisplayName("C7: given the LLM fails for one family, when the Sunday job runs, then the other family still gets its menu")
        void c7_oneFamilyFailingDoesNotBlockOthers() throws Exception {
            setCity(headA, "北京");
            setCity(headB, "广州");
            doThrow(new RuntimeException("LLM down for 北京"))
                    .when(llmProvider).chat(contains("北京"), anyString());

            runSundayScheduler();

            assertFalse(weekly(memberA, nextMonday).path("generated").asBoolean());
            JsonNode b = weekly(memberB, nextMonday);
            assertTrue(b.path("generated").asBoolean());
            assertEquals(21, countSource(b, "AUTO"));
        }

        @Test
        @DisplayName("C8: given a messy LLM reply (code fence, preamble, 5 days, empty meal, 250-char dish, Markdown), when generating, then what is usable is stored cleanly")
        void c8_messyLlmReplyIsStoredSafely() throws Exception {
            List<Map<String, Object>> days = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                Map<String, Object> d = new HashMap<>();
                d.put("date", nextMonday.plusDays(i).toString());
                d.put("breakfast", "早餐" + i);
                d.put("lunch", i == 1 ? "" : "午餐" + i);
                d.put("dinner", i == 2 ? "长".repeat(250) : "**晚餐" + i + "**");
                d.put("keyVegetables", List.of("白菜"));
                days.add(d);
            }
            String json = objectMapper.writeValueAsString(Map.of("days", days, "seasonTip", "多喝汤"));
            doAnswer(inv -> "好的，以下是菜单：\n```json\n" + json + "\n```\n祝用餐愉快！")
                    .when(llmProvider).chat(anyString(), anyString());

            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);
            JsonNode menu = weekly(headA, nextMonday);

            assertTrue(menu.path("generated").asBoolean());
            assertEquals(7, menu.path("days").size());
            assertEquals(14, countSource(menu, "AUTO"), "5 days x 3 meals minus one empty lunch");
            assertTrue(itemsOf(menu, nextMonday.plusDays(1), "LUNCH").isEmpty(), "empty meal stores nothing");
            assertTrue(itemsOf(menu, nextMonday.plusDays(5), "BREAKFAST").isEmpty(), "missing days stay empty");
            assertEquals(200, itemsOf(menu, nextMonday.plusDays(2), "DINNER").get(0).path("dishName").asText().length());
            assertEquals("晚餐0", itemsOf(menu, nextMonday, "DINNER").get(0).path("dishName").asText(),
                    "Markdown markers are stripped");
            assertEquals("多喝汤", menu.path("seasonTip").asText());
        }

        @Test
        @DisplayName("C9: when generating, then the prompt names the family city, the season and the family's liked dishes")
        void c9_promptCarriesCitySeasonAndFavourites() throws Exception {
            setCity(headA, "成都");
            openProfile(memberA); // members count once they have a users row (the app opens the profile after login)
            jdbc.update("INSERT INTO dish_preferences(user_id, dish_name, weight) VALUES (?, '回锅肉', 3)", memberA.userId());

            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);

            String prompt = capturedPrompts().get(0);
            assertTrue(prompt.contains("成都"), "city");
            assertTrue(prompt.contains("冬季"), "season for a December week");
            assertTrue(prompt.contains("回锅肉"), "family favourite");
            assertTrue(prompt.contains(nextMonday.toString()), "week start");
        }
    }

    // ------------------------------------------------------------------
    // D: adding and deleting dishes
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("D: adding and deleting dishes")
    class AddAndDelete {

        @Test
        @DisplayName("D5: given invalid input, when adding a dish, then it is rejected and nothing is stored")
        void d5_invalidInputRejected() throws Exception {
            String day = nextMonday.toString();
            Map<String, Map<String, String>> cases = new java.util.LinkedHashMap<>();
            cases.put("INVALID_PARAM", Map.of("date", day, "mealType", "SNACK", "dishName", "饼干"));
            cases.put("BAD_REQUEST", Map.of("date", day, "mealType", "LUNCH", "dishName", ""));
            cases.put("INVALID_PARAM#markdown-only", Map.of("date", day, "mealType", "LUNCH", "dishName", "#`*[]"));
            cases.put("INVALID_PARAM#101", Map.of("date", day, "mealType", "LUNCH", "dishName", "菜".repeat(101)));
            cases.put("INVALID_PARAM#date", Map.of("date", "2026/12/07", "mealType", "LUNCH", "dishName", "面"));
            cases.put("INVALID_PARAM#month13", Map.of("date", "2026-13-01", "mealType", "LUNCH", "dishName", "面"));

            for (var c : cases.entrySet()) {
                String expected = c.getKey().split("#")[0];
                assertEquals(expected, postItem(memberA, c.getValue()).path("code").asText(), c.getKey());
            }
            Integer stored = jdbc.queryForObject("SELECT COUNT(1) FROM family_menu_item", Integer.class);
            assertEquals(0, stored);
        }

        @Test
        @DisplayName("D5: given a 100-char name, lower-case meal type and Markdown/control characters, when adding, then it is accepted and cleaned")
        void d5_boundaryAndSanitising() throws Exception {
            assertEquals("OK", postItem(memberA, Map.of(
                    "date", nextMonday.toString(), "mealType", "lunch", "dishName", "菜".repeat(100))).path("code").asText());
            JsonNode cleaned = postItem(memberA, Map.of(
                    "date", nextMonday.toString(), "mealType", "DINNER", "dishName", "  #红烧`肉*\n[特辣]\t "));
            assertEquals("OK", cleaned.path("code").asText());
            assertEquals("红烧肉特辣", cleaned.path("data").path("dishName").asText());
            assertEquals("DINNER", cleaned.path("data").path("mealType").asText());

            JsonNode menu = weekly(headA, nextMonday);
            assertEquals("LUNCH", itemsOf(menu, nextMonday, "LUNCH").get(0).path("mealType").asText());
            assertTrue(dishNames(menu).contains("红烧肉特辣"));
        }

        @Test
        @DisplayName("D6: given a dish added by one family member, when another member deletes it, then it is gone for everyone")
        void d6_memberDeletesSomeoneElsesDish() throws Exception {
            String byHead = addItemAndGetId(headA, nextMonday, "LUNCH", "户主加的菜");
            Session memberA2 = login("13900000003");
            addFamilyMember(headA, "小芳", "13900000003", "女儿");
            String byMember2 = addItemAndGetId(memberA2, nextMonday, "DINNER", "小芳加的菜");

            assertEquals("OK", deleteItem(memberA, byHead));
            assertEquals("OK", deleteItem(memberA, byMember2));

            for (Session s : List.of(headA, memberA, memberA2)) {
                assertTrue(allItems(weekly(s, nextMonday)).isEmpty());
            }
        }

        @Test
        @DisplayName("D7: when a member adds a dish to a date that has passed, then it is accepted and shown in that week")
        void d7_addToPastDate() throws Exception {
            LocalDate pastMonday = thisMonday.minusWeeks(2);
            LocalDate yesterday = PINNED_NOW.toLocalDate().minusDays(1);

            addItem(memberA, pastMonday.plusDays(3), "DINNER", "补记的晚饭");
            addItem(memberA, yesterday, "LUNCH", "昨天的午饭");

            assertEquals(List.of("补记的晚饭"), dishNames(weekly(headA, pastMonday)));
            JsonNode past = weekly(headA, pastMonday);
            assertFalse(past.path("generated").asBoolean());
            assertEquals(1, itemsOf(weekly(headA, null), yesterday, "LUNCH").stream()
                    .filter(i -> "MANUAL".equals(i.path("source").asText())).count());
        }

        @Test
        @DisplayName("D8: given an auto menu, when a member adds a dish to a meal, then it sits next to the auto dish and replaces nothing")
        void d8_manualCoexistsWithAuto() throws Exception {
            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);
            addItem(memberA, nextMonday, "LUNCH", "饺子");

            JsonNode menu = weekly(headA, nextMonday);
            List<JsonNode> lunch = itemsOf(menu, nextMonday, "LUNCH");
            assertEquals(List.of("AUTO午餐0", "饺子"), lunch.stream().map(i -> i.path("dishName").asText()).toList(),
                    "auto first, then the family's dish");
            assertEquals(22, allItems(menu).size(), "21 auto + 1 manual");
            assertEquals("AUTO午餐0；饺子", menu.path("days").get(0).path("lunch").asText());
        }
    }

    // ------------------------------------------------------------------
    // E: likes feed into generation
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("E: likes")
    class Likes {

        @Test
        @DisplayName("E2: given likes across the family and in another family, when generating, then the prompt holds the family's top 8 only")
        void e2_topEightFamilyFavouritesInPrompt() throws Exception {
            openProfile(memberA);
            openProfile(headB);
            // Ten dishes liked by family A with distinct totals: 菜01 highest ... 菜10 lowest.
            for (int i = 1; i <= 10; i++) {
                String dish = String.format("菜%02d", i);
                seedLike(i % 2 == 0 ? headA : memberA, dish, 20 - i);
            }
            seedLike(headB, "B家的招牌菜", 99);

            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);

            String prompt = capturedPrompts().get(0);
            for (int i = 1; i <= 8; i++) {
                assertTrue(prompt.contains(String.format("菜%02d", i)), "top dish " + i);
            }
            assertFalse(prompt.contains("菜09"));
            assertFalse(prompt.contains("菜10"));
            assertFalse(prompt.contains("B家的招牌菜"), "other family's likes never leak");
        }

        @Test
        @DisplayName("E2: given the head and a member like the same dish, then their likes add up for the family ranking")
        void e2_likesSumAcrossMembers() throws Exception {
            for (int i = 1; i <= 8; i++) {
                String dish = "单人菜" + i;
                seedLike(headA, dish, 3);
            }
            openProfile(memberA);
            seedLike(headA, "全家都爱", 2);
            seedLike(memberA, "全家都爱", 2); // 2 + 2 = 4 beats every single-person dish (3); either alone would not

            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);

            assertTrue(capturedPrompts().get(0).contains("全家都爱"));
        }

        /**
         * Seeds dish_preferences directly. POST /menu/preference uses MySQL-only SQL
         * (IF() inside ON DUPLICATE KEY UPDATE) that H2 cannot run, and is being
         * replaced by server-side per-person likes (E4).
         */
        private void seedLike(Session s, String dish, int weight) {
            jdbc.update("INSERT INTO dish_preferences(user_id, dish_name, weight) VALUES (?, ?, ?)", s.userId(), dish, weight);
        }
    }

    // ------------------------------------------------------------------
    // F: which city the menu is for
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("F: menu city")
    class MenuCity {

        @Test
        @DisplayName("F1: given the head has a city, then the menu and prompt use it even when a member has another")
        void f1_headCityWins() throws Exception {
            setCity(memberA, "广州");
            setCity(headA, "杭州");

            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);

            assertEquals("杭州", weekly(memberA, nextMonday).path("city").asText());
            assertTrue(capturedPrompts().get(0).contains("杭州"));
            assertFalse(capturedPrompts().get(0).contains("广州"));
        }

        @Test
        @DisplayName("F2: given the head has no city, then the member's city is used")
        void f2_memberCityFallback() throws Exception {
            openProfile(headA);
            setCity(memberA, "广州");

            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);

            assertEquals("广州", weekly(headA, nextMonday).path("city").asText());
        }

        @Test
        @DisplayName("F2: given nobody in the family has a city, then the menu is for 全国")
        void f2_nationwideFallback() throws Exception {
            menuService.generateWeekForFamily(familyIdOf(headA), nextMonday);

            assertEquals("全国", weekly(headA, nextMonday).path("city").asText());
            assertTrue(capturedPrompts().get(0).contains("全国"));
        }
    }
}
