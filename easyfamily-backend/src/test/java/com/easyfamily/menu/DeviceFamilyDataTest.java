package com.easyfamily.menu;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

/** Bills, assets and vehicles on the shared iPad, behind the PIN the head sets. */
@ExtendWith(OutputCaptureExtension.class)
class DeviceFamilyDataTest extends FamilyAssistantTestSupport {

    private static final String PIN = "482915";
    private static final List<String> DATA_PATHS = List.of("/api/v1/device/finance?month=2026-12",
            "/api/v1/device/bills?month=2026-12", "/api/v1/device/vehicles", "/api/v1/device/vehicles/1/records");

    @SpyBean
    private PasswordEncoder passwordEncoder;

    private Session ipad;
    private String deviceId;

    @BeforeEach
    void pairAndFill() throws Exception {
        JsonNode pairing = ok(HttpMethod.POST, "/api/v1/public/devices/pairing", null, Map.of("deviceName", "厨房 iPad"));
        String code = pairing.path("pairingCode").asText();
        deviceId = ok(HttpMethod.POST, devices(), headA, Map.of("pairingCode", code)).path("deviceId").asText();
        ipad = new Session(null, ok(HttpMethod.GET, "/api/v1/public/devices/pairing/" + code + "?pollSecret="
                + pairing.path("pollSecret").asText(), null, null).path("deviceToken").asText());

        jdbc.update("INSERT INTO family_asset(user_id, name, asset_type, asset_value) VALUES (?, '定期存款', 'savings', 5000)", headA.userId());
        jdbc.update("INSERT INTO family_liability(user_id, name, liability_type, balance) VALUES (?, '房贷', 'mortgage', 2000)", headA.userId());
        bill(headA, "户主的账", "100");
        bill(memberA, "小明的账", "30");
        bill(headB, "别家的账", "7");
        jdbc.update("INSERT INTO vehicles(user_id, plate_number, brand, model) VALUES (?, '沪A12345', '大众', '途观')", headA.userId());
    }

    private String devices() {
        return "/api/v1/families/" + familyA + "/devices";
    }

    private void bill(Session s, String note, String amount) {
        jdbc.update("INSERT INTO bill(user_id, direction, category, amount, note, billed_at) VALUES (?, 'expense', '餐饮', ?, ?, '2026-12-01')",
                s.userId(), new java.math.BigDecimal(amount), note);
    }

    private JsonNode setPin(Session who) throws Exception {
        return call(HttpMethod.PUT, devices() + "/" + deviceId + "/pin", who, Map.of("pin", PIN));
    }

    private JsonNode unlock(String pin) throws Exception {
        return call(HttpMethod.POST, "/api/v1/device/unlock", ipad, Map.of("pin", pin));
    }

    private String unlocked() throws Exception {
        JsonNode r = unlock(PIN);
        assertEquals("OK", code(r), r.toString());
        return r.path("data").path("unlockToken").asText();
    }

    private JsonNode read(String path, String token) throws Exception {
        return call(HttpMethod.GET, path, ipad, null, token == null ? Map.of() : Map.of("X-Device-Unlock", token));
    }

    private void assertAll(String expected, String token) throws Exception {
        for (String p : DATA_PATHS) {
            assertEquals(expected, code(read(p, token)), p);
        }
    }

    @Test
    @DisplayName("Off by default: a bound iPad shows the menu only until the head sets a PIN")
    void offByDefault() throws Exception {
        assertFalse(ok(HttpMethod.GET, "/api/v1/device/me", ipad, null).path("dataEnabled").asBoolean());
        assertAll("DEVICE_DATA_DISABLED", null);
        assertEquals("DEVICE_DATA_DISABLED", code(unlock(PIN)));
        assertEquals("FAMILY_FORBIDDEN", code(setPin(memberA)), "only the head can turn it on");
        assertEquals("BAD_REQUEST", code(call(HttpMethod.PUT, devices() + "/" + deviceId + "/pin", headA, Map.of("pin", "12"))));
    }

