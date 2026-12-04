package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Family as its own entity, invites with WeChat confirm, several families per
 * person, roles. Scenarios A1/A4/A6/A7 (new model) and H1–H6.
 */
class FamilyModelTest extends FamilyAssistantTestSupport {

    @Nested
    @DisplayName("A / H5: the family has its own id")
    class FamilyId {

        @Test
        @DisplayName("A1/H5: head and member see one menu whose familyId is the family's own id, not the head's userId")
        void a1_familyIdIsItsOwn() throws Exception {
            addItem(memberA, nextMonday, "DINNER", "红烧肉");

            JsonNode head = menu(headA, nextMonday);
            JsonNode member = menu(memberA, nextMonday);

            assertTrue(familyA.matches(FAMILY_ID_PATTERN), familyA);
            assertNotEquals(headA.userId(), familyA);
            assertEquals(familyA, head.path("familyId").asText());
            assertEquals(head, member, "whole family sees the identical menu");
        }

        @Test
        @DisplayName("A4/A7: family B sees none of A's dishes and cannot delete them")
        void a4_a7_isolation() throws Exception {
            String itemId = addItemAndGetId(headA, nextMonday, "LUNCH", "A家的菜");

            assertTrue(allItems(menu(memberB, nextMonday)).isEmpty());
            assertNotEquals("OK", deleteItem(headB, itemId));
            assertEquals(List.of("A家的菜"), dishNames(menu(headA, nextMonday)));
        }

        @Test
        @DisplayName("H5: after the head hands over, the family keeps its id, its menu and its settings")
        void h5_transferHeadKeepsEverything() throws Exception {
            addItem(memberA, nextMonday, "LUNCH", "饺子");
            ok(HttpMethod.PUT, "/api/v1/families/" + familyA + "/menu-preferences", headA,
                    Map.of("city", "杭州", "cuisines", List.of("杭帮菜")));
            String memberAId = memberIdOf(headA, familyA, memberA);

            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/transfer-head", headA, Map.of("memberId", memberAId));

            JsonNode detail = family(memberA, familyA);
            assertEquals("HEAD", detail.path("myRole").asText());
            assertEquals("MEMBER", family(headA, familyA).path("myRole").asText());
            JsonNode m = menu(headA, nextMonday);
            assertEquals(familyA, m.path("familyId").asText());
            assertEquals(List.of("饺子"), dishNames(m));
            assertEquals("杭州", m.path("city").asText());
        }

        @Test
        @DisplayName("H5: handing over to a member without the app is rejected")
        void h5_transferToNoAppMemberRejected() throws Exception {
            String grandma = addNoAppMember(headA, familyA, "奶奶", "SENIOR").path("memberId").asText();
            assertEquals("FAMILY_INVALID", code(call(HttpMethod.POST,
                    "/api/v1/families/" + familyA + "/transfer-head", headA, Map.of("memberId", grandma))));
        }
    }

    @Nested
    @DisplayName("H1 / H3: default family")
    class DefaultFamily {

        @Test
        @DisplayName("H1: a brand-new user gets one family, as head, set as default")
        void h1_firstLoginCreatesFamily() throws Exception {
            Session fresh = login("13900000080");

            JsonNode list = families(fresh);
            assertEquals(1, list.size());
            JsonNode f = list.get(0);
            assertEquals("HEAD", f.path("myRole").asText());
            assertTrue(f.path("isDefault").asBoolean());
            assertTrue(f.path("familyId").asText().matches(FAMILY_ID_PATTERN));
            assertEquals("我的家", f.path("name").asText());
            assertEquals(f.path("familyId").asText(), menu(fresh, nextMonday).path("familyId").asText());
        }

        @Test
        @DisplayName("H3: a member of two families sees the default family's menu, and switching the default switches the menu")
        void h3_switchDefaultSwitchesMenu() throws Exception {
            // memberA accepted A's invite with setDefault=true, and still has their own auto family
            assertEquals(2, families(memberA).size());
            String own = null;
            for (JsonNode f : families(memberA)) {
                if (!familyA.equals(f.path("familyId").asText())) own = f.path("familyId").asText();
            }
            addItem(headA, nextMonday, "LUNCH", "A家的菜");
            assertEquals(familyA, menu(memberA, nextMonday).path("familyId").asText());

            ok(HttpMethod.PUT, "/api/v1/families/default", memberA, Map.of("familyId", own));

            JsonNode m = menu(memberA, nextMonday);
            assertEquals(own, m.path("familyId").asText());
            assertTrue(allItems(m).isEmpty());
            JsonNode explicit = ok(HttpMethod.GET, "/api/v1/menu/weekly?weekOf=" + nextMonday + "&familyId=" + familyA, memberA, null);
            assertEquals(List.of("A家的菜"), dishNames(explicit));
        }

