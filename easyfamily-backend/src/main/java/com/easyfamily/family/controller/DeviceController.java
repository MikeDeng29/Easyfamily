package com.easyfamily.family.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.DeviceMe;
import com.easyfamily.family.service.DeviceService;
import com.easyfamily.security.AuthContext;
import com.easyfamily.security.DevicePrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Endpoints for the bound iPad itself. */
@RestController
@RequestMapping("/api/v1/device")
public class DeviceController {

    private final DeviceService deviceService;

    public DeviceController(DeviceService deviceService) {
        this.deviceService = deviceService;
    }

    /** Family name and the members shown in "我是谁" (no phone numbers). */
    @GetMapping("/me")
    public ApiResponse<DeviceMe> me() {
        DevicePrincipal device = AuthContext.currentDeviceOrNull();
        if (device == null) {
            throw new BusinessException("UNAUTHORIZED", "device token required");
        }
        return ApiResponse.ok(deviceService.me(device));
    }
}
