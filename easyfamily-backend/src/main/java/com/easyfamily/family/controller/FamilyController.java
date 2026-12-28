package com.easyfamily.family.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.family.dto.FamilyDtos.AddMemberRequest;
import com.easyfamily.family.dto.FamilyDtos.BindDeviceRequest;
import com.easyfamily.family.dto.FamilyDtos.CreateFamilyRequest;
import com.easyfamily.family.dto.FamilyDtos.CreateInviteRequest;
import com.easyfamily.family.dto.FamilyDtos.Device;
import com.easyfamily.family.dto.FamilyDtos.DevicePinRequest;
import com.easyfamily.family.dto.FamilyDtos.Diet;
import com.easyfamily.family.dto.FamilyDtos.FamilyDetail;
import com.easyfamily.family.dto.FamilyDtos.FamilyMember;
import com.easyfamily.family.dto.FamilyDtos.FamilySummary;
import com.easyfamily.family.dto.FamilyDtos.Invite;
import com.easyfamily.family.dto.FamilyDtos.RenameFamilyRequest;
import com.easyfamily.family.dto.FamilyDtos.SetDefaultFamilyRequest;
import com.easyfamily.family.dto.FamilyDtos.TransferHeadRequest;
import com.easyfamily.family.dto.FamilyDtos.UpdateDietRequest;
import com.easyfamily.family.dto.FamilyDtos.UpdateMemberRequest;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.service.DeviceDataAccessService;
import com.easyfamily.family.service.DeviceService;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.family.service.FamilyService;
import com.easyfamily.family.service.InviteService;
import com.easyfamily.security.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Families, members, invites and bound devices. All paths take a familyId ("current" = my default family). */
@RestController
@RequestMapping("/api/v1/families")
public class FamilyController {

    private final FamilyAccessService access;
    private final FamilyService familyService;
    private final InviteService inviteService;
    private final DeviceService deviceService;
    private final DeviceDataAccessService deviceDataAccess;

    public FamilyController(FamilyAccessService access, FamilyService familyService, InviteService inviteService,
                            DeviceService deviceService, DeviceDataAccessService deviceDataAccess) {
        this.access = access;
        this.familyService = familyService;
        this.inviteService = inviteService;
        this.deviceService = deviceService;
        this.deviceDataAccess = deviceDataAccess;
    }

    private FamilyContext member(String familyId) {
        var u = AuthContext.currentUser();
        return access.forUser(u.userId(), u.phone(), familyId);
    }

    private FamilyContext head(String familyId) {
        var u = AuthContext.currentUser();
        return access.forHead(u.userId(), u.phone(), familyId);
    }

    @GetMapping
    public ApiResponse<List<FamilySummary>> list() {
        var u = AuthContext.currentUser();
        return ApiResponse.ok(familyService.listFamilies(u.userId(), u.phone()));
    }

    @PostMapping
    public ApiResponse<FamilyDetail> create(@RequestBody(required = false) CreateFamilyRequest request) {
        var u = AuthContext.currentUser();
        return ApiResponse.ok(familyService.create(u.userId(), u.phone(), request == null ? null : request.name()));
    }

    @PutMapping("/default")
    public ApiResponse<List<FamilySummary>> setDefault(@Valid @RequestBody SetDefaultFamilyRequest request) {
        var u = AuthContext.currentUser();
        familyService.setDefault(u.userId(), u.phone(), request.familyId());
        return ApiResponse.ok(familyService.listFamilies(u.userId(), u.phone()));
    }

    @GetMapping("/{familyId}")
    public ApiResponse<FamilyDetail> detail(@PathVariable String familyId) {
        return ApiResponse.ok(familyService.detail(member(familyId)));
    }

    @PatchMapping("/{familyId}")
    public ApiResponse<FamilyDetail> rename(@PathVariable String familyId, @RequestBody RenameFamilyRequest request) {
        return ApiResponse.ok(familyService.rename(head(familyId), request.name()));
    }

    @PostMapping("/{familyId}/transfer-head")
    public ApiResponse<FamilyDetail> transferHead(@PathVariable String familyId, @Valid @RequestBody TransferHeadRequest request) {
        FamilyContext ctx = head(familyId);
        familyService.transferHead(ctx, request.memberId());
        return ApiResponse.ok(familyService.detail(member(ctx.familyId())));
    }

