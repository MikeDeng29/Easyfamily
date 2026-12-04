package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guest (not logged in) city menu, G1–G4, and the family iPad, I1/I3/I5 + F5.
 * I2 and I4 (landscape grid, 30 s idle reset) are client-only and not covered here.
 */
class GuestAndDeviceTest extends FamilyAssistantTestSupport {

    // ------------------------------------------------------------------
    // G: guests
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("G: guest city menu")
    class Guest {

        private JsonNode publicMenu(String city, java.time.LocalDate weekOf) throws Exception {
            return call(HttpMethod.GET, "/api/v1/public/menu/weekly?city=" + URLEncoder.encode(city, StandardCharsets.UTF_8)
                    + (weekOf == null ? "" : "&weekOf=" + weekOf), null, null);
        }

        @Test
        @DisplayName("G1/G3: without logging in, a guest gets this week's menu for a listed city, read-only")
        void g1_g3_guestSeesCityMenu() throws Exception {
            JsonNode cities = ok(HttpMethod.GET, "/api/v1/public/menu/cities", null, null);
            assertTrue(cities.toString().contains("上海"));

            JsonNode m = publicMenu("上海", null);
            assertEquals("OK", code(m));
            JsonNode data = m.path("data");
            assertTrue(data.path("familyId").isNull());
            assertEquals("上海", data.path("city").asText());
            assertEquals(7, data.path("days").size());
            assertFalse(allItems(data).isEmpty());
            for (JsonNode i : allItems(data)) {
                assertFalse(i.path("canSwap").asBoolean());
                assertFalse(i.path("canDelete").asBoolean());
                assertEquals(0, i.path("likeCount").asInt());
            }
            assertEquals(3, meal(data, thisMonday, "LUNCH").path("headcount").asInt(), "a family of three");
        }

        @Test
        @DisplayName("G2: guests in the same city share one cached menu per week")
        void g2_cachedPerCityAndWeek() throws Exception {
            JsonNode first = publicMenu("上海", null).path("data");
            JsonNode second = publicMenu("上海", null).path("data");
            assertEquals(first, second);
            assertEquals(1, llmCallsWithTag("[TASK:WEEK]"));

            publicMenu("北京", null);
            assertEquals(2, llmCallsWithTag("[TASK:WEEK]"), "another city is a separate menu");
        }

        @Test
        @DisplayName("G2: next week is not available to guests before Sunday 15:00 and is not generated on request")
        void g2_nextWeekPending() throws Exception {
            JsonNode data = publicMenu("上海", nextMonday).path("data");
            assertEquals("NOT_GENERATED", data.path("status").asText());
            assertEquals(0, llmCallsWithTag("[TASK:WEEK]"));
        }

        @Test
        @DisplayName("G1: a city outside the list is refused")
        void g1_unlistedCity() throws Exception {
            assertEquals("MENU_CITY_NOT_SUPPORTED", code(publicMenu("火星", null)));
        }

        @Test
        @DisplayName("G4/A8: liking, adding, swapping and the family menu all require login")
        void g4_actionsNeedLogin() throws Exception {
            generate(headA, nextMonday);
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();

            assertEquals("UNAUTHORIZED", code(call(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", null, null)));
            assertEquals("UNAUTHORIZED", code(call(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", null, null)));
            assertEquals("UNAUTHORIZED", code(call(HttpMethod.POST, "/api/v1/menu/items", null,
                    Map.of("date", nextMonday.toString(), "mealType", "LUNCH", "dishName", "面"))));
            assertEquals("UNAUTHORIZED", code(call(HttpMethod.GET, "/api/v1/menu/weekly", null, null)));
        }

        @Test
        @DisplayName("G2: more than 30 guest requests a minute from one IP are rate limited")
        void g2_rateLimited() throws Exception {
            String last = "";
            for (int i = 0; i < 31; i++) {
                last = code(publicMenu("上海", null));
            }
            assertEquals("RATE_LIMITED", last);
        }
    }

    // ------------------------------------------------------------------
    // I: family iPad
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("I: family iPad")
    class Device {

        /** Pairs a device with family A through the full QR flow and returns its session. */
        private Session pairDevice() throws Exception {
            JsonNode pairing = ok(HttpMethod.POST, "/api/v1/public/devices/pairing", null, Map.of("deviceName", "厨房 iPad"));
            String code = pairing.path("pairingCode").asText();
            String poll = "/api/v1/public/devices/pairing/" + code + "?pollSecret=" + pairing.path("pollSecret").asText();
            assertEquals("WAITING", ok(HttpMethod.GET, poll, null, null).path("status").asText());

            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/devices", headA, Map.of("pairingCode", code));

            JsonNode bound = ok(HttpMethod.GET, poll, null, null);
            assertEquals("BOUND", bound.path("status").asText());
            assertEquals(familyA, bound.path("familyId").asText());
            String token = bound.path("deviceToken").asText();
            assertFalse(token.isEmpty());
            assertTrue(ok(HttpMethod.GET, poll, null, null).path("deviceToken").asText("").isEmpty(), "token returned once");
            return new Session(null, token);
        }

        private Map<String, String> as(String memberId) {
            return Map.of("X-Acting-Member", memberId);
        }

        @Test
        @DisplayName("I1: the head binds an iPad by QR code; it sees the family menu without a personal login")
        void i1_pairAndBrowse() throws Exception {
            addItem(memberA, nextMonday, "LUNCH", "饺子");
            Session ipad = pairDevice();

            JsonNode onIpad = menu(ipad, nextMonday);
            assertEquals(familyA, onIpad.path("familyId").asText());
            assertEquals(dishNames(menu(headA, nextMonday)), dishNames(onIpad));
            allItems(onIpad).forEach(i -> assertFalse(i.path("canDelete").asBoolean()));

            JsonNode me = ok(HttpMethod.GET, "/api/v1/device/me", ipad, null);
            assertEquals(2, me.path("members").size());
            assertFalse(me.toString().contains(MEMBER_A_PHONE), "no phone numbers on the iPad");
        }

        @Test
        @DisplayName("I1: only the head can bind, and an expired pairing code is refused")
        void i1_bindRules() throws Exception {
            String code = ok(HttpMethod.POST, "/api/v1/public/devices/pairing", null, Map.of("deviceName", "iPad"))
                    .path("pairingCode").asText();
            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/devices", memberA,
                    Map.of("pairingCode", code))));

            clock.setShanghai(PINNED_NOW.plusMinutes(6));
            assertEquals("DEVICE_PAIRING_INVALID", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/devices", headA,
                    Map.of("pairingCode", code))));
        }

        @Test
        @DisplayName("I1: the iPad keeps working after the head changes, and stops at once when unbound")
        void i1_survivesHeadChangeUntilUnbound() throws Exception {
            Session ipad = pairDevice();
            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/transfer-head", headA,
                    Map.of("memberId", memberIdOf(headA, familyA, memberA)));
            assertEquals(familyA, menu(ipad, nextMonday).path("familyId").asText());

            String deviceId = ok(HttpMethod.GET, "/api/v1/families/" + familyA + "/devices", memberA, null)
                    .get(0).path("deviceId").asText();
            ok(HttpMethod.DELETE, "/api/v1/families/" + familyA + "/devices/" + deviceId, memberA, null);

            assertEquals("UNAUTHORIZED", code(call(HttpMethod.GET, "/api/v1/menu/weekly", ipad, null)));
        }

