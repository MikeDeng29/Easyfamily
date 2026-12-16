package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doThrow;

/**
 * Weekly menu rules decided 2026-12-04, written against the family-assistant
 * API contract: C10, D4, D9, D10, E4, F4, J1–J8, K1–K2 and nutrition.
 * Family A = head + one member (2 people) unless a test adds more.
 */
class WeeklyMenuNewRulesTest extends FamilyAssistantTestSupport {

    // ------------------------------------------------------------------
    // C10: 待生成 and "generate now"
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("C10: not generated yet / generate now")
    class GenerateNow {

        @Test
        @DisplayName("C10: before Sunday 15:00 next week is NOT_GENERATED, can be generated now, and dishes can already be added")
        void c10_nextWeekPending() throws Exception {
            addItem(memberA, nextMonday, "DINNER", "先加的菜");

            JsonNode m = menu(headA, nextMonday);
            assertEquals("NOT_GENERATED", m.path("status").asText());
            assertFalse(m.path("generated").asBoolean());
            assertTrue(m.path("canGenerateNow").asBoolean());
            assertEquals("2026-12-06T15:00:00", m.path("scheduledGenerateAt").asText());
            assertEquals(List.of("先加的菜"), dishNames(m));
            assertEquals(0, llmCallsWithTag("[TASK:WEEK]"));
        }

        @Test
        @DisplayName("C10: generate now fills the week; a second call is idempotent; the Sunday job then skips the family")
        void c10_generateNowThenSchedulerSkips() throws Exception {
            JsonNode first = generate(memberA, nextMonday);
            assertEquals("OK", code(first));
            JsonNode m = menu(headA, nextMonday);
            assertEquals("GENERATED", m.path("status").asText());
            assertFalse(m.path("canGenerateNow").asBoolean());
            assertTrue(countSource(m, "AUTO") > 0);

            assertEquals("OK", code(generate(headA, nextMonday)));
            clock.setShanghai(LocalDateTime.of(2026, 12, 6, 15, 0));
            runSundayScheduler();

            assertEquals(m.path("days"), menu(headA, nextMonday).path("days"), "scheduler left family A's week untouched");
            assertEquals("GENERATED", menu(headB, nextMonday).path("status").asText(), "scheduler still ran for B");
        }

        @Test
        @DisplayName("C10: only this week and next week can be generated")
        void c10_onlyThisOrNextWeek() throws Exception {
            assertEquals("INVALID_PARAM", code(generate(headA, nextMonday.plusWeeks(1))));
            assertEquals("INVALID_PARAM", code(generate(headA, thisMonday.minusWeeks(1))));
        }

        @Test
        @DisplayName("C10: when the model fails, generate now returns MENU_GENERATE_FAILED, the week shows FAILED, and a retry works")
        void c10_failureThenRetry() throws Exception {
            doThrow(new RuntimeException("LLM down")).when(llmProvider).chat(startsWith("[TASK:WEEK]"), anyString());
            assertEquals("MENU_GENERATE_FAILED", code(generate(headA, nextMonday)));
            assertEquals("FAILED", menu(headA, nextMonday).path("status").asText());

            routeLlmByTask();
            clock.setShanghai(PINNED_NOW.plusMinutes(2)); // past the 1-minute per-family guard
            assertEquals("OK", code(generate(headA, nextMonday)));
            assertEquals("GENERATED", menu(memberA, nextMonday).path("status").asText());
        }

        @Test
        @DisplayName("C10: guests and other families cannot trigger generation for family A")
        void c10_unauthenticatedCannotGenerate() throws Exception {
            assertEquals("UNAUTHORIZED", code(call(HttpMethod.POST, "/api/v1/menu/weekly/generate", null,
                    Map.of("weekOf", nextMonday.toString()))));
            generate(headB, nextMonday);
            assertEquals("NOT_GENERATED", menu(headA, nextMonday).path("status").asText());
        }
    }

