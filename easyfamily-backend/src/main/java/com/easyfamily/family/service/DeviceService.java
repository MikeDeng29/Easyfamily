package com.easyfamily.family.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.Device;
import com.easyfamily.family.dto.FamilyDtos.DeviceMe;
import com.easyfamily.family.dto.FamilyDtos.DeviceMember;
import com.easyfamily.family.dto.FamilyDtos.PairingStart;
import com.easyfamily.family.dto.FamilyDtos.PairingStatus;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.family.model.Member;
import com.easyfamily.security.DevicePrincipal;
import com.easyfamily.security.JwtService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared iPad bound to a family. The iPad shows a 6-digit code (also as a QR),
 * the head confirms it on their phone, and the iPad polls for its device token.
 * The binding belongs to the family, so it survives a change of head.
 */
@Service
public class DeviceService {

    static final Duration PAIRING_TTL = Duration.ofMinutes(5);
    private static final int MAX_BIND_ATTEMPTS_PER_10_MIN = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final FamilyAccessService access;
    private final JwtService jwtService;
    private final DeviceDataAccessService dataAccess;
    private final Clock clock;
    private final Map<String, int[]> bindAttempts = new ConcurrentHashMap<>();

    public DeviceService(JdbcTemplate jdbc, FamilyAccessService access, JwtService jwtService,
                         DeviceDataAccessService dataAccess, Clock menuClock) {
        this.jdbc = jdbc;
        this.access = access;
        this.jwtService = jwtService;
        this.dataAccess = dataAccess;
        this.clock = menuClock;
    }

    public PairingStart startPairing(String deviceName) {
        String name = deviceName == null || deviceName.isBlank() ? "家庭 iPad" : deviceName.replaceAll("\\p{Cntrl}", "").trim();
        if (name.length() > 20) name = name.substring(0, 20);
        LocalDateTime now = LocalDateTime.now(clock);
        // Free codes whose pairing window has passed so 6 digits don't run out.
        jdbc.update("UPDATE family_device SET pairing_code = NULL WHERE pairing_code IS NOT NULL AND pairing_expires_at < ?",
                Timestamp.valueOf(now));
        String secret = FamilyIds.randomHex(24);
        LocalDateTime expires = now.plus(PAIRING_TTL).withNano(0);
        for (int attempt = 0; attempt < 10; attempt++) {
            String code = String.format("%06d", RANDOM.nextInt(1_000_000));
            try {
                jdbc.update("INSERT INTO family_device(device_id, device_name, pairing_code, poll_secret, pairing_expires_at, status)"
                                + " VALUES (?, ?, ?, ?, ?, 'PAIRING')",
                        FamilyIds.newId("D"), name, code, sha256(secret), Timestamp.valueOf(expires));
                return new PairingStart(code, secret, "easyfamily://bind-device?code=" + code, expires.toString());
            } catch (org.springframework.dao.DuplicateKeyException taken) {
                // try another code
            }
        }
        throw new BusinessException("RATE_LIMITED", "no pairing code available");
    }

    public PairingStatus poll(String code, String secret) {
        Map<String, Object> row = findPairing(code);
        if (row == null || secret == null || !sha256(secret).equals(row.get("poll_secret"))) {
            throw new BusinessException("DEVICE_PAIRING_INVALID", "invalid pairing");
        }
        String status = (String) row.get("status");
        if ("BOUND".equals(status)) {
            String deviceId = (String) row.get("device_id");
            String familyId = (String) row.get("family_id");
            // The token is handed out once; later polls only see BOUND.
            int n = jdbc.update("UPDATE family_device SET token_issued = 1 WHERE device_id = ? AND token_issued = 0", deviceId);
            String token = n == 0 ? null : jwtService.issueDeviceToken(deviceId);
            return new PairingStatus("BOUND", token, familyId, access.familyName(familyId));
        }
        if (expired(row)) {
            return new PairingStatus("EXPIRED", null, null, null);
        }
        return new PairingStatus("WAITING", null, null, null);
    }

    public Device bind(FamilyContext head, String code) {
        String key = head.userId();
        long window = System.currentTimeMillis() / 600_000L;
        int[] counter = bindAttempts.compute(key, (k, v) -> v == null || v[0] != window ? new int[]{(int) window, 1} : new int[]{v[0], v[1] + 1});
        if (counter[1] > MAX_BIND_ATTEMPTS_PER_10_MIN) {
            throw new BusinessException("RATE_LIMITED", "too many attempts");
        }
        Map<String, Object> row = findPairing(code == null ? null : code.trim());
        if (row == null || expired(row) || !"PAIRING".equals(row.get("status"))) {
            throw new BusinessException("DEVICE_PAIRING_INVALID", "invalid pairing code");
        }
        String deviceId = (String) row.get("device_id");
        jdbc.update("UPDATE family_device SET family_id = ?, status = 'BOUND', bound_by = ?, bound_at = ? WHERE device_id = ? AND status = 'PAIRING'",
                head.familyId(), head.memberId(), Timestamp.valueOf(LocalDateTime.now(clock)), deviceId);
        return list(head).stream().filter(d -> d.deviceId().equals(deviceId)).findFirst().orElseThrow();
    }

    public List<Device> list(FamilyContext ctx) {
        Map<String, String> names = access.memberNames(ctx.familyId());
        String headUserId = access.listMembers(ctx.familyId(), false).stream().filter(Member::isHead)
                .map(Member::userId).findFirst().orElse(null);
        return jdbc.query("SELECT device_id, device_name, bound_at, bound_by, last_seen_at, pin_set_by FROM family_device"
                        + " WHERE family_id = ? AND status = 'BOUND' ORDER BY id",
                (rs, n) -> new Device(rs.getString("device_id"), rs.getString("device_name"),
                        str(rs.getTimestamp("bound_at")), names.get(rs.getString("bound_by")), str(rs.getTimestamp("last_seen_at")),
                        headUserId != null && headUserId.equals(rs.getString("pin_set_by"))),
                ctx.familyId());
    }

    public void unbind(FamilyContext head, String deviceId) {
        int n = jdbc.update("UPDATE family_device SET status = 'UNBOUND' WHERE device_id = ? AND family_id = ? AND status = 'BOUND'",
                deviceId, head.familyId());
        if (n == 0) {
            throw new BusinessException("DEVICE_PAIRING_INVALID", "device not found");
        }
    }

    public DeviceMe me(DevicePrincipal device) {
        String name = jdbc.queryForObject("SELECT device_name FROM family_device WHERE device_id = ?", String.class, device.deviceId());
        List<DeviceMember> members = access.listMembers(device.familyId(), false).stream()
                .map(m -> new DeviceMember(m.memberId(), m.displayName(), m.ageBand()))
                .toList();
        return new DeviceMe(device.deviceId(), name, device.familyId(), access.familyName(device.familyId()), members,
                dataAccess.isEnabled(device));
    }

    private Map<String, Object> findPairing(String code) {
        if (code == null || !code.matches("\\d{6}")) return null;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM family_device WHERE pairing_code = ?", code);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean expired(Map<String, Object> row) {
        Timestamp t = (Timestamp) row.get("pairing_expires_at");
        return t == null || !t.toLocalDateTime().isAfter(LocalDateTime.now(clock));
    }

    private static String str(Timestamp t) {
        return t == null ? null : t.toLocalDateTime().toString();
    }

    static String sha256(String s) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
