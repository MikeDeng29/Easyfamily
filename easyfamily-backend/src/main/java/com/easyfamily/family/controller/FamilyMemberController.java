package com.easyfamily.family.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.family.dto.FamilyDtos.FamilyMemberCreateRequest;
import com.easyfamily.family.dto.FamilyDtos.FamilyMemberItem;
import com.easyfamily.family.dto.FamilyDtos.FamilyMemberUpdateRequest;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.family.service.FamilyService;
import com.easyfamily.security.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Older app builds' member list. Now reads and writes the default family's members;
 * new members are members without the app and no longer join by phone (they need an invite).
 */
@RestController
@RequestMapping("/api/v1/family/members")
public class FamilyMemberController {

    private final FamilyAccessService access;
    private final FamilyService familyService;

    public FamilyMemberController(FamilyAccessService access, FamilyService familyService) {
        this.access = access;
        this.familyService = familyService;
    }

    private FamilyContext ctx() {
        var u = AuthContext.currentUser();
        return access.forUser(u.userId(), u.phone(), null);
    }

    @GetMapping
    public ApiResponse<List<FamilyMemberItem>> listMembers() {
        return ApiResponse.ok(familyService.legacyList(ctx()));
    }

    @GetMapping("/{memberId}")
    public ApiResponse<FamilyMemberItem> getMember(@PathVariable String memberId) {
        return ApiResponse.ok(familyService.legacyGet(ctx(), memberId));
    }

    @PostMapping
    public ApiResponse<FamilyMemberItem> createMember(@Valid @RequestBody FamilyMemberCreateRequest request) {
        return ApiResponse.ok(familyService.legacyCreate(ctx(), request));
    }

    @PutMapping("/{memberId}")
    public ApiResponse<FamilyMemberItem> updateMember(@PathVariable String memberId,
                                                      @Valid @RequestBody FamilyMemberUpdateRequest request) {
        return ApiResponse.ok(familyService.legacyUpdate(ctx(), memberId, request));
    }

    @DeleteMapping("/{memberId}")
    public ApiResponse<Void> deleteMember(@PathVariable String memberId) {
        familyService.legacyDelete(ctx(), memberId);
        return ApiResponse.ok(null);
    }
}
