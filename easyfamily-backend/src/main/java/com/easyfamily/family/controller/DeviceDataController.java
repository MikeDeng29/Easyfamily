package com.easyfamily.family.controller;

import com.easyfamily.bill.dto.BillDtos.BillItem;
import com.easyfamily.bill.service.BillService;
import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.dto.FamilyDtos.DeviceFinance;
import com.easyfamily.family.dto.FamilyDtos.DeviceUnlock;
import com.easyfamily.family.dto.FamilyDtos.UnlockRequest;
import com.easyfamily.family.service.DeviceDataAccessService;
import com.easyfamily.finance.service.FinanceService;
import com.easyfamily.security.AuthContext;
import com.easyfamily.security.DevicePrincipal;
import com.easyfamily.vehicle.dto.VehicleDtos.MaintenanceRecordItem;
import com.easyfamily.vehicle.dto.VehicleDtos.VehicleItem;
import com.easyfamily.vehicle.service.MaintenanceService;
import com.easyfamily.vehicle.service.VehicleService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

/** Read-only family data on the bound iPad: what the head sees on their phone, behind the device PIN. */
@RestController
@RequestMapping("/api/v1/device")
public class DeviceDataController {

    static final String UNLOCK_HEADER = "X-Device-Unlock";

    private final DeviceDataAccessService dataAccess;
    private final FinanceService financeService;
    private final BillService billService;
    private final VehicleService vehicleService;
    private final MaintenanceService maintenanceService;

    public DeviceDataController(DeviceDataAccessService dataAccess, FinanceService financeService, BillService billService,
                                VehicleService vehicleService, MaintenanceService maintenanceService) {
        this.dataAccess = dataAccess;
        this.financeService = financeService;
        this.billService = billService;
        this.vehicleService = vehicleService;
        this.maintenanceService = maintenanceService;
    }

    @PostMapping("/unlock")
    public ApiResponse<DeviceUnlock> unlock(@Valid @RequestBody UnlockRequest request) {
        return ApiResponse.ok(dataAccess.unlock(device(), request.pin()));
    }

    @PostMapping("/lock")
    public ApiResponse<Void> lock() {
        dataAccess.lock(device());
        return ApiResponse.ok(null);
    }

    @GetMapping("/finance")
    public ApiResponse<DeviceFinance> finance(HttpServletRequest request,
                                              @RequestParam(required = false) String month) {
        DevicePrincipal device = device();
        String head = dataAccess.requireUnlocked(device, request.getHeader(UNLOCK_HEADER));
        String m = monthOrCurrent(month);
        return ApiResponse.ok(new DeviceFinance(m, financeService.getHealthReport(head, m),
                billService.familyStats(head, device.familyId(), m)));
    }

    @GetMapping("/bills")
    public ApiResponse<List<BillItem>> bills(HttpServletRequest request,
                                             @RequestParam(required = false) String month) {
        String head = unlockedHead(request);
        return ApiResponse.ok(billService.list(head, monthOrCurrent(month)));
    }

    @GetMapping("/vehicles")
    public ApiResponse<List<VehicleItem>> vehicles(HttpServletRequest request) {
        return ApiResponse.ok(vehicleService.listVehicles(unlockedHead(request)));
    }

    @GetMapping("/vehicles/{vehicleId}/records")
    public ApiResponse<List<MaintenanceRecordItem>> records(HttpServletRequest request,
                                                            @PathVariable Long vehicleId) {
        return ApiResponse.ok(maintenanceService.listRecords(unlockedHead(request), vehicleId));
    }

    /** The unlock token is read from the request, not bound as an argument, so the API log never contains it. */
    private String unlockedHead(HttpServletRequest request) {
        return dataAccess.requireUnlocked(device(), request.getHeader(UNLOCK_HEADER));
    }

    private static DevicePrincipal device() {
        DevicePrincipal device = AuthContext.currentDeviceOrNull();
        if (device == null) {
            throw new BusinessException("UNAUTHORIZED", "device token required");
        }
        return device;
    }

    private static String monthOrCurrent(String month) {
        return month == null || month.isBlank() ? YearMonth.now(ZoneId.of("Asia/Shanghai")).toString() : month;
    }
}
