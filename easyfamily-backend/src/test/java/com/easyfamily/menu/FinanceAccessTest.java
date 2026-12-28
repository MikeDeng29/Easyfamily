package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who may see the family finances, for families formed by invite (family_membership). */
class FinanceAccessTest extends FamilyAssistantTestSupport {

    private static final String LONER_PHONE = "13900000099";

    private String role(Session s) throws Exception {
        return ok(HttpMethod.GET, "/api/v1/finance/my-role", s, null).path("role").asText();
    }

    private void grant(Session head, String phone) throws Exception {
        assertEquals("OK", code(call(HttpMethod.POST, "/api/v1/finance/permissions", head, Map.of("phone", phone))));
    }

    @Test
    @DisplayName("The head of a family formed by invite can record and read family finances")
    void headHasAccess() throws Exception {
        assertEquals("head", role(headA));
        asset(headA, 1000);
        assertEquals(1000, ok(HttpMethod.GET, "/api/v1/asset", headA, null).path("totalValue").asInt());
        ok(HttpMethod.GET, "/api/v1/finance/health-report", headA, null);
    }

    @Test
    @DisplayName("Someone living alone is the head of their own family")
    void singlePersonIsHead() throws Exception {
        Session loner = login(LONER_PHONE);
        assertEquals("head", role(loner));
        assertEquals("OK", code(call(HttpMethod.GET, "/api/v1/asset", loner, null)));
    }

