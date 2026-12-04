package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

/**
 * Base for suites written against the family-assistant API contract
 * (docs/api/family-assistant-api.md, branch feature/family-assistant-backend).
 *
 * <p>Families are formed the new way: the head invites, the member confirms
 * ("WeChat confirm" = POST /api/v1/invites/{code}/accept). The LLM mock routes
 * on the prompt's first-line task tag ([TASK:WEEK] / [TASK:SWAP] / [TASK:TOPUP]).
 */
abstract class FamilyAssistantTestSupport extends MenuIntegrationTestSupport {

    /** Matches the contract's family id: "F" + 32 hex. */
    static final String FAMILY_ID_PATTERN = "F[0-9a-f]{32}";

    /** How many dishes the fake LLM offers per meal; more than any target so truncation is observable. */
    static final int DISHES_PER_MEAL = 8;

    final AtomicInteger swapCounter = new AtomicInteger();
    final AtomicInteger topupCounter = new AtomicInteger();

    String familyA;
    String familyB;

    @Override
    void formFamily(Session head, Session member, String memberName, String memberPhone) throws Exception {
        String familyId = currentFamilyId(head);
        String code = invite(head, familyId, Map.of("displayName", memberName, "phone", memberPhone)).path("code").asText();
        JsonNode accepted = call(HttpMethod.POST, "/api/v1/invites/" + code + "/accept", member, Map.of("setDefault", true));
        assertEquals("OK", accepted.path("code").asText(), "accept invite: " + accepted);
    }

    @BeforeEach
    void routeLlmByTask() throws Exception {
        familyA = currentFamilyId(headA);
        familyB = currentFamilyId(headB);
        doAnswer(inv -> {
            String prompt = inv.getArgument(0);
            if (prompt.startsWith("[TASK:SWAP]")) {
                return dishesJson("换来的菜" + swapCounter.incrementAndGet(), 1, "VEG");
            }
            if (prompt.startsWith("[TASK:TOPUP]")) {
                return dishesJson("补的菜" + topupCounter.incrementAndGet() + "-", 10, "MEAT");
            }
            return weekJson(weekOfPrompt(prompt));
        }).when(llmProvider).chat(anyString(), anyString());
    }

    // ------------------------------------------------------------ generic call

    /** Calls any endpoint and returns the response envelope ({code, message, data}). */
    JsonNode call(HttpMethod method, String path, Session s, Object body) throws Exception {
        return call(method, path, s, body, Map.of());
    }

    JsonNode call(HttpMethod method, String path, Session s, Object body, Map<String, String> headers) throws Exception {
        MockHttpServletRequestBuilder req = MockMvcRequestBuilders.request(method, path);
        if (s != null) {
            req = req.header("Authorization", bearer(s));
        }
        for (var h : headers.entrySet()) {
            req = req.header(h.getKey(), h.getValue());
        }
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        var resp = mockMvc.perform(req).andReturn().getResponse();
        String text = resp.getContentAsString();
        if (text.isBlank()) {
            return objectMapper.createObjectNode().put("code", "HTTP_" + resp.getStatus());
        }
        return objectMapper.readTree(text);
    }

    /** Calls an endpoint, asserts code OK and returns data. */
    JsonNode ok(HttpMethod method, String path, Session s, Object body) throws Exception {
        JsonNode r = call(method, path, s, body);
        assertEquals("OK", r.path("code").asText(), method + " " + path + " -> " + r);
        return r.path("data");
    }

    static String code(JsonNode envelope) {
        return envelope.path("code").asText();
    }

    // ---------------------------------------------------------------- family

    String currentFamilyId(Session s) throws Exception {
        return ok(HttpMethod.GET, "/api/v1/families/current", s, null).path("familyId").asText();
    }

    JsonNode family(Session s, String familyId) throws Exception {
        return ok(HttpMethod.GET, "/api/v1/families/" + familyId, s, null);
    }

    JsonNode families(Session s) throws Exception {
        return ok(HttpMethod.GET, "/api/v1/families", s, null);
    }

    JsonNode invite(Session head, String familyId, Map<String, ?> body) throws Exception {
        return ok(HttpMethod.POST, "/api/v1/families/" + familyId + "/invites", head, body);
    }