    @Test
    @DisplayName("With the PIN the iPad reads what the head sees: own details, members' totals only, no other family")
    void showsHeadsData() throws Exception {
        assertEquals("OK", code(setPin(headA)));
        assertTrue(ok(HttpMethod.GET, "/api/v1/device/me", ipad, null).path("dataEnabled").asBoolean());
        assertTrue(ok(HttpMethod.GET, devices(), headA, null).get(0).path("dataEnabled").asBoolean());
        assertAll("DEVICE_DATA_LOCKED", null);
        assertAll("DEVICE_DATA_LOCKED", "wrong");
        String token = unlocked();

        JsonNode finance = read("/api/v1/device/finance?month=2026-12", token).path("data");
        assertEquals(3000, finance.path("report").path("netWorth").asInt());
        assertTrue(finance.path("report").path("assetBreakdown").toString().contains("定期存款"));
        assertEquals(130, finance.path("familyStats").path("totalExpense").asInt());

        JsonNode bills = read("/api/v1/device/bills?month=2026-12", token).path("data");
        assertEquals(1, bills.size());
        assertEquals("户主的账", bills.get(0).path("note").asText());

        JsonNode vehicles = read("/api/v1/device/vehicles", token).path("data");
        assertEquals("沪A12345", vehicles.get(0).path("plateNumber").asText());
        assertEquals("OK", code(read("/api/v1/device/vehicles/" + vehicles.get(0).path("id").asLong() + "/records", token)));
    }

    @Test
    @DisplayName("Unlocking ends after 15 minutes, on lock, on PIN change and when the PIN is removed")
    void unlockEnds() throws Exception {
        setPin(headA);
        String token = unlocked();
        clock.setShanghai(PINNED_NOW.plusMinutes(16));
        assertAll("DEVICE_DATA_LOCKED", token);

        token = unlocked();
        ok(HttpMethod.POST, "/api/v1/device/lock", ipad, null);
        assertAll("DEVICE_DATA_LOCKED", token);

        token = unlocked();
        setPin(headA);
        assertAll("DEVICE_DATA_LOCKED", token);

        token = unlocked();
        ok(HttpMethod.DELETE, devices() + "/" + deviceId + "/pin", headA, null);
        assertAll("DEVICE_DATA_DISABLED", token);
    }

    @Test
    @DisplayName("An unlock with the old PIN that overlaps a PIN change doesn't open the new lock")
    void pinChangedDuringUnlock() throws Exception {
        setPin(headA);
        doAnswer(inv -> {
            boolean matches = (boolean) inv.callRealMethod();
            jdbc.update("UPDATE family_device SET pin_hash = 'changed', unlock_token_hash = NULL WHERE device_id = ?", deviceId);
            return matches;
        }).when(passwordEncoder).matches(anyString(), anyString());
        assertEquals("DEVICE_PIN_WRONG", code(unlock(PIN)));
        assertNull(jdbc.queryForObject("SELECT unlock_token_hash FROM family_device WHERE device_id = ?", String.class, deviceId));
    }

    @Test
    @DisplayName("The PIN, the unlock token and money amounts stay out of the API log")
    void nothingSecretInLogs(CapturedOutput output) throws Exception {
        setPin(headA);
        String token = unlocked();
        assertEquals("OK", code(read("/api/v1/device/finance?month=2026-12", token)));
        assertTrue(output.getAll().contains("DeviceDataController.finance"));
        assertFalse(output.getAll().contains(PIN));
        assertFalse(output.getAll().contains(token));
        assertFalse(output.getAll().contains("定期存款"));
    }

    @Test
    @DisplayName("Five wrong PINs lock the iPad for 15 minutes, even for the right PIN")
    void lockout() throws Exception {
        setPin(headA);
        for (int i = 0; i < 5; i++) {
            assertEquals("DEVICE_PIN_WRONG", code(unlock("000000")));
        }
        assertEquals("DEVICE_PIN_LOCKED", code(unlock(PIN)));
        clock.setShanghai(PINNED_NOW.plusMinutes(16));
        assertEquals("OK", code(unlock(PIN)));
    }

    @Test
    @DisplayName("After a change of head the old head's data is no longer shown; the new head must set a PIN")
    void headChange() throws Exception {
        setPin(headA);
        String token = unlocked();
        ok(HttpMethod.POST, "/api/v1/families/" + familyA + "/transfer-head", headA,
                Map.of("memberId", memberIdOf(headA, familyA, memberA)));
        assertAll("DEVICE_DATA_DISABLED", token);
        assertEquals("OK", code(setPin(memberA)));
        JsonNode bills = read("/api/v1/device/bills?month=2026-12", unlocked()).path("data");
        assertEquals("小明的账", bills.get(0).path("note").asText());
    }

    @Test
    @DisplayName("The iPad can't use the phone endpoints, a phone can't use the iPad's, and unbinding cuts it off")
    void separateFromPhones() throws Exception {
        setPin(headA);
        String token = unlocked();
        assertEquals("UNAUTHORIZED", code(read("/api/v1/asset", token)));
        assertEquals("UNAUTHORIZED", code(read("/api/v1/bill", token)));
        assertEquals("UNAUTHORIZED", code(call(HttpMethod.GET, "/api/v1/device/bills", headA, null)));
        ok(HttpMethod.DELETE, devices() + "/" + deviceId, headA, null);
        assertAll("UNAUTHORIZED", token);
    }
}