    @Test
    @DisplayName("A member has their own finances; the head's are a separate read-only view that needs a grant")
    void memberNeedsGrant() throws Exception {
        asset(headA, 1000);
        asset(memberA, 5);
        assertEquals("none", role(memberA));
        assertEquals(5, total(memberA, ""));
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.GET, "/api/v1/asset?view=family", memberA, null)));
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.GET, "/api/v1/liability?view=family", memberA, null)));
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.GET, "/api/v1/finance/health-report?view=family", memberA, null)));

        grant(headA, MEMBER_A_PHONE);
        assertEquals("viewer", role(memberA));
        assertEquals(5, total(memberA, ""), "own data stays the default");
        assertEquals(1000, total(memberA, "?view=family"));
        assertEquals(1000, ok(HttpMethod.GET, "/api/v1/finance/health-report?view=family", memberA, null).path("netWorth").asInt());
        ok(HttpMethod.GET, "/api/v1/liability?view=family", memberA, null);
        assertEquals("none", role(memberB), "another family is unaffected");
    }

    @Test
    @DisplayName("A viewer can't change the head's data")
    void viewerIsReadOnly() throws Exception {
        asset(headA, 1000);
        grant(headA, MEMBER_A_PHONE);
        long id = ok(HttpMethod.GET, "/api/v1/asset?view=family", memberA, null).path("items").get(0).path("id").asLong();
        assertNotEquals("OK", code(call(HttpMethod.PUT, "/api/v1/asset/" + id, memberA, body(1))));
        assertNotEquals("OK", code(call(HttpMethod.DELETE, "/api/v1/asset/" + id, memberA, null)));
        assertEquals(1000, total(headA, ""));
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.GET, "/api/v1/finance/permissions", memberA, null)));
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.GET, "/api/v1/bill/family-stats", memberA, null)));
    }

    @Test
    @DisplayName("A grant nobody asked for never replaces a person's own finances")
    void grantDoesNotReplaceOwnData() throws Exception {
        Session loner = login(LONER_PHONE);
        asset(loner, 5);
        asset(headA, 1000);
        grant(headA, LONER_PHONE);
        assertEquals("head", role(loner));
        assertEquals(5, total(loner, ""));
        assertEquals(5, ok(HttpMethod.GET, "/api/v1/finance/health-report", loner, null).path("netWorth").asInt());
        assertCanEditOwn(loner);
        assertEquals(1000, total(loner, "?view=family"), "the granted data is there when asked for");

        grant(headA, HEAD_B_PHONE);
        assertEquals("head", role(headB));
    }

    @Test
    @DisplayName("Joining another family keeps a person's own finances readable and editable")
    void joiningKeepsOwnData() throws Exception {
        Session loner = login(LONER_PHONE);
        asset(loner, 5);
        assertEquals(5, total(loner, ""));
        formFamily(headA, loner, "小红", LONER_PHONE);
        assertEquals("none", role(loner));
        assertEquals(5, total(loner, ""));
        ok(HttpMethod.GET, "/api/v1/liability", loner, null);
        ok(HttpMethod.GET, "/api/v1/finance/health-report", loner, null);
        assertCanEditOwn(loner);
    }

    @Test
    @DisplayName("Requests a new user sends at the same moment create one family, not several")
    void oneFamilyForParallelFirstRequests() throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            for (int i = 0; i < 15; i++) {
                Session fresh = login("139100000" + (10 + i));
                var start = new java.util.concurrent.CountDownLatch(1);
                var calls = new java.util.ArrayList<java.util.concurrent.Future<String>>();
                for (int t = 0; t < 6; t++) {
                    String path = t % 2 == 0 ? "/api/v1/finance/my-role" : "/api/v1/families";
                    calls.add(pool.submit(() -> {
                        start.await();
                        return code(call(HttpMethod.GET, path, fresh, null));
                    }));
                }
                start.countDown();
                for (var c : calls) {
                    assertEquals("OK", c.get());
                }
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM family WHERE head_user_id = ?", Integer.class, fresh.userId()));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Legacy members who haven't opened the new version still count; a phone typed for a no-app member doesn't")
    void familyStatsResolveLegacyMembersByPhone() throws Exception {
        Session legacy = login(LONER_PHONE);
        bill(legacy, "20.00");
        bill(memberB, "7.00");
        jdbc.update("INSERT INTO family_membership(member_id, family_id, display_name, phone, role, status, legacy_auto_join)"
                + " VALUES ('FMlegacy', ?, '爷爷', ?, 'MEMBER', 'ACTIVE', 1)", familyA, LONER_PHONE);
        jdbc.update("INSERT INTO family_membership(member_id, family_id, display_name, phone, role, status, legacy_auto_join)"
                + " VALUES ('FMtyped', ?, '别人', ?, 'MEMBER', 'ACTIVE', 0)", familyA, MEMBER_B_PHONE);
        JsonNode stats = ok(HttpMethod.GET, "/api/v1/bill/family-stats?month=2026-12", headA, null);
        assertEquals(20, stats.path("totalExpense").asInt());
    }

    @Test
    @DisplayName("Family bill totals include members who joined by invite")
    void familyStatsIncludeJoinedMembers() throws Exception {
        bill(headA, "100.00");
        bill(memberA, "30.00");
        bill(memberB, "7.00");
        JsonNode stats = ok(HttpMethod.GET, "/api/v1/bill/family-stats?month=2026-12", headA, null);
        assertEquals(130, stats.path("totalExpense").asInt());
        assertTrue(stats.path("members").toString().contains("小明"));
    }

    private int total(Session s, String query) throws Exception {
        return ok(HttpMethod.GET, "/api/v1/asset" + query, s, null).path("totalValue").asInt();
    }

    private static Map<String, Object> body(int value) {
        return Map.of("name", "存款", "assetType", "savings", "value", value);
    }

    private void assertCanEditOwn(Session s) throws Exception {
        long id = ok(HttpMethod.GET, "/api/v1/asset", s, null).path("items").get(0).path("id").asLong();
        ok(HttpMethod.PUT, "/api/v1/asset/" + id, s, body(6));
        assertEquals(6, total(s, ""));
        ok(HttpMethod.PUT, "/api/v1/asset/" + id, s, body(5));
    }

    /** Written directly: H2 returns several generated keys, which the create endpoint can't read. */
    private void asset(Session s, int value) {
        jdbc.update("INSERT INTO family_asset(user_id, name, asset_type, asset_value) VALUES (?, '存款', 'savings', ?)", s.userId(), value);
    }

    private void bill(Session s, String amount) {
        jdbc.update("INSERT INTO bill(user_id, direction, category, amount, billed_at) VALUES (?, 'expense', '餐饮', ?, '2026-12-01')",
                s.userId(), new java.math.BigDecimal(amount));
    }
}