    @PostMapping("/{familyId}/leave")
    public ApiResponse<Void> leave(@PathVariable String familyId) {
        familyService.leave(member(familyId));
        return ApiResponse.ok(null);
    }

    // ----------------------------------------------------------------- members

    @PostMapping("/{familyId}/members")
    public ApiResponse<FamilyMember> addMember(@PathVariable String familyId, @RequestBody AddMemberRequest request) {
        return ApiResponse.ok(familyService.addMember(head(familyId), request));
    }

    @PatchMapping("/{familyId}/members/{memberId}")
    public ApiResponse<FamilyMember> updateMember(@PathVariable String familyId, @PathVariable String memberId,
                                                  @RequestBody UpdateMemberRequest request) {
        return ApiResponse.ok(familyService.updateMember(member(familyId), memberId, request));
    }

    @DeleteMapping("/{familyId}/members/{memberId}")
    public ApiResponse<Void> removeMember(@PathVariable String familyId, @PathVariable String memberId) {
        familyService.removeMember(head(familyId), memberId);
        return ApiResponse.ok(null);
    }

    @GetMapping("/{familyId}/members/{memberId}/diet")
    public ApiResponse<Diet> memberDiet(@PathVariable String familyId, @PathVariable String memberId) {
        return ApiResponse.ok(familyService.memberDiet(member(familyId), memberId));
    }

    @PutMapping("/{familyId}/members/{memberId}/diet")
    public ApiResponse<Diet> updateMemberDiet(@PathVariable String familyId, @PathVariable String memberId,
                                              @RequestBody UpdateDietRequest request) {
        return ApiResponse.ok(familyService.updateMemberDiet(member(familyId), memberId, request));
    }

    // ----------------------------------------------------------------- invites

    @PostMapping("/{familyId}/invites")
    public ApiResponse<Invite> createInvite(@PathVariable String familyId, @RequestBody CreateInviteRequest request) {
        return ApiResponse.ok(inviteService.create(head(familyId), request));
    }

    @GetMapping("/{familyId}/invites")
    public ApiResponse<List<Invite>> listInvites(@PathVariable String familyId) {
        return ApiResponse.ok(inviteService.listPending(head(familyId)));
    }

    @DeleteMapping("/{familyId}/invites/{code}")
    public ApiResponse<Void> revokeInvite(@PathVariable String familyId, @PathVariable String code) {
        inviteService.revoke(head(familyId), code);
        return ApiResponse.ok(null);
    }

    // ----------------------------------------------------------------- devices

    @PostMapping("/{familyId}/devices")
    public ApiResponse<Device> bindDevice(@PathVariable String familyId, @Valid @RequestBody BindDeviceRequest request) {
        return ApiResponse.ok(deviceService.bind(head(familyId), request.pairingCode()));
    }

    @GetMapping("/{familyId}/devices")
    public ApiResponse<List<Device>> listDevices(@PathVariable String familyId) {
        return ApiResponse.ok(deviceService.list(member(familyId)));
    }

    @DeleteMapping("/{familyId}/devices/{deviceId}")
    public ApiResponse<Void> unbindDevice(@PathVariable String familyId, @PathVariable String deviceId) {
        deviceService.unbind(head(familyId), deviceId);
        return ApiResponse.ok(null);
    }

    /** Lets the iPad show my bills, assets and vehicles after this PIN is entered. */
    @PutMapping("/{familyId}/devices/{deviceId}/pin")
    public ApiResponse<Void> setDevicePin(@PathVariable String familyId, @PathVariable String deviceId,
                                          @Valid @RequestBody DevicePinRequest request) {
        deviceDataAccess.setPin(head(familyId), deviceId, request.pin());
        return ApiResponse.ok(null);
    }

    @DeleteMapping("/{familyId}/devices/{deviceId}/pin")
    public ApiResponse<Void> removeDevicePin(@PathVariable String familyId, @PathVariable String deviceId) {
        deviceDataAccess.removePin(head(familyId), deviceId);
        return ApiResponse.ok(null);
    }
}
