package com.easyfamily.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** Looks up whether a device token is still bound; unbinding takes effect on the next request. */
@Component
public class DeviceTokenRegistry {

    private final JdbcTemplate jdbc;

    public DeviceTokenRegistry(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String activeFamilyOf(String deviceId) {
        List<String> rows = jdbc.queryForList(
                "SELECT family_id FROM family_device WHERE device_id = ? AND status = 'BOUND'", String.class, deviceId);
        if (rows.isEmpty()) {
            return null;
        }
        jdbc.update("UPDATE family_device SET last_seen_at = CURRENT_TIMESTAMP WHERE device_id = ?", deviceId);
        return rows.get(0);
    }
}