        @Test
        @DisplayName("I3: liking or adding on the iPad needs 我是谁, and is recorded for that member")
        void i3_actingMember() throws Exception {
            generate(headA, nextMonday);
            Session ipad = pairDevice();
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();
            String memberAId = memberIdOf(headA, familyA, memberA);
            String outsider = memberIdOf(headB, familyB, headB);

            assertEquals("DEVICE_MEMBER_REQUIRED", code(call(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", ipad, null)));
            assertEquals("DEVICE_MEMBER_REQUIRED", code(call(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", ipad, null,
                    as(outsider))));

            JsonNode liked = call(HttpMethod.PUT, "/api/v1/menu/items/" + id + "/like", ipad, null, as(memberAId));
            assertEquals("OK", code(liked));
            assertTrue(liked.path("data").path("likedBy").toString().contains(memberAId));
            assertTrue(findItem(menu(memberA, nextMonday), id).path("likedByMe").asBoolean(), "counted as 小明's own like");

            JsonNode added = call(HttpMethod.POST, "/api/v1/menu/items", ipad, Map.of(
                    "date", nextMonday.toString(), "mealType", "DINNER", "dishName", "iPad加的菜"), as(memberAId));
            assertEquals("OK", code(added));
            assertEquals("小明", added.path("data").path("addedBy").path("displayName").asText());
            assertTrue(added.path("data").path("createdBy").isNull());
        }

        @Test
        @DisplayName("I3: browsing needs no 我是谁; deleting, swapping, generating and family pages are not allowed on the iPad")
        void i3_deviceLimits() throws Exception {
            generate(headA, nextMonday);
            Session ipad = pairDevice();
            String id = firstAuto(menu(headA, nextMonday)).path("itemId").asText();
            String memberAId = memberIdOf(headA, familyA, memberA);

            assertEquals("DEVICE_ACTION_NOT_ALLOWED", code(call(HttpMethod.DELETE, "/api/v1/menu/items/" + id, ipad, null, as(memberAId))));
            assertNotEquals("OK", code(call(HttpMethod.POST, "/api/v1/menu/items/" + id + "/swap", ipad, null, as(memberAId))));
            assertNotEquals("OK", code(generate(ipad, nextMonday)));
            assertEquals("UNAUTHORIZED", code(call(HttpMethod.GET, "/api/v1/families", ipad, null)));
            assertEquals("UNAUTHORIZED", code(call(HttpMethod.GET, "/api/v1/me/diet", ipad, null)));
            assertTrue(findItem(menu(headA, nextMonday), id) != null, "dish still there");
        }

        @Test
        @DisplayName("F5/I5: the iPad shows only headcounts: no notes, whereabouts or who is away; its menu is the family's, not the iPad's location")
        void f5_noWhereaboutsOnDevice() throws Exception {
            String memberAId = memberIdOf(headA, familyA, memberA);
            ok(HttpMethod.PUT, "/api/v1/families/" + familyA + "/menu-preferences", headA,
                    Map.of("city", "杭州", "cuisines", List.of()));
            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/meal-changes", memberA, Map.of(
                    "type", "AWAY", "memberId", memberAId, "startDate", nextMonday.toString(),
                    "endDate", nextMonday.toString(), "meals", List.of("DINNER"), "note", "去北京出差"));
            generate(headA, nextMonday);
            Session ipad = pairDevice();

            JsonNode onIpad = menu(ipad, nextMonday);
            String text = onIpad.toString();
            assertFalse(text.contains("出差"));
            assertFalse(text.contains("北京"));
            assertFalse(text.contains("AWAY"));
            assertEquals("杭州", onIpad.path("city").asText());
            assertEquals(1, meal(onIpad, nextMonday, "DINNER").path("headcount").asInt());
        }
    }
}
