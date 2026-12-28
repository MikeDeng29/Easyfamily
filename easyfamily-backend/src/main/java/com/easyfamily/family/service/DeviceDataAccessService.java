package com.easyfamily.family.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.DeviceUnlock;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.model.FamilyIds;
import com.easyfamily.security.DevicePrincipal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * PIN lock in front of the family data (bills, assets, vehicles) on a shared iPad.
 * The device token alone only opens the menu; a correct PIN gives a short-lived
 * unlock token that the data endpoints also require.
 */
@Service
public class DeviceDataAccessService {

    static final Duration UNLOCK_TTL = Duration.ofMinutes(15);
    static final Duration LOCKOUT = Duration.ofMinutes(15);
    static final int MAX_FAILURES = 5;

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public DeviceDataAccessService(JdbcTemplate jdbc, PasswordEncoder passwordEncoder, Clock menuClock) {
        this.jdbc = jdbc;
        this.passwordEncoder = passwordEncoder;
        this.clock = menuClock;
    }

    /** Turns family data on for the device (or changes its PIN). Anyone who had it unlocked is locked out. */
    public void setPin(FamilyContext head, String deviceId, String pin) {
        updatePin(head, deviceId, passwordEncoder.encode(pin), head.userId());
    }

    public void removePin(FamilyContext head, String deviceId) {
        updatePin(head, deviceId, null, null);
    }

    private void updatePin(FamilyContext head, String deviceId, String hash, String setBy) {
        int n = jdbc.update("UPDATE family_device SET pin_hash = ?, pin_set_by = ?, pin_failures = 0, pin_locked_until = NULL,"
                        + " unlock_token_hash = NULL, unlock_expires_at = NULL"
                        + " WHERE device_id = ? AND family_id = ? AND status = 'BOUND'",
                hash, setBy, deviceId, head.familyId());
        if (n == 0) {
            throw new BusinessException("DEVICE_PAIRING_INVALID", "device not found");
        }
    }

    public boolean isEnabled(DevicePrincipal device) {
        return enabledRow(device) != null;
    }

    public DeviceUnlock unlock(DevicePrincipal device, String pin) {
        Map<String, Object> row = requireEnabled(device);
        LocalDateTime now = LocalDateTime.now(clock);
        // A finished lockout starts a fresh set of attempts.
        jdbc.update("UPDATE family_device SET pin_failures = 0, pin_locked_until = NULL WHERE device_id = ? AND pin_locked_until <= ?",
                device.deviceId(), Timestamp.valueOf(now));
        // Count the attempt before checking it, so parallel guesses can't get past the limit.
        int allowed = jdbc.update("UPDATE family_device SET pin_failures = pin_failures + 1 WHERE device_id = ? AND pin_failures < ?",
                device.deviceId(), MAX_FAILURES);
        if (allowed == 0) {
            throw new BusinessException("DEVICE_PIN_LOCKED", "too many wrong PINs");
        }
        if (pin == null || !passwordEncoder.matches(pin, (String) row.get("pin_hash"))) {
            jdbc.update("UPDATE family_device SET pin_locked_until = ? WHERE device_id = ? AND pin_failures >= ?",
                    Timestamp.valueOf(now.plus(LOCKOUT)), device.deviceId(), MAX_FAILURES);
            throw new BusinessException("DEVICE_PIN_WRONG", "wrong PIN");
        }
        String token = FamilyIds.randomHex(32);
        LocalDateTime expires = now.plus(UNLOCK_TTL).withNano(0);
        // Only if the PIN is still the one just checked: the head may have changed it meanwhile.
        int unlocked = jdbc.update("UPDATE family_device SET pin_failures = 0, pin_locked_until = NULL, unlock_token_hash = ?, unlock_expires_at = ?"
                        + " WHERE device_id = ? AND status = 'BOUND' AND pin_hash = ?",
                DeviceService.sha256(token), Timestamp.valueOf(expires), device.deviceId(), row.get("pin_hash"));
        if (unlocked == 0) {
            throw new BusinessException("DEVICE_PIN_WRONG", "PIN changed");
        }
        return new DeviceUnlock(token, expires.toString());
    }

    public void lock(DevicePrincipal device) {
        jdbc.update("UPDATE family_device SET unlock_token_hash = NULL, unlock_expires_at = NULL WHERE device_id = ?", device.deviceId());
    }

    /** Checks the unlock token and returns the user id of the head whose data the device shows. */
    public String requireUnlocked(DevicePrincipal device, String unlockToken) {
        Map<String, Object> row = requireEnabled(device);
        Timestamp expires = (Timestamp) row.get("unlock_expires_at");
        if (unlockToken == null || !DeviceService.sha256(unlockToken).equals(row.get("unlock_token_hash"))
                || expires == null || !expires.toLocalDateTime().isAfter(LocalDateTime.now(clock))) {
            throw new BusinessException("DEVICE_DATA_LOCKED", "PIN required");
        }
        return (String) row.get("pin_set_by");
    }

    private Map<String, Object> requireEnabled(DevicePrincipal device) {
        Map<String, Object> row = enabledRow(device);
        if (row == null) {
            throw new BusinessException("DEVICE_DATA_DISABLED", "family data is off for this device");
        }
        return row;
    }

    /** Only counts while the person who set the PIN is still the head. */
    private Map<String, Object> enabledRow(DevicePrincipal device) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT d.pin_hash, d.pin_set_by, d.unlock_token_hash, d.unlock_expires_at
                FROM family_device d
                JOIN family_membership m ON m.family_id = d.family_id AND m.user_id = d.pin_set_by
                                        AND m.role = 'HEAD' AND m.status = 'ACTIVE'
                WHERE d.device_id = ? AND d.status = 'BOUND' AND d.pin_hash IS NOT NULL
                """, device.deviceId());
        return rows.isEmpty() ? null : rows.get(0);
    }
}