        @Test
        @DisplayName("H3: asking for a family I am not in gives FAMILY_NOT_FOUND")
        void h3_otherFamilyByIdRejected() throws Exception {
            assertEquals("FAMILY_NOT_FOUND", code(call(HttpMethod.GET,
                    "/api/v1/menu/weekly?familyId=" + familyB, memberA, null)));
            assertEquals("FAMILY_NOT_FOUND", code(call(HttpMethod.GET, "/api/v1/families/" + familyB, headA, null)));
        }
    }

    @Nested
    @DisplayName("H2 / H6: invites with WeChat confirm")
    class Invites {

        @Test
        @DisplayName("H2: an invited person is not in the family until they confirm")
        void h2_notJoinedBeforeConfirm() throws Exception {
            Session grandpa = login("13900000081");
            JsonNode inv = invite(headA, familyA, Map.of("displayName", "爷爷", "phone", "13900000081"));
            addItem(headA, nextMonday, "LUNCH", "A家的菜");

            assertNotEquals(familyA, menu(grandpa, nextMonday).path("familyId").asText());
            JsonNode pending = family(headA, familyA).path("members");
            assertTrue(pending.toString().contains("\"PENDING\""), "invitee listed as PENDING");
            assertEquals(1, ok(HttpMethod.GET, "/api/v1/invites/mine", grandpa, null).size(), "H6: shows in my invites");

            ok(HttpMethod.POST, "/api/v1/invites/" + inv.path("code").asText() + "/accept", grandpa, Map.of("setDefault", true));
            assertEquals(List.of("A家的菜"), dishNames(menu(grandpa, nextMonday)));
        }

        @Test
        @DisplayName("H2: the public preview shows names only, never family id or phone")
        void h2_publicPreviewIsMinimal() throws Exception {
            String code = invite(headA, familyA, Map.of("displayName", "爷爷", "phone", "13900000081")).path("code").asText();
            JsonNode preview = ok(HttpMethod.GET, "/api/v1/public/invites/" + code, null, null);

            assertEquals("PENDING", preview.path("status").asText());
            assertFalse(preview.has("familyId"));
            assertFalse(preview.has("phoneMasked"));
            assertFalse(preview.toString().contains("13900000081"));
            assertFalse(preview.toString().contains(familyA));
        }

        @Test
        @DisplayName("H2: an invite link works once; a second person using it is refused")
        void h2_singleUse() throws Exception {
            String code = invite(headA, familyA, Map.of("displayName", "爷爷")).path("code").asText();
            ok(HttpMethod.POST, "/api/v1/invites/" + code + "/accept", login("13900000082"), Map.of("setDefault", true));

            assertEquals("INVITE_INVALID", code(call(HttpMethod.POST, "/api/v1/invites/" + code + "/accept",
                    login("13900000083"), Map.of("setDefault", true))));
        }

        @Test
        @DisplayName("H2: an invite expires after 24 hours")
        void h2_expiresAfter24h() throws Exception {
            String code = invite(headA, familyA, Map.of("displayName", "爷爷")).path("code").asText();
            clock.setShanghai(PINNED_NOW.plusHours(24).plusMinutes(1));

            assertEquals("INVITE_INVALID", code(call(HttpMethod.POST, "/api/v1/invites/" + code + "/accept",
                    login("13900000084"), Map.of("setDefault", true))));
        }

        @Test
        @DisplayName("H2: a revoked invite cannot be accepted and its pending member disappears")
        void h2_revoked() throws Exception {
            String code = invite(headA, familyA, Map.of("displayName", "爷爷")).path("code").asText();
            ok(HttpMethod.DELETE, "/api/v1/families/" + familyA + "/invites/" + code, headA, null);

            assertEquals("INVITE_INVALID", code(call(HttpMethod.POST, "/api/v1/invites/" + code + "/accept",
                    login("13900000085"), Map.of("setDefault", true))));
            assertFalse(family(headA, familyA).path("members").toString().contains("爷爷"));
        }

        @Test
        @DisplayName("H6: declining keeps me out of the family")
        void h6_decline() throws Exception {
            Session someone = login("13900000086");
            String code = invite(headA, familyA, Map.of("displayName", "表哥", "phone", "13900000086")).path("code").asText();
            ok(HttpMethod.POST, "/api/v1/invites/" + code + "/decline", someone, null);

            assertNotEquals(familyA, menu(someone, nextMonday).path("familyId").asText());
            assertEquals(1, families(someone).size());
        }

