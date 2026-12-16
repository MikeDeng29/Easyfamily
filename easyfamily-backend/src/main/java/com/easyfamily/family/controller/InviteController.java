package com.easyfamily.family.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.family.dto.FamilyDtos.AcceptInviteRequest;
import com.easyfamily.family.dto.FamilyDtos.Diet;
import com.easyfamily.family.dto.FamilyDtos.FamilyDetail;
import com.easyfamily.family.dto.FamilyDtos.Invite;
import com.easyfamily.family.dto.FamilyDtos.UpdateDietRequest;
import com.easyfamily.family.service.FamilyService;
import com.easyfamily.family.service.InviteService;
import com.easyfamily.security.AuthContext;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** The invitee's side of invites, plus my own 忌口/过敏. */
@RestController
@RequestMapping("/api/v1")
public class InviteController {

    private final InviteService inviteService;
    private final FamilyService familyService;

    public InviteController(InviteService inviteService, FamilyService familyService) {
        this.inviteService = inviteService;
        this.familyService = familyService;
    }

    /** Called when the invitee taps 确认加入 after opening the link from WeChat. */
    @PostMapping("/invites/{code}/accept")
    public ApiResponse<FamilyDetail> accept(@PathVariable String code, @RequestBody(required = false) AcceptInviteRequest request) {
        var u = AuthContext.currentUser();
        boolean setDefault = request == null || request.setDefault() == null || request.setDefault();
        return ApiResponse.ok(inviteService.accept(u.userId(), u.phone(), code, setDefault));
    }

    @PostMapping("/invites/{code}/decline")
    public ApiResponse<Void> decline(@PathVariable String code) {
        inviteService.decline(AuthContext.currentUser().userId(), code);
        return ApiResponse.ok(null);
    }

    @GetMapping("/invites/mine")
    public ApiResponse<List<Invite>> mine() {
        return ApiResponse.ok(inviteService.mine(AuthContext.currentUser().phone()));
    }

    @GetMapping("/me/diet")
    public ApiResponse<Diet> myDiet() {
        return ApiResponse.ok(familyService.myDiet(AuthContext.currentUser().userId()));
    }

    @PutMapping("/me/diet")
    public ApiResponse<Diet> updateMyDiet(@RequestBody UpdateDietRequest request) {
        var u = AuthContext.currentUser();
        return ApiResponse.ok(familyService.updateMyDiet(u.userId(), u.phone(), request));
    }
}
