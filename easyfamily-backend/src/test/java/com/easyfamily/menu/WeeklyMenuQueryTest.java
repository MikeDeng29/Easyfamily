package com.easyfamily.menu;

import com.easyfamily.ai.llm.LlmProvider;
import com.easyfamily.menu.service.MenuService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for the shared family weekly menu query:
 * GET /api/v1/menu/weekly?weekOf=YYYY-MM-DD.
 *
 * <p>Family model under test: the family id is the head's user_id. A user who owns
 * family_members rows is a head; a user whose login phone is some head's
 * family_members.member_phone belongs to that head's family; anyone else is a
 * family of one.
 *
 * <p>Runs on H2 (MySQL mode) through the full Spring context. The LLM is the only
 * mocked collaborator.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestPropertySource(properties = {
        "spring.datasource.url=${TEST_DB_PREFIX:jdbc:h2:mem:}easyfamily_menu${TEST_DB_SUFFIX:;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE}",
        "spring.datasource.username=${TEST_DB_USER:sa}",
        "spring.datasource.password=${TEST_DB_PASSWORD:}",
        "spring.datasource.driver-class-name=${TEST_DB_DRIVER:org.h2.Driver}",
        "spring.jpa.properties.hibernate.dialect=${TEST_DB_DIALECT:org.hibernate.dialect.H2Dialect}",
        "easyfamily.query.provider-key=simulated",
        "easyfamily.query.aliyun-market.base-url=https://example.aliyun-market.com",
        "easyfamily.query.aliyun-market.path=/phone/binding/query",
        "easyfamily.query.aliyun-market.app-code=test-appcode",
        "easyfamily.sms.provider=mock",
        "spring.mail.host=localhost",
        "spring.mail.port=25",
        "spring.mail.username=test",
        "spring.mail.password=test",
        "spring.mail.properties.mail.smtp.auth=false",
        "spring.mail.properties.mail.smtp.starttls.enable=false",
        "easyfamily.mail.enabled=false",
        "spring.main.allow-bean-definition-overriding=true"
})
class WeeklyMenuQueryTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    /** Pinned "now": Wednesday 2026-12-02 10:00 in Shanghai. Current week = 2026-11-30..2026-12-06. */
    private static final LocalDateTime PINNED_NOW = LocalDateTime.of(2026, 12, 2, 10, 0);

    /** Replaces the app's menuClock so "today" is deterministic and can be moved per test. */
    @org.springframework.boot.test.context.TestConfiguration
    static class PinnedClockConfig {
        @org.springframework.context.annotation.Bean(name = "menuClock")
        @org.springframework.context.annotation.Primary
        MutableClock menuClock() {
            return new MutableClock(PINNED_NOW.atZone(SHANGHAI).toInstant(), SHANGHAI);
        }
    }

    static final class MutableClock extends Clock {
        private volatile Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void setShanghai(LocalDateTime local) {
            this.instant = local.atZone(SHANGHAI).toInstant();
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId z) {
            return new MutableClock(instant, z);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    @Autowired
    private MutableClock clock;

    // Family A: head + one member
    private static final String HEAD_A_PHONE = "13900000001";
    private static final String MEMBER_A_PHONE = "13900000002";
    // Family B: head + one member
    private static final String HEAD_B_PHONE = "13900000011";
    private static final String MEMBER_B_PHONE = "13900000012";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MenuService menuService;

    @MockBean
    private LlmProvider llmProvider;

    /** Monday of the current week in Asia/Shanghai. */
    private LocalDate thisMonday;
    /** Monday of next week: never lazily generated on GET, so tests control its content. */
    private LocalDate nextMonday;

    private Session headA;
    private Session memberA;
    private Session headB;
    private Session memberB;

    private record Session(String userId, String token) {
    }

    @BeforeEach
    void setUp() throws Exception {
        clearTables();
        clock.setShanghai(PINNED_NOW);
        thisMonday = PINNED_NOW.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        nextMonday = thisMonday.plusWeeks(1);
        org.mockito.Mockito.reset(llmProvider);
        org.mockito.Mockito.doAnswer(inv -> llmMenuJson(nextMonday)).when(llmProvider).chat(anyString(), anyString());

        headA = login(HEAD_A_PHONE);
        memberA = login(MEMBER_A_PHONE);
        headB = login(HEAD_B_PHONE);
        memberB = login(MEMBER_B_PHONE);
        addFamilyMember(headA, "小明", MEMBER_A_PHONE, "儿子");
        addFamilyMember(headB, "小红", MEMBER_B_PHONE, "女儿");
    }

    // ------------------------------------------------------------------
    // 1. Every member of a family sees the same menu
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("Same menu for the whole family")
    class SharedWithinFamily {

        @Test
        @DisplayName("Given an auto menu and a manual dish, when head and member query the week, then both get identical menus with the head's familyId")
        void headAndMemberSeeIdenticalMenu() throws Exception {
            menuService.generateWeekForFamily(fam(headA), nextMonday);
            addItem(memberA, nextMonday.plusDays(2), "DINNER", "红烧肉").andExpect(jsonPath("$.code").value("OK"));

            JsonNode headView = weekly(headA, nextMonday);
            JsonNode memberView = weekly(memberA, nextMonday);

            assertEquals(fam(headA), headView.path("familyId").asText());
            assertEquals(headView, memberView, "head and member must receive the exact same menu");
        }

        @Test
        @DisplayName("Given a dish added by the head, when the member queries, then the member sees it attributed to the head")
        void dishAddedByHeadVisibleToMember() throws Exception {
            addItem(headA, nextMonday, "LUNCH", "番茄炒蛋");

            JsonNode item = singleManualItem(weekly(memberA, nextMonday));
            assertEquals("番茄炒蛋", item.path("dishName").asText());
            assertEquals(headA.userId(), item.path("createdBy").asText());
        }

        @Test
        @DisplayName("Given a dish added by a member, when the head queries, then the head sees it")
        void dishAddedByMemberVisibleToHead() throws Exception {
            addItem(memberA, nextMonday, "BREAKFAST", "豆浆油条");

            JsonNode item = singleManualItem(weekly(headA, nextMonday));
            assertEquals("豆浆油条", item.path("dishName").asText());
            assertEquals(memberA.userId(), item.path("createdBy").asText());
        }
    }

    // ------------------------------------------------------------------
    // 2. Other families never see the menu
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("Isolation between families")
    class IsolationBetweenFamilies {

        @Test
        @DisplayName("Given family A has a menu, when family B's head and member query the same week, then they see none of A's items")
        void otherFamilySeesNoneOfTheItems() throws Exception {
            menuService.generateWeekForFamily(fam(headA), nextMonday);
            addItem(memberA, nextMonday, "DINNER", "A家的私房菜");

            for (Session outsider : List.of(headB, memberB)) {
                JsonNode menu = weekly(outsider, nextMonday);
                assertEquals(fam(headB), menu.path("familyId").asText());
                assertTrue(allItems(menu).isEmpty(), "family B must not see family A's items");
                assertFalse(menu.path("generated").asBoolean());
                assertFalse(menu.toString().contains("A家的私房菜"));
            }
        }

        @Test
        @DisplayName("Given both families add dishes, when each queries, then each sees only its own")
        void eachFamilySeesOnlyItsOwnItems() throws Exception {
            addItem(headA, nextMonday, "LUNCH", "A-宫保鸡丁");
            addItem(headB, nextMonday, "LUNCH", "B-麻婆豆腐");

            assertEquals(List.of("A-宫保鸡丁"), dishNames(weekly(memberA, nextMonday)));
            assertEquals(List.of("B-麻婆豆腐"), dishNames(weekly(memberB, nextMonday)));
        }

        @Test
        @DisplayName("Given a user in no family, when querying, then they get a family of one and see nobody else's items")
        void loneUserIsAFamilyOfOne() throws Exception {
            addItem(headA, nextMonday, "DINNER", "A-清蒸鱼");
            Session loner = login("13900000099");

            JsonNode menu = weekly(loner, nextMonday);
            assertEquals(fam(loner), menu.path("familyId").asText());
            assertTrue(allItems(menu).isEmpty());
        }

        @Test
        @DisplayName("Given a member is removed from family A, when they query, then A's menu is no longer visible")
        void removedMemberLosesAccess() throws Exception {
            addItem(headA, nextMonday, "DINNER", "A-清蒸鱼");
            String memberId = jdbc.queryForObject(
                    "SELECT member_id FROM family_membership WHERE family_id = ? AND user_id = ?",
                    String.class, fam(headA), memberA.userId());
            mockMvc.perform(delete("/api/v1/family/members/" + memberId).header("Authorization", bearer(headA)))
                    .andExpect(jsonPath("$.code").value("OK"));

            JsonNode menu = weekly(memberA, nextMonday);
            assertNotEquals(fam(headA), menu.path("familyId").asText());
            assertTrue(allItems(menu).isEmpty());
        }

        @Test
        @DisplayName("Given family A's manual item, when family B tries to delete it, then BIZ_ERROR and A still sees it")
        void otherFamilyCannotDeleteItem() throws Exception {
            String itemId = addItemAndGetId(headA, nextMonday, "DINNER", "A-清蒸鱼");

            mockMvc.perform(delete("/api/v1/menu/items/" + itemId).header("Authorization", bearer(headB)))
                    .andExpect(jsonPath("$.code").value("BIZ_ERROR"));

            assertEquals(List.of("A-清蒸鱼"), dishNames(weekly(headA, nextMonday)));
        }

        @Test
        @DisplayName("Given no token, when querying the weekly menu, then 401 UNAUTHORIZED")
        void unauthenticatedQueryRejected() throws Exception {
            mockMvc.perform(get("/api/v1/menu/weekly"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
    }

    // ------------------------------------------------------------------
    // 3. Auto-generated and manually added items both appear
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("Auto-generated and manual items")
    class AutoAndManualItems {

        @Test
        @DisplayName("Given an auto menu and a manual dish on the same meal, when querying, then both appear with the right source and createdBy")
        void autoAndManualItemsBothAppear() throws Exception {
            menuService.generateWeekForFamily(fam(headA), nextMonday);
            LocalDate wednesday = nextMonday.plusDays(2);
            addItem(memberA, wednesday, "DINNER", "红烧肉");

            JsonNode menu = weekly(headA, nextMonday);
            assertTrue(menu.path("generated").asBoolean());

            List<JsonNode> items = allItems(menu);
            List<JsonNode> auto = items.stream().filter(i -> "AUTO".equals(i.path("source").asText())).toList();
            List<JsonNode> manual = items.stream().filter(i -> "MANUAL".equals(i.path("source").asText())).toList();
            assertFalse(auto.isEmpty(), "auto-generated items must be present");
            assertEquals(1, manual.size());
            auto.forEach(i -> assertTrue(i.path("createdBy").isNull() || i.path("createdBy").isMissingNode(),
                    "AUTO items have no creator"));
            assertEquals(memberA.userId(), manual.get(0).path("createdBy").asText());

            JsonNode wedDinner = dinnerItems(dayFor(menu, wednesday));
            assertTrue(sources(wedDinner).containsAll(List.of("AUTO", "MANUAL")),
                    "Wednesday dinner holds both the generated and the manual dish");
            assertTrue(dayFor(menu, wednesday).path("dinner").asText().contains("红烧肉"),
                    "back-compat dinner string includes the manual dish");
        }

        @Test
        @DisplayName("Given manual dishes only, when querying, then generated=false and manual items still appear")
        void manualOnlyWeek() throws Exception {
            addItem(headA, nextMonday, "BREAKFAST", "小米粥");

            JsonNode menu = weekly(memberA, nextMonday);
            assertFalse(menu.path("generated").asBoolean());
            assertEquals(List.of("小米粥"), dishNames(menu));
            assertEquals("MANUAL", allItems(menu).get(0).path("source").asText());
        }

        @Test
        @DisplayName("Given an existing manual dish, when the Sunday job generates the week twice, then AUTO items are not duplicated and the manual dish survives")
        void generationIsIdempotentAndKeepsManualItems() throws Exception {
            addItem(memberA, nextMonday, "LUNCH", "饺子");
            menuService.generateWeekForFamily(fam(headA), nextMonday);
            int autoCountAfterFirst = countSource(weekly(headA, nextMonday), "AUTO");

            menuService.generateWeekForFamily(fam(headA), nextMonday);
            JsonNode menu = weekly(headA, nextMonday);

            assertTrue(autoCountAfterFirst > 0);
            assertEquals(autoCountAfterFirst, countSource(menu, "AUTO"));
            assertEquals(1, countSource(menu, "MANUAL"));
            verify(llmProvider, times(1)).chat(anyString(), anyString());
        }

        @Test
        @DisplayName("Given a deleted manual dish, when querying, then it is gone for every member")
        void deletedManualItemDisappears() throws Exception {
            String itemId = addItemAndGetId(memberA, nextMonday, "LUNCH", "饺子");

            mockMvc.perform(delete("/api/v1/menu/items/" + itemId).header("Authorization", bearer(headA)))
                    .andExpect(jsonPath("$.code").value("OK"));

            assertTrue(allItems(weekly(headA, nextMonday)).isEmpty());
            assertTrue(allItems(weekly(memberA, nextMonday)).isEmpty());
        }

        @Test
        @DisplayName("Given an auto-generated dish, when a member deletes it, then it is removed (decided 2026-12-04: auto dishes are deletable)")
        void autoItemCanBeDeleted() throws Exception {
            menuService.generateWeekForFamily(fam(headA), nextMonday);
            JsonNode autoItem = allItems(weekly(headA, nextMonday)).stream()
                    .filter(i -> "AUTO".equals(i.path("source").asText())).findFirst().orElseThrow();
            int autoBefore = countSource(weekly(headA, nextMonday), "AUTO");

            mockMvc.perform(delete("/api/v1/menu/items/" + autoItem.path("itemId").asText())
                            .header("Authorization", bearer(memberA)))
                    .andExpect(jsonPath("$.code").value("OK"));

            for (Session s : List.of(headA, memberA)) {
                JsonNode menu = weekly(s, nextMonday);
                assertEquals(autoBefore - 1, countSource(menu, "AUTO"));
                assertFalse(menu.toString().contains(autoItem.path("itemId").asText()));
            }
        }

        @Test
        @DisplayName("Given users who have opened their profile, when the Sunday scheduler runs, then every family has its own generated menu")
        void schedulerGeneratesForEveryFamily() throws Exception {
            for (Session s : List.of(headA, memberA, headB, memberB)) {
                openProfile(s);
            }
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    scheduler(), "generateNextWeekMenusForAllFamilies");

            JsonNode a = weekly(memberA, nextMonday);
            JsonNode b = weekly(memberB, nextMonday);
            assertTrue(a.path("generated").asBoolean());
            assertTrue(b.path("generated").asBoolean());
            assertEquals(fam(headA), a.path("familyId").asText());
            assertEquals(fam(headB), b.path("familyId").asText());
            verify(llmProvider, times(2)).chat(anyString(), anyString());
        }

        @Test
        @DisplayName("Given a head who only logged in and added members (no users row yet), when the Sunday scheduler runs, then their family still gets a menu")
        void schedulerCoversFamilyWhoseHeadNeverOpenedProfile() throws Exception {
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    scheduler(), "generateNextWeekMenusForAllFamilies");

            JsonNode a = weekly(memberA, nextMonday);
            JsonNode b = weekly(memberB, nextMonday);
            assertTrue(a.path("generated").asBoolean());
            assertTrue(b.path("generated").asBoolean());
            assertEquals(fam(headA), a.path("familyId").asText());
            assertEquals(fam(headB), b.path("familyId").asText());
        }
    }

    // ------------------------------------------------------------------
    // 4. Week boundaries
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("Week boundaries")
    class WeekBoundaries {

        @Test
        @DisplayName("Given any day of a week as weekOf, when querying, then the response is normalised to that week's Monday")
        void anyDayNormalisesToMonday() throws Exception {
            for (int offset = 0; offset < 7; offset++) {
                JsonNode menu = weekly(headA, nextMonday.plusDays(offset));
                assertEquals(nextMonday.toString(), menu.path("weekOf").asText(), "offset " + offset);
            }
        }

        @Test
        @DisplayName("When querying a week, then days are exactly 7, Monday to Sunday, in order")
        void sevenDaysMondayToSunday() throws Exception {
            JsonNode days = weekly(headA, nextMonday).path("days");
            assertEquals(7, days.size());
            for (int i = 0; i < 7; i++) {
                assertEquals(nextMonday.plusDays(i).toString(), days.get(i).path("date").asText());
            }
        }

        @Test
        @DisplayName("Given dishes on Sunday and the following Monday, when querying each week, then each dish appears only in its own week")
        void sundayAndNextMondayLandInDifferentWeeks() throws Exception {
            LocalDate sunday = nextMonday.plusDays(6);
            LocalDate followingMonday = nextMonday.plusWeeks(1);
            addItem(headA, sunday, "DINNER", "周日晚餐");
            addItem(headA, followingMonday, "BREAKFAST", "下周一早餐");

            JsonNode week = weekly(memberA, nextMonday);
            JsonNode following = weekly(memberA, followingMonday);

            assertEquals(List.of("周日晚餐"), dishNames(week));
            assertEquals(sunday.toString(), allItems(week).get(0).path("date").asText());
            assertEquals(List.of("下周一早餐"), dishNames(following));
        }

        @Test
        @DisplayName("Given a dish on the previous Sunday, when querying the week, then it is not included")
        void previousSundayExcluded() throws Exception {
            addItem(headA, nextMonday.minusDays(1), "DINNER", "上周日");
            addItem(headA, nextMonday, "BREAKFAST", "本周一");

            assertEquals(List.of("本周一"), dishNames(weekly(headA, nextMonday)));
        }

        @Test
        @DisplayName("Given no weekOf, when querying, then the current week in Asia/Shanghai is returned")
        void defaultsToCurrentShanghaiWeek() throws Exception {
            JsonNode menu = weekly(headA, null);
            assertEquals(thisMonday.toString(), menu.path("weekOf").asText());
        }

        @Test
        @DisplayName("Given it is Sunday 23:30 in Shanghai (15:30 UTC), when querying without weekOf, then the week that is ending is returned")
        void sundayLateNightShanghaiIsStillThisWeek() throws Exception {
            clock.setShanghai(LocalDateTime.of(2026, 12, 6, 23, 30));
            assertEquals("2026-11-30", weekly(headA, null).path("weekOf").asText());
        }

        @Test
        @DisplayName("Given it is Monday 00:30 in Shanghai (Sunday 16:30 UTC), when querying without weekOf, then the new week is returned")
        void mondayEarlyShanghaiIsNewWeekEvenThoughUtcIsSunday() throws Exception {
            clock.setShanghai(LocalDateTime.of(2026, 12, 7, 0, 30));
            assertEquals("2026-12-07", weekly(headA, null).path("weekOf").asText());
        }

        @Test
        @DisplayName("Given a malformed weekOf, when querying, then INVALID_PARAM")
        void malformedWeekOfRejected() throws Exception {
            for (String bad : List.of("2026-13-01", "not-a-date", "2026/12/07")) {
                mockMvc.perform(get("/api/v1/menu/weekly").param("weekOf", bad).header("Authorization", bearer(headA)))
                        .andExpect(jsonPath("$.code").value("INVALID_PARAM"));
            }
        }
    }

    // ------------------------------------------------------------------
    // 5. Empty week
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("Empty week")
    class EmptyWeek {

        @Test
        @DisplayName("Given nothing for a non-current week, when querying, then 7 empty days, generated=false, and the LLM is not called")
        void emptyNonCurrentWeek() throws Exception {
            JsonNode menu = weekly(memberA, nextMonday);

            assertEquals(fam(headA), menu.path("familyId").asText());
            assertFalse(menu.path("generated").asBoolean());
            assertEquals(7, menu.path("days").size());
            for (JsonNode day : menu.path("days")) {
                assertEquals(0, day.path("items").size());
            }
            verify(llmProvider, never()).chat(anyString(), anyString());
        }

        @Test
        @DisplayName("Given a past week with nothing in it, when querying, then it stays empty and nothing is generated")
        void emptyPastWeekNeverGenerates() throws Exception {
            JsonNode menu = weekly(headA, thisMonday.minusWeeks(4));
            assertFalse(menu.path("generated").asBoolean());
            assertTrue(allItems(menu).isEmpty());
            verify(llmProvider, never()).chat(anyString(), anyString());
        }

        @Test
        @DisplayName("Given the current week has no menu, when two members query, then it is generated once and shared")
        void currentWeekGeneratedLazilyOnce() throws Exception {
            org.mockito.Mockito.doAnswer(inv -> llmMenuJson(thisMonday)).when(llmProvider).chat(anyString(), anyString());

            JsonNode first = weekly(headA, null);
            JsonNode second = weekly(memberA, null);

            assertTrue(first.path("generated").asBoolean());
            assertEquals(first, second);
            verify(llmProvider, times(1)).chat(anyString(), anyString());
        }

        @Test
        @DisplayName("Given the LLM is down and the current week has a manual dish, when querying, then manual items are returned with generated=false")
        void currentWeekLlmFailureStillReturnsManualItems() throws Exception {
            org.mockito.Mockito.doThrow(new RuntimeException("LLM down")).when(llmProvider).chat(anyString(), anyString());
            addItem(memberA, thisMonday, "LUNCH", "面条");

            JsonNode menu = weekly(headA, null);
            assertFalse(menu.path("generated").asBoolean());
            assertEquals(List.of("面条"), dishNames(menu));
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private Object scheduler() {
        try {
            return org.springframework.test.util.AopTestUtils.getTargetObject(
                    applicationContext.getBean(Class.forName("com.easyfamily.menu.scheduler.MenuScheduler")));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    private JsonNode weekly(Session s, LocalDate weekOf) throws Exception {
        var req = get("/api/v1/menu/weekly").header("Authorization", bearer(s));
        if (weekOf != null) {
            req = req.param("weekOf", weekOf.toString());
        }
        String body = mockMvc.perform(req)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data");
    }

    private org.springframework.test.web.servlet.ResultActions addItem(Session s, LocalDate date, String mealType, String dish)
            throws Exception {
        return mockMvc.perform(post("/api/v1/menu/items")
                        .header("Authorization", bearer(s))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "date", date.toString(), "mealType", mealType, "dishName", dish))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    private String addItemAndGetId(Session s, LocalDate date, String mealType, String dish) throws Exception {
        String body = addItem(s, date, mealType, dish).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("itemId").asText();
    }

    private static List<JsonNode> allItems(JsonNode menu) {
        List<JsonNode> out = new ArrayList<>();
        menu.path("days").forEach(d -> d.path("items").forEach(out::add));
        return out;
    }

    private static List<String> dishNames(JsonNode menu) {
        return allItems(menu).stream().map(i -> i.path("dishName").asText()).toList();
    }

    private static JsonNode singleManualItem(JsonNode menu) {
        List<JsonNode> manual = allItems(menu).stream()
                .filter(i -> "MANUAL".equals(i.path("source").asText())).toList();
        assertEquals(1, manual.size());
        return manual.get(0);
    }

    private static int countSource(JsonNode menu, String source) {
        return (int) allItems(menu).stream().filter(i -> source.equals(i.path("source").asText())).count();
    }

    private static JsonNode dayFor(JsonNode menu, LocalDate date) {
        for (JsonNode d : menu.path("days")) {
            if (date.toString().equals(d.path("date").asText())) {
                return d;
            }
        }
        throw new AssertionError("no day " + date);
    }

    private static JsonNode dinnerItems(JsonNode day) {
        var arr = new com.fasterxml.jackson.databind.node.ArrayNode(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance);
        day.path("items").forEach(i -> {
            if ("DINNER".equals(i.path("mealType").asText())) {
                arr.add(i);
            }
        });
        return arr;
    }

    private static List<String> sources(JsonNode items) {
        List<String> out = new ArrayList<>();
        items.forEach(i -> out.add(i.path("source").asText()));
        return out;
    }

    private static String bearer(Session s) {
        return "Bearer " + s.token();
    }

    /** A 7-day LLM reply in the WeeklyMenuResponse JSON shape MenuService parses. */
    private String llmMenuJson(LocalDate monday) throws Exception {
        String[] labels = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        List<Map<String, Object>> days = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            days.add(Map.of(
                    "date", monday.plusDays(i).toString(),
                    "dayLabel", labels[i],
                    "breakfast", "AUTO早餐" + i,
                    "lunch", "AUTO午餐" + i,
                    "dinner", "AUTO晚餐" + i,
                    "keyVegetables", List.of("菠菜", "胡萝卜")));
        }
        return objectMapper.writeValueAsString(Map.of(
                "weekOf", monday.toString(), "city", "上海", "days", days, "seasonTip", "冬季多喝汤"));
    }

    /** Head invites the member; the member confirms (the WeChat "确认加入" step) and makes it their default family. */
    private void addFamilyMember(Session head, String name, String phone, String relation) throws Exception {
        String invite = mockMvc.perform(post("/api/v1/families/current/invites")
                        .header("Authorization", bearer(head))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("displayName", name, "phone", phone))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn().getResponse().getContentAsString();
        String code = objectMapper.readTree(invite).path("data").path("code").asText();
        Session member = phone.equals(MEMBER_A_PHONE) ? memberA : memberB;
        mockMvc.perform(post("/api/v1/invites/" + code + "/accept")
                        .header("Authorization", bearer(member))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"setDefault\":true}"))
                .andExpect(jsonPath("$.code").value("OK"));
    }

    /** The caller's default family id. */
    private String fam(Session s) throws Exception {
        String body = mockMvc.perform(get("/api/v1/families/current").header("Authorization", bearer(s)))
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("familyId").asText();
    }

    /** The app loads the profile right after login; that is what seeds the users row. */
    private void openProfile(Session s) throws Exception {
        mockMvc.perform(get("/api/v1/user/profile").header("Authorization", bearer(s)))
                .andExpect(jsonPath("$.code").value("OK"));
    }

    private Session login(String phone) throws Exception {
        String captcha = mockMvc.perform(post("/api/v1/auth/captcha/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("captchaProvider", "mock", "ticket", "t-" + phone))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String captchaToken = objectMapper.readTree(captcha).path("data").path("captchaToken").asText();

        mockMvc.perform(post("/api/v1/auth/sms/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("phone", phone, "captchaToken", captchaToken))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));

        String smsCode = jdbc.queryForObject(
                "SELECT sms_code FROM auth_sms_codes WHERE phone = ?", String.class, phone);

        String login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("phone", phone, "smsCode", smsCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andReturn().getResponse().getContentAsString();
        JsonNode data = objectMapper.readTree(login).path("data");
        return new Session(data.path("userId").asText(), data.path("accessToken").asText());
    }

    private void clearTables() {
        for (String table : List.of(
                "family_menu_item", "family_weekly_menu", "menu_item_like", "menu_generation_attempt", "menu_adjustment",
                "meal_change", "family_invite", "family_device", "family_membership", "user_family_setting", "family",
                "token_blacklist", "auth_sms_codes", "auth_sms_send_logs", "auth_captcha_tokens",
                "auth_slide_captcha_challenges", "login_audit_logs", "feature_events", "report_event",
                "family_finance_permission", "family_members", "user_phones", "users")) {
            jdbc.update("DELETE FROM " + table);
        }
    }
}
