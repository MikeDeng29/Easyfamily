package com.easyfamily.family.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.InvitePreview;
import com.easyfamily.family.dto.FamilyDtos.PairingRequest;
import com.easyfamily.family.dto.FamilyDtos.PairingStart;
import com.easyfamily.family.dto.FamilyDtos.PairingStatus;
import com.easyfamily.family.service.CityNames;
import com.easyfamily.family.service.DeviceService;
import com.easyfamily.family.service.InviteService;
import com.easyfamily.menu.dto.MenuDtos.WeeklyMenuResponse;
import com.easyfamily.menu.service.MenuService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** No login: invite preview, guest city menu, iPad pairing. Rate limited per client IP. */
@RestController
@RequestMapping("/api/v1/public")
public class PublicController {

    private static final int REQUESTS_PER_MINUTE = 30;

    private final InviteService inviteService;
    private final DeviceService deviceService;
    private final MenuService menuService;
    private final Map<String, long[]> hits = new ConcurrentHashMap<>();

    public PublicController(InviteService inviteService, DeviceService deviceService, MenuService menuService) {
        this.inviteService = inviteService;
        this.deviceService = deviceService;
        this.menuService = menuService;
    }

    private void throttle(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        String ip = forwarded != null && !forwarded.isBlank() ? forwarded.split(",")[0].trim() : request.getRemoteAddr();
        long minute = System.currentTimeMillis() / 60_000L;
        long[] c = hits.compute(ip, (k, v) -> v == null || v[0] != minute ? new long[]{minute, 1} : new long[]{minute, v[1] + 1});
        if (c[1] > REQUESTS_PER_MINUTE) {
            throw new BusinessException("RATE_LIMITED", "too many requests");
        }
        if (hits.size() > 10_000) {
            hits.entrySet().removeIf(e -> e.getValue()[0] != minute);
        }
    }

    @GetMapping("/invites/{code}")
    public ApiResponse<InvitePreview> invite(@PathVariable String code, HttpServletRequest request) {
        throttle(request);
        return ApiResponse.ok(inviteService.preview(code));
    }

    @GetMapping("/menu/cities")
    public ApiResponse<List<String>> cities() {
        return ApiResponse.ok(CityNames.SUPPORTED);
    }

    @GetMapping("/menu/weekly")
    public ApiResponse<WeeklyMenuResponse> cityMenu(@RequestParam String city, @RequestParam(required = false) String weekOf,
                                                    HttpServletRequest request) {
        throttle(request);
        return ApiResponse.ok(menuService.getCityMenu(city, weekOf));
    }

    @PostMapping("/devices/pairing")
    public ApiResponse<PairingStart> startPairing(@RequestBody(required = false) PairingRequest body, HttpServletRequest request) {
        throttle(request);
        return ApiResponse.ok(deviceService.startPairing(body == null ? null : body.deviceName()));
    }

    @GetMapping("/devices/pairing/{pairingCode}")
    public ApiResponse<PairingStatus> pollPairing(@PathVariable String pairingCode, @RequestParam String pollSecret) {
        return ApiResponse.ok(deviceService.poll(pairingCode, pollSecret));
    }
}