    // ------------------------------------------------------------------
    // J1–J2: how many dishes per meal
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("J1/J2: dish count follows who eats")
    class DishCount {

        @Test
        @DisplayName("J2: two people → lunch and dinner 2 dishes, breakfast 2 items")
        void j2_twoPeople() throws Exception {
            generate(headA, nextMonday);
            JsonNode m = menu(headA, nextMonday);
            for (String meal : List.of("BREAKFAST", "LUNCH", "DINNER")) {
                JsonNode x = meal(m, nextMonday, meal);
                assertEquals(2, x.path("headcount").asInt(), meal);
                assertEquals(2, x.path("targetDishCount").asInt(), meal);
                assertEquals(2, x.path("items").size(), meal);
            }
        }

        @Test
        @DisplayName("J2: five people (members without the app count) → 5 dishes at lunch and dinner, still 2 at breakfast")
        void j2_fivePeopleNoUpperCap() throws Exception {
            addNoAppMember(headA, familyA, "奶奶", "SENIOR");
            addNoAppMember(headA, familyA, "爷爷", "SENIOR");
            addNoAppMember(headA, familyA, "小宝", "CHILD");
            generate(headA, nextMonday);

            JsonNode m = menu(memberA, nextMonday);
            assertEquals(5, meal(m, nextMonday, "LUNCH").path("items").size());
            assertEquals(5, meal(m, nextMonday, "DINNER").path("targetDishCount").asInt());
            assertEquals(2, meal(m, nextMonday, "BREAKFAST").path("items").size());
        }

        @Test
        @DisplayName("J2: one person at home still gets 2 dishes; nobody at home gets none")
        void j2_minimumTwoAndZero() throws Exception {
            String memberAId = memberIdOf(headA, familyA, memberA);
            String headId = memberIdOf(headA, familyA, headA);
            ok(HttpMethod.PUT, "/api/v1/families/" + familyA + "/meal-schedule/" + memberAId, memberA, Map.of(
                    "weekday", Map.of("breakfast", true, "lunch", false, "dinner", false),
                    "weekend", Map.of("breakfast", true, "lunch", true, "dinner", true)));
            ok(HttpMethod.PUT, "/api/v1/families/" + familyA + "/meal-schedule/" + headId, headA, Map.of(
                    "weekday", Map.of("breakfast", true, "lunch", false, "dinner", true),
                    "weekend", Map.of("breakfast", true, "lunch", true, "dinner", true)));
            generate(headA, nextMonday);

            JsonNode m = menu(headA, nextMonday);
            JsonNode dinner = meal(m, nextMonday, "DINNER");
            assertEquals(1, dinner.path("headcount").asInt());
            assertEquals(2, dinner.path("items").size(), "minimum 2");
            JsonNode lunch = meal(m, nextMonday, "LUNCH");
            assertEquals(0, lunch.path("headcount").asInt());
            assertEquals(0, lunch.path("items").size(), "nobody home, no dishes");
            assertEquals(2, meal(m, nextMonday.plusDays(5), "LUNCH").path("headcount").asInt(), "weekend schedule");
        }

        @Test
        @DisplayName("J2/C10: a dish added before generation counts toward the meal; auto dishes only fill the gap")
        void j2_manualCountsTowardTarget() throws Exception {
            addNoAppMember(headA, familyA, "奶奶", "SENIOR"); // 3 people
            addItem(memberA, nextMonday, "DINNER", "先加的菜");
            generate(headA, nextMonday);

            JsonNode dinner = meal(menu(headA, nextMonday), nextMonday, "DINNER");
            assertEquals(3, dinner.path("items").size());
            assertEquals(1, countIn(dinner, "MANUAL"));
            assertEquals(2, countIn(dinner, "AUTO"));
        }

