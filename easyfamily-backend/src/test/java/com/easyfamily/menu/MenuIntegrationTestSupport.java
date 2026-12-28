package com.easyfamily.menu;

import com.easyfamily.ai.llm.LlmProvider;
import com.easyfamily.menu.service.MenuService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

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

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared setup for weekly menu integration tests: full Spring context on H2
 * (MySQL mode), a pinned Asia/Shanghai clock, a mocked LLM, and two families
 * (A and B, each a head plus one member) logged in through the real
 * captcha → SMS → login flow.
 *
 * <p>Scenario IDs in test names refer to the "家庭周菜单 · 关键业务场景" doc.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(MenuIntegrationTestSupport.PinnedClockConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestPropertySource(properties = {
        "spring.datasource.url=${TEST_DB_PREFIX:jdbc:h2:mem:}menu_${random.uuid}${TEST_DB_SUFFIX:;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE}",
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
abstract class MenuIntegrationTestSupport {

    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    /** Pinned "now": Wednesday 2026-12-02 10:00 in Shanghai. Current week = 2026-11-30..2026-12-06. */
    static final LocalDateTime PINNED_NOW = LocalDateTime.of(2026, 12, 2, 10, 0);

    static final String HEAD_A_PHONE = "13900000001";
    static final String MEMBER_A_PHONE = "13900000002";
    static final String HEAD_B_PHONE = "13900000011";
    static final String MEMBER_B_PHONE = "13900000012";

    @TestConfiguration
    static class PinnedClockConfig {
        @Bean(name = "pinnedMenuClock")
        @Primary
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

    record Session(String userId, String token) {
    }

    @Autowired
    MutableClock clock;
    @Autowired
    MockMvc mockMvc;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MenuService menuService;
    @Autowired
    ApplicationContext applicationContext;

    @MockBean
    LlmProvider llmProvider;

    LocalDate thisMonday;
    LocalDate nextMonday;

    Session headA;
    Session memberA;
    Session headB;
    Session memberB;

    @BeforeEach
    void setUpFamilies() throws Exception {
        clearTables();
        clock.setShanghai(PINNED_NOW);
        thisMonday = PINNED_NOW.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        nextMonday = thisMonday.plusWeeks(1);
        Mockito.reset(llmProvider);
        Mockito.doAnswer(inv -> llmMenuJson(nextMonday)).when(llmProvider).chat(anyString(), anyString());

        headA = login(HEAD_A_PHONE);
        memberA = login(MEMBER_A_PHONE);
        headB = login(HEAD_B_PHONE);
        memberB = login(MEMBER_B_PHONE);
        formFamily(headA, memberA, "小明", MEMBER_A_PHONE);
        formFamily(headB, memberB, "小红", MEMBER_B_PHONE);
    }

    /**
     * Puts {@code member} into {@code head}'s family. Default: the legacy way, the head
     * lists the member's phone. Suites for the family-entity model override this with
     * the invite + confirm flow.
     */
    void formFamily(Session head, Session member, String memberName, String memberPhone) throws Exception {
        addFamilyMember(head, memberName, memberPhone, "儿子");
    }

    // ------------------------------------------------------------- API calls

    JsonNode weekly(Session s, LocalDate weekOf) throws Exception {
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

    /** Posts a dish without asserting the outcome; returns the whole response envelope. */
    JsonNode postItem(Session s, Map<String, ?> body) throws Exception {
        String resp = mockMvc.perform(post("/api/v1/menu/items")
                        .header("Authorization", bearer(s))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(resp);
    }

    ResultActions addItem(Session s, LocalDate date, String mealType, String dish) throws Exception {
        return mockMvc.perform(post("/api/v1/menu/items")
                        .header("Authorization", bearer(s))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "date", date.toString(), "mealType", mealType, "dishName", dish))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    String addItemAndGetId(Session s, LocalDate date, String mealType, String dish) throws Exception {
        String body = addItem(s, date, mealType, dish).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("itemId").asText();
    }

    /** DELETE an item; returns the response envelope's code. */
    String deleteItem(Session s, String itemId) throws Exception {
        String body = mockMvc.perform(delete("/api/v1/menu/items/" + itemId).header("Authorization", bearer(s)))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("code").asText();
    }

    void like(Session s, String dishName) throws Exception {
        mockMvc.perform(post("/api/v1/menu/preference")
                        .header("Authorization", bearer(s))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("dishName", dishName))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    void addFamilyMember(Session head, String name, String phone, String relation) throws Exception {
        mockMvc.perform(post("/api/v1/family/members")
                        .header("Authorization", bearer(head))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", name, "phone", phone, "relation", relation))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"));
    }

    /** The app loads the profile right after login; that is what seeds the users row. */
    void openProfile(Session s) throws Exception {
        mockMvc.perform(get("/api/v1/user/profile").header("Authorization", bearer(s)))
                .andExpect(jsonPath("$.code").value("OK"));
    }

    void setCity(Session s, String city) throws Exception {
        openProfile(s);
        mockMvc.perform(patch("/api/v1/user/city")
                        .header("Authorization", bearer(s))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("city", city))))
                .andExpect(jsonPath("$.code").value("OK"));
    }

    Session login(String phone) throws Exception {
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

    void runSundayScheduler() {
        try {
            Object scheduler = AopTestUtils.getTargetObject(
                    applicationContext.getBean(Class.forName("com.easyfamily.menu.scheduler.MenuScheduler")));
            ReflectionTestUtils.invokeMethod(scheduler, "generateNextWeekMenusForAllFamilies");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every prompt sent to the LLM so far, in call order. */
    List<String> capturedPrompts() {
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llmProvider, atLeastOnce()).chat(prompt.capture(), anyString());
        return prompt.getAllValues();
    }

    // ------------------------------------------------------------ JSON views

    static List<JsonNode> allItems(JsonNode menu) {
        List<JsonNode> out = new ArrayList<>();
        menu.path("days").forEach(d -> d.path("items").forEach(out::add));
        return out;
    }

    static List<String> dishNames(JsonNode menu) {
        return allItems(menu).stream().map(i -> i.path("dishName").asText()).toList();
    }

    static List<JsonNode> itemsOf(JsonNode menu, LocalDate date, String mealType) {
        return allItems(menu).stream()
                .filter(i -> date.toString().equals(i.path("date").asText()))
                .filter(i -> mealType.equals(i.path("mealType").asText()))
                .toList();
    }

    static int countSource(JsonNode menu, String source) {
        return (int) allItems(menu).stream().filter(i -> source.equals(i.path("source").asText())).count();
    }

    static String bearer(Session s) {
        return "Bearer " + s.token();
    }

    /** A 7-day LLM reply in the shape MenuService parses. */
    String llmMenuJson(LocalDate monday) throws Exception {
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

    void clearTables() {
        for (String table : List.of(
                "family_menu_item", "family_weekly_menu", "dish_preferences",
                "token_blacklist", "auth_sms_codes", "auth_sms_send_logs", "auth_captcha_tokens",
                "auth_slide_captcha_challenges", "login_audit_logs", "feature_events", "report_event",
                "family_finance_permission", "family_members", "user_phones", "users")) {
            jdbc.update("DELETE FROM " + table);
        }
    }
}