    /** Adds a family member who does not use the app. */
    JsonNode addNoAppMember(Session head, String familyId, String name, String ageBand) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("displayName", name);
        body.put("ageBand", ageBand);
        if ("CHILD".equals(ageBand)) {
            body.put("guardianConsent", true);
        }
        return ok(HttpMethod.POST, "/api/v1/families/" + familyId + "/members", head, body);
    }

    String memberIdOf(Session viewer, String familyId, Session who) throws Exception {
        for (JsonNode f : families(who)) {
            if (familyId.equals(f.path("familyId").asText())) {
                return f.path("myMemberId").asText();
            }
        }
        throw new AssertionError("not in family " + familyId);
    }

    // ------------------------------------------------------------------ menu

    JsonNode menu(Session s, LocalDate weekOf) throws Exception {
        String path = "/api/v1/menu/weekly" + (weekOf == null ? "" : "?weekOf=" + weekOf);
        return ok(HttpMethod.GET, path, s, null);
    }

    JsonNode generate(Session s, LocalDate weekOf) throws Exception {
        return call(HttpMethod.POST, "/api/v1/menu/weekly/generate", s, Map.of("weekOf", weekOf.toString()));
    }

    JsonNode meal(JsonNode menu, LocalDate date, String mealType) {
        for (JsonNode d : menu.path("days")) {
            if (date.toString().equals(d.path("date").asText())) {
                for (JsonNode m : d.path("meals")) {
                    if (mealType.equals(m.path("mealType").asText())) {
                        return m;
                    }
                }
            }
        }
        throw new AssertionError("no meal " + date + " " + mealType + " in " + menu);
    }

    static long countIn(JsonNode meal, String source) {
        long n = 0;
        for (JsonNode i : meal.path("items")) {
            if (source.equals(i.path("source").asText())) n++;
        }
        return n;
    }

    JsonNode findItem(JsonNode menu, String itemId) {
        return allItems(menu).stream().filter(i -> itemId.equals(i.path("itemId").asText())).findFirst()
                .orElse(null);
    }

    JsonNode firstAuto(JsonNode menu) {
        return allItems(menu).stream().filter(i -> "AUTO".equals(i.path("source").asText())).findFirst()
                .orElseThrow(() -> new AssertionError("no AUTO item"));
    }

    // ------------------------------------------------------------ fake LLM

    /** The prompt's week start, read from the first yyyy-MM-dd that is a Monday; falls back to next week. */
    LocalDate weekOfPrompt(String prompt) {
        var m = java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(prompt);
        while (m.find()) {
            try {
                LocalDate d = LocalDate.parse(m.group());
                if (d.getDayOfWeek() == java.time.DayOfWeek.MONDAY) return d;
            } catch (Exception ignored) {
            }
        }
        return nextMonday;
    }

    /** A 7-day week in the new per-meal format with DISHES_PER_MEAL dishes per meal. */
    String weekJson(LocalDate monday) throws Exception {
        String[] labels = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        String[] cats = {"MEAT", "VEG", "SOUP", "MEAT", "VEG", "STAPLE", "MEAT", "VEG"};
        List<Map<String, Object>> days = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", monday.plusDays(i).toString());
            day.put("dayLabel", labels[i]);
            for (String meal : List.of("breakfast", "lunch", "dinner")) {
                List<Map<String, Object>> dishes = new ArrayList<>();
                for (int k = 0; k < DISHES_PER_MEAL; k++) {
                    dishes.add(Map.of("name", "W" + i + meal + k, "category", cats[k],
                            "cookMinutes", 20, "reason", "本地时令"));
                }
                day.put(meal, dishes);
            }
            day.put("keyVegetables", List.of("冬笋"));
            days.add(day);
        }
        return objectMapper.writeValueAsString(Map.of(
                "weekOf", monday.toString(), "city", "上海", "seasonTip", "冬季多喝汤", "days", days));
    }

    String dishesJson(String prefix, int n, String category) throws Exception {
        List<Map<String, Object>> dishes = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            dishes.add(Map.of("name", n == 1 ? prefix : prefix + i, "category", category));
        }
        return objectMapper.writeValueAsString(Map.of("dishes", dishes));
    }

    List<String> promptsWithTag(String tag) {
        return capturedPrompts().stream().filter(p -> p.startsWith(tag)).toList();
    }

    long llmCallsWithTag(String tag) {
        try {
            return promptsWithTag(tag).size();
        } catch (org.mockito.exceptions.verification.WantedButNotInvoked none) {
            return 0;
        }
    }
}