        @Test
        @DisplayName("J1: a member may edit only their own schedule; the head may edit anyone's")
        void j1_scheduleEditRights() throws Exception {
            String headId = memberIdOf(headA, familyA, headA);
            String memberAId = memberIdOf(headA, familyA, memberA);
            Map<String, Object> body = Map.of(
                    "weekday", Map.of("breakfast", true, "lunch", false, "dinner", true),
                    "weekend", Map.of("breakfast", true, "lunch", true, "dinner", true));

            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.PUT,
                    "/api/v1/families/" + familyA + "/meal-schedule/" + headId, memberA, body)));
            assertEquals("OK", code(call(HttpMethod.PUT,
                    "/api/v1/families/" + familyA + "/meal-schedule/" + memberAId, headA, body)));
            assertEquals(1, meal(menu(headA, nextMonday), nextMonday, "LUNCH").path("headcount").asInt(),
                    "headcount updates immediately, even before generation");
        }
    }

    // ------------------------------------------------------------------
    // J3–J8: one-off changes after generation
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("J3–J8: one-off changes")
    class OneOffChanges {

        @Test
        @DisplayName("J3/J5: guests coming after generation change the headcount but no dish until 按人数补菜; then the meal is topped up with AUTO dishes")
        void j3_j5_guestsThenTopUp() throws Exception {
            generate(headA, nextMonday);
            LocalDate friday = nextMonday.plusDays(4);

            JsonNode change = ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", headA, Map.of(
                    "type", "GUESTS", "guestCount", 3, "startDate", friday.toString(), "endDate", friday.toString(),
                    "meals", List.of("DINNER")));
            JsonNode affected = change.path("affectedMeals").get(0);
            assertEquals(5, affected.path("headcount").asInt());
            assertEquals(5, affected.path("targetDishCount").asInt());
            assertEquals(2, affected.path("currentDishCount").asInt());
            assertEquals(2, meal(menu(headA, nextMonday), friday, "DINNER").path("items").size(), "no automatic change");

            JsonNode adj = ok(HttpMethod.POST, "/api/v1/menu/meals/adjust", memberA,
                    Map.of("date", friday.toString(), "mealType", "DINNER"));
            assertEquals(3, adj.path("addedItems").size());
            adj.path("addedItems").forEach(i -> assertEquals("AUTO", i.path("source").asText()));
            assertEquals(5, meal(menu(headA, nextMonday), friday, "DINNER").path("items").size());
        }

        @Test
        @DisplayName("J6/J7: topping up keeps family-added and liked dishes, and can be undone")
        void j6_j7_topUpKeepsAndUndo() throws Exception {
            generate(headA, nextMonday);
            LocalDate friday = nextMonday.plusDays(4);
            JsonNode before = meal(menu(headA, nextMonday), friday, "DINNER");
            String liked = before.path("items").get(0).path("itemId").asText();
            ok(HttpMethod.PUT, "/api/v1/menu/items/" + liked + "/like", memberA, null);
            addItem(memberA, friday, "DINNER", "家人加的菜");
            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", headA, Map.of(
                    "type", "GUESTS", "guestCount", 4, "startDate", friday.toString(), "endDate", friday.toString(),
                    "meals", List.of("DINNER")));

            JsonNode adj = ok(HttpMethod.POST, "/api/v1/menu/meals/adjust", headA,
                    Map.of("date", friday.toString(), "mealType", "DINNER"));
            JsonNode after = meal(menu(headA, nextMonday), friday, "DINNER");
            assertEquals(6, after.path("items").size(), "2 auto + 1 manual + 3 topped up");
            assertTrue(after.toString().contains(liked));
            assertTrue(after.toString().contains("家人加的菜"));

            ok(HttpMethod.DELETE, "/api/v1/menu/adjustments/" + adj.path("adjustmentId").asText(), headA, null);
            JsonNode undone = meal(menu(headA, nextMonday), friday, "DINNER");
            assertEquals(3, undone.path("items").size());
        }

        @Test
        @DisplayName("J5: adjusting a meal that already has enough dishes adds nothing")
        void j5_enoughAlready() throws Exception {
            generate(headA, nextMonday);
            JsonNode adj = ok(HttpMethod.POST, "/api/v1/menu/meals/adjust", headA,
                    Map.of("date", nextMonday.toString(), "mealType", "LUNCH"));
            assertEquals(0, adj.path("addedItems").size());
            assertTrue(adj.path("adjustmentId").isNull());
            assertEquals(0, llmCallsWithTag("[TASK:TOPUP]"));
        }

        @Test
        @DisplayName("J8: past meals cannot get one-off changes or be topped up, and are flagged isPast")
        void j8_pastMealsFrozen() throws Exception {
            // Pinned now = Wed 10:00 → Wed breakfast (cut-off 10:00) has passed, Wed lunch has not.
            LocalDate today = PINNED_NOW.toLocalDate();
            String memberAId = memberIdOf(headA, familyA, memberA);

            assertEquals("MEAL_PAST", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", headA, Map.of(
                    "type", "AWAY", "memberId", memberAId, "startDate", today.minusDays(1).toString(),
                    "endDate", today.minusDays(1).toString(), "meals", List.of("DINNER")))));
            assertEquals("MEAL_PAST", code(call(HttpMethod.POST, "/api/v1/menu/meals/adjust", headA,
                    Map.of("date", today.toString(), "mealType", "BREAKFAST"))));
            assertEquals("OK", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", headA, Map.of(
                    "type", "AWAY", "memberId", memberAId, "startDate", today.toString(),
                    "endDate", today.toString(), "meals", List.of("LUNCH")))));

            JsonNode m = menu(headA, null);
            assertTrue(meal(m, today, "BREAKFAST").path("isPast").asBoolean());
            assertFalse(meal(m, today, "LUNCH").path("isPast").asBoolean());
            assertEquals(1, meal(m, today, "LUNCH").path("headcount").asInt());
        }

        @Test
        @DisplayName("J4: before generation, the headcount used is schedule + one-off changes")
        void j4_generationUsesChanges() throws Exception {
            String memberAId = memberIdOf(headA, familyA, memberA);
            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", headA, Map.of(
                    "type", "GUESTS", "guestCount", 2, "startDate", nextMonday.toString(),
                    "endDate", nextMonday.toString(), "meals", List.of("DINNER")));
            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", memberA, Map.of(
                    "type", "AWAY", "memberId", memberAId, "startDate", nextMonday.plusDays(1).toString(),
                    "endDate", nextMonday.plusDays(1).toString(), "meals", List.of("DINNER"), "note", "出差"));
            generate(headA, nextMonday);

            JsonNode m = menu(headA, nextMonday);
            assertEquals(4, meal(m, nextMonday, "DINNER").path("items").size());
            assertEquals(2, meal(m, nextMonday.plusDays(1), "DINNER").path("items").size(), "1 person → min 2");
            assertEquals(1, meal(m, nextMonday.plusDays(1), "DINNER").path("headcount").asInt());
        }

        @Test
        @DisplayName("J3: a change can be deleted by whoever added it or the head, not by another member")
        void j3_deleteRights() throws Exception {
            Session memberA2 = login("13900000003");
            formFamily(headA, memberA2, "小芳", "13900000003");
            String changeId = ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", memberA, Map.of(
                    "type", "GUESTS", "guestCount", 1, "startDate", nextMonday.toString(),
                    "endDate", nextMonday.toString(), "meals", List.of("LUNCH"))).path("change").path("changeId").asText();

            assertNotEquals("OK", code(call(HttpMethod.DELETE,
                    "/api/v1/families/" + familyA + "/meal-changes/" + changeId, memberA2, null)));
            assertEquals("OK", code(call(HttpMethod.DELETE,
                    "/api/v1/families/" + familyA + "/meal-changes/" + changeId, headA, null)));
        }
    }

    // ------------------------------------------------------------------
    // D4, D9, D10: deleting and adding
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("D: adding and deleting under the new rules")
    class AddDelete {

        @Test
        @DisplayName("D4: any member can delete an auto-recommended dish, and it is gone for the whole family")
        void d4_autoDishDeletable() throws Exception {
            generate(headA, nextMonday);
            String autoId = firstAuto(menu(headA, nextMonday)).path("itemId").asText();

            assertEquals("OK", deleteItem(memberA, autoId));
            assertNull(findItem(menu(headA, nextMonday), autoId));
            assertNull(findItem(menu(memberA, nextMonday), autoId));
        }

        @Test
        @DisplayName("D10: a family-added dish carries who added it; AUTO dishes carry nobody")
        void d10_addedBy() throws Exception {
            generate(headA, nextMonday);
            addItem(memberA, nextMonday, "LUNCH", "饺子");

            JsonNode m = menu(headA, nextMonday);
            JsonNode manual = allItems(m).stream().filter(i -> "饺子".equals(i.path("dishName").asText())).findFirst().orElseThrow();
            assertEquals("小明", manual.path("addedBy").path("displayName").asText());
            assertEquals(memberIdOf(headA, familyA, memberA), manual.path("addedBy").path("memberId").asText());
            assertTrue(firstAuto(m).path("addedBy").isNull());
        }

        @Test
        @DisplayName("D9: adding a dish similar to one already this week warns but does not block")
        void d9_similarDishHint() throws Exception {
            addItem(headA, nextMonday, "DINNER", "腌笃鲜");
            JsonNode r = postItem(memberA, Map.of("date", nextMonday.plusDays(2).toString(), "mealType", "DINNER",
                    "dishName", "冬笋腌笃鲜"));

            assertEquals("OK", code(r));
            assertTrue(r.path("data").path("similarInWeek").toString().contains("腌笃鲜"));
            assertEquals(2, allItems(menu(headA, nextMonday)).size());
        }

        @Test
        @DisplayName("Flags: logged-in members get canDelete on every dish, canSwap only on AUTO dishes")
        void canDeleteAndCanSwapFlags() throws Exception {
            generate(headA, nextMonday);
            addItem(memberA, nextMonday, "LUNCH", "饺子");
            for (JsonNode i : allItems(menu(memberA, nextMonday))) {
                assertTrue(i.path("canDelete").asBoolean(), i.toString());
                assertEquals("AUTO".equals(i.path("source").asText()), i.path("canSwap").asBoolean(), i.toString());
            }
        }
    }

    // ------------------------------------------------------------------
    // E4: server-side likes
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("E4: likes")
    class Likes {

        @Test
        @DisplayName("E4: one like per person, shown with a count and names; liking twice changes nothing; it can be undone")
        void e4_likeCountAndUndo() throws Exception {
            generate(headA, nextMonday);
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();

            ok(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", memberA, null);
            JsonNode again = ok(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", memberA, null);
            assertEquals(1, again.path("likeCount").asInt());
            ok(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", headA, null);

            JsonNode asMember = findItem(menu(memberA, nextMonday), id);
            assertEquals(2, asMember.path("likeCount").asInt());
            assertTrue(asMember.path("likedByMe").asBoolean());
            assertTrue(asMember.path("likedBy").toString().contains("小明"));

            JsonNode undone = ok(HttpMethod.DELETE, "/api/v1/menu/items/" + id + "/like", memberA, null);
            assertEquals(1, undone.path("likeCount").asInt());
            assertFalse(undone.path("likedByMe").asBoolean());
            assertTrue(findItem(menu(headA, nextMonday), id).path("likedByMe").asBoolean(), "head's like stays");
        }

        @Test
        @DisplayName("E4: likes are stored on the server, so they survive a new login (another phone)")
        void e4_survivesNewSession() throws Exception {
            generate(headA, nextMonday);
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();
            ok(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", memberA, null);

            Session sameUserNewPhone = login(MEMBER_A_PHONE);
            assertTrue(findItem(menu(sameUserNewPhone, nextMonday), id).path("likedByMe").asBoolean());
        }

        @Test
        @DisplayName("E4: another family cannot like family A's dish")
        void e4_otherFamilyCannotLike() throws Exception {
            generate(headA, nextMonday);
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();

            assertNotEquals("OK", code(call(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", headB, null)));
            assertEquals(0, findItem(menu(headA, nextMonday), id).path("likeCount").asInt());
        }

        @Test
        @DisplayName("E2/E4: liked dishes feed the next generation")
        void e4_likesInfluenceGeneration() throws Exception {
            addItem(memberA, thisMonday, "DINNER", "外婆红烧肉");
            String id = allItems(menu(memberA, thisMonday)).stream()
                    .filter(i -> "外婆红烧肉".equals(i.path("dishName").asText())).findFirst().orElseThrow()
                    .path("itemId").asText();
            ok(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", headA, null);

            generate(headA, nextMonday);
            assertTrue(promptsWithTag("[TASK:WEEK]").stream().anyMatch(p -> p.contains("外婆红烧肉")));
        }
    }

    // ------------------------------------------------------------------
    // K2: swap one dish
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("K2: swap a dish")
    class Swap {

        @Test
        @DisplayName("K2: swapping an AUTO dish replaces it in place, resets likes, remembers the old name, and can be undone")
        void k2_swapAndUndo() throws Exception {
            generate(headA, nextMonday);
            JsonNode original = firstAuto(menu(headA, nextMonday));
            String id = original.path("itemId").asText();
            ok(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", headA, null);

            JsonNode swapped = ok(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", memberA, null);
            assertEquals(id, swapped.path("itemId").asText());
            assertEquals("换来的菜1", swapped.path("dishName").asText());
            assertEquals(original.path("dishName").asText(), swapped.path("previousDishName").asText());
            assertEquals(0, swapped.path("likeCount").asInt());

            JsonNode restored = ok(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap/undo", memberA, null);
            assertEquals(original.path("dishName").asText(), restored.path("dishName").asText());
        }

        @Test
        @DisplayName("K2: a family-added dish cannot be swapped, only deleted")
        void k2_manualNotSwappable() throws Exception {
            String id = addItemAndGetId(memberA, nextMonday, "LUNCH", "饺子");
            assertEquals("MENU_SWAP_NOT_ALLOWED", code(call(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", headA, null)));
            assertEquals("MENU_SWAP_NOT_ALLOWED", code(call(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", memberA, null)));
            assertEquals("OK", deleteItem(headA, id));
        }

        @Test
        @DisplayName("K2: more than 30 swaps a day per family are refused")
        void k2_dailyLimit() throws Exception {
            generate(headA, nextMonday);
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();
            for (int i = 0; i < 30; i++) {
                assertEquals("OK", code(call(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", headA, null)), "swap " + i);
            }
            assertEquals("RATE_LIMITED", code(call(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", memberA, null)));
        }
    }

    // ------------------------------------------------------------------
    // F4 + member diet + nutrition: what goes to the model
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("F4: preferences, allergies and nutrition in generation")
    class Preferences {

        @Test
        @DisplayName("F4: only the head edits 饮食偏好; the city is normalised and the next generation uses city and cuisines")
        void f4_menuPreferences() throws Exception {
            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.PUT, "/api/v1/families/" + familyA + "/menu-preferences",
                    memberA, Map.of("city", "广州", "cuisines", List.of("粤菜")))));
            JsonNode saved = ok(HttpMethod.PUT, "/api/v1/families/" + familyA + "/menu-preferences", headA,
                    Map.of("city", "杭州市", "cuisines", List.of("杭帮菜")));
            assertEquals("杭州", saved.path("city").asText());
            assertFalse(ok(HttpMethod.GET, "/api/v1/families/" + familyA + "/menu-preferences", memberA, null)
                    .path("canEdit").asBoolean());

            generate(headA, nextMonday);
            String prompt = promptsWithTag("[TASK:WEEK]").get(0);
            assertTrue(prompt.contains("杭州"));
            assertTrue(prompt.contains("杭帮菜"));
            assertEquals("杭州", menu(memberA, nextMonday).path("city").asText());
        }

        @Test
        @DisplayName("F4: saving allergies needs explicit consent the first time")
        void f4_dietConsent() throws Exception {
            assertEquals("DIET_CONSENT_REQUIRED", code(call(HttpMethod.PUT, "/api/v1/me/diet", memberA,
                    Map.of("avoid", List.of("香菜"), "allergies", List.of("花生")))));
            assertEquals("OK", code(call(HttpMethod.PUT, "/api/v1/me/diet", memberA,
                    Map.of("avoid", List.of("香菜"), "allergies", List.of("花生"), "consent", true))));
            assertEquals("INVALID_PARAM", code(call(HttpMethod.PUT, "/api/v1/me/diet", memberA,
                    Map.of("avoid", List.of("一二三四五六七八九十十一"), "allergies", List.of(), "consent", true))));
        }

        @Test
        @DisplayName("F4: members' avoid lists and allergies are sent to the model as hard rules, without names")
        void f4_dietInPromptWithoutIdentity() throws Exception {
            ok(HttpMethod.PUT, "/api/v1/me/diet", memberA,
                    Map.of("avoid", List.of("香菜"), "allergies", List.of("花生"), "consent", true));
            String grandma = addNoAppMember(headA, familyA, "奶奶", "SENIOR").path("memberId").asText();
            ok(HttpMethod.PUT, "/api/v1/families/" + familyA + "/members/" + grandma + "/diet", headA,
                    Map.of("avoid", List.of("羊肉"), "allergies", List.of(), "consent", true));

            generate(headA, nextMonday);
            String prompt = promptsWithTag("[TASK:WEEK]").get(0);
            for (String s : List.of("香菜", "花生", "羊肉")) {
                assertTrue(prompt.contains(s), s);
            }
            for (String s : List.of("小明", "奶奶", MEMBER_A_PHONE, memberA.userId())) {
                assertFalse(prompt.contains(s), "no identity in prompt: " + s);
            }
            assertFalse(promptsWithTag("[TASK:WEEK]").stream().anyMatch(p -> p.contains("花生") && p.contains(familyB)));
        }

        @Test
        @DisplayName("F4: the head can read but not change the diet of a member who has the app")
        void f4_headCannotEditAppMembersDiet() throws Exception {
            String memberAId = memberIdOf(headA, familyA, memberA);
            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.PUT,
                    "/api/v1/families/" + familyA + "/members/" + memberAId + "/diet", headA,
                    Map.of("avoid", List.of("香菜"), "allergies", List.of(), "consent", true))));
        }

        @Test
        @DisplayName("Nutrition: the prompt follows the 2022 guidelines (120–200 g fish/poultry/egg/lean meat per person per day), not the old 红肉≤3次/周")
        void nutritionGuideline() throws Exception {
            generate(headA, nextMonday);
            String prompt = promptsWithTag("[TASK:WEEK]").get(0);
            assertTrue(prompt.contains("120") && prompt.contains("200"), "120–200 g rule");
            assertFalse(prompt.contains("每周≤3次"), "old red-meat rule removed");
        }

        @Test
        @DisplayName("K1: generated dishes carry category, cook time and reason")
        void k1_dishDetails() throws Exception {
            generate(headA, nextMonday);
            JsonNode d = firstAuto(menu(headA, nextMonday));
            assertFalse(d.path("category").asText().isEmpty());
            assertEquals(20, d.path("cookMinutes").asInt());
            assertEquals("本地时令", d.path("reason").asText());
        }
    }
}