        @Test
        @DisplayName("H2: accepting an invite to a family I am already in gives FAMILY_ALREADY_MEMBER")
        void h2_alreadyMember() throws Exception {
            String code = invite(headA, familyA, Map.of("displayName", "再来一次")).path("code").asText();
            assertEquals("FAMILY_ALREADY_MEMBER", code(call(HttpMethod.POST, "/api/v1/invites/" + code + "/accept",
                    memberA, Map.of("setDefault", true))));
        }

        @Test
        @DisplayName("H2: the old family-members endpoint no longer joins people by phone")
        void h2_legacyPhoneListingDoesNotJoin() throws Exception {
            addFamilyMember(headA, "舅舅", "13900000087", "舅舅");
            Session uncle = login("13900000087");

            assertNotEquals(familyA, menu(uncle, nextMonday).path("familyId").asText());
        }
    }

    @Nested
    @DisplayName("H4: roles, leaving and removal")
    class Roles {

        @Test
        @DisplayName("H4: only the head can invite or remove members")
        void h4_headOnly() throws Exception {
            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/invites",
                    memberA, Map.of("displayName", "表弟"))));
            String headMemberId = memberIdOf(headA, familyA, headA);
            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.DELETE,
                    "/api/v1/families/" + familyA + "/members/" + headMemberId, memberA, null)));
        }

        @Test
        @DisplayName("H4: the head cannot leave or be removed")
        void h4_headCannotLeave() throws Exception {
            assertEquals("FAMILY_INVALID", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/leave", headA, null)));
            String headMemberId = memberIdOf(headA, familyA, headA);
            assertEquals("FAMILY_INVALID", code(call(HttpMethod.DELETE,
                    "/api/v1/families/" + familyA + "/members/" + headMemberId, headA, null)));
        }

        @Test
        @DisplayName("A6/H4: a member who leaves loses the menu, falls back to their own family, and their dishes keep their name")
        void a6_leaveLosesAccessKeepsDishes() throws Exception {
            addItem(memberA, nextMonday, "LUNCH", "小明加的菜");
            ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/leave", memberA, null);

            JsonNode mine = menu(memberA, nextMonday);
            assertNotEquals(familyA, mine.path("familyId").asText());
            assertTrue(allItems(mine).isEmpty());
            JsonNode kept = allItems(menu(headA, nextMonday)).get(0);
            assertEquals("小明加的菜", kept.path("dishName").asText());
            assertEquals("小明", kept.path("addedBy").path("displayName").asText());
        }

        @Test
        @DisplayName("A6: a member removed by the head loses the menu")
        void a6_removedLosesAccess() throws Exception {
            addItem(headA, nextMonday, "LUNCH", "A家的菜");
            ok(HttpMethod.DELETE, "/api/v1/families/" + familyA + "/members/" + memberIdOf(headA, familyA, memberA), headA, null);

            assertNotEquals(familyA, menu(memberA, nextMonday).path("familyId").asText());
            assertEquals("FAMILY_NOT_FOUND", code(call(HttpMethod.GET, "/api/v1/families/" + familyA, memberA, null)));
        }

        @Test
        @DisplayName("Family page: members without the app are stored with name and age band; children need guardian consent; phones are validated")
        void noAppMembers() throws Exception {
            JsonNode grandma = addNoAppMember(headA, familyA, "奶奶", "SENIOR");
            assertEquals("ACTIVE", grandma.path("status").asText());
            assertFalse(grandma.path("hasApp").asBoolean());

            assertEquals("FAMILY_INVALID", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/members", headA,
                    Map.of("displayName", "小宝", "ageBand", "CHILD"))));
            assertEquals("INVALID_PARAM", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/members", headA,
                    Map.of("displayName", "外公", "phone", "12345"))));
            assertEquals("FAMILY_FORBIDDEN", code(call(HttpMethod.POST, "/api/v1/families/" + familyA + "/members", memberA,
                    Map.of("displayName", "外婆"))));
        }

        @Test
        @DisplayName("Family page: phone numbers are masked and only shown to the head and the person themselves")
        void phoneVisibility() throws Exception {
            JsonNode asMember = family(memberA, familyA).path("members");
            for (JsonNode m : asMember) {
                if (!m.path("isMe").asBoolean()) {
                    assertTrue(m.path("phoneMasked").isNull() || m.path("phoneMasked").isMissingNode(),
                            "member must not see others' phones: " + m);
                }
            }
            assertFalse(family(headA, familyA).toString().contains(MEMBER_A_PHONE), "never unmasked");
        }
    }
}
