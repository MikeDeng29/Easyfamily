package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        asset(headA);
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
    @DisplayName("A member sees nothing until the head grants access, then reads the head's data but can't change it")
    void memberNeedsGrant() throws Exception {
        asset(headA);
        assertEquals("none", role(memberA));
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.GET, "/api/v1/asset", memberA, null)));

        grant(headA, MEMBER_A_PHONE);
        assertEquals("viewer", role(memberA));
        assertEquals(1000, ok(HttpMethod.GET, "/api/v1/asset", memberA, null).path("totalValue").asInt());
        assertEquals("FINANCE_ACCESS_DENIED", code(call(HttpMethod.POST, "/api/v1/asset", memberA,
                Map.of("name", "x", "assetType", "cash", "value", 1))));
        assertEquals("none", role(memberB), "another family is unaffected");
    }

    @Test
    @DisplayName("A person granted access without joining the family still reads the head's data")
    void grantedOutsider() throws Exception {
        grant(headA, LONER_PHONE);
        assertEquals("viewer", role(login(LONER_PHONE)));
    }

    @Test
    @DisplayName("A grant from another family doesn't take a real head's own finances away")
    void grantDoesNotDemoteHead() throws Exception {
        grant(headA, HEAD_B_PHONE);
        assertEquals("head", role(headB));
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

    /** Written directly: H2 returns several generated keys, which the create endpoint can't read. */
    private void asset(Session s) {
        jdbc.update("INSERT INTO family_asset(user_id, name, asset_type, asset_value) VALUES (?, '存款', 'savings', 1000)", s.userId());
    }

    private void bill(Session s, String amount) {
        jdbc.update("INSERT INTO bill(user_id, direction, category, amount, billed_at) VALUES (?, 'expense', '餐饮', ?, '2026-12-01')",
                s.userId(), new java.math.BigDecimal(amount));
    }
}
