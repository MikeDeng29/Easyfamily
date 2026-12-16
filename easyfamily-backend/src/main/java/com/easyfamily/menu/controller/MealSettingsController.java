package com.easyfamily.menu.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.menu.dto.MealDtos.CreateMealChangeRequest;
import com.easyfamily.menu.dto.MealDtos.MealChange;
import com.easyfamily.menu.dto.MealDtos.MealChangeResult;
import com.easyfamily.menu.dto.MealDtos.MenuPreferences;
import com.easyfamily.menu.dto.MealDtos.ScheduleResponse;
import com.easyfamily.menu.dto.MealDtos.UpdateMenuPreferencesRequest;
import com.easyfamily.menu.dto.MealDtos.UpdateScheduleRequest;
import com.easyfamily.menu.service.MealPlanService;
import com.easyfamily.menu.service.MenuPreferenceService;
import com.easyfamily.security.AuthContext;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Menu feature settings: 饮食偏好, 谁在家吃饭, 临时变化. Phone only (not the shared iPad). */
@RestController
@RequestMapping("/api/v1/families/{familyId}")
public class MealSettingsController {

    private final FamilyAccessService access;
    private final MealPlanService mealPlan;
    private final MenuPreferenceService preferences;

    public MealSettingsController(FamilyAccessService access, MealPlanService mealPlan, MenuPreferenceService preferences) {
        this.access = access;
        this.mealPlan = mealPlan;
        this.preferences = preferences;
    }

    private FamilyContext member(String familyId) {
        var u = AuthContext.currentUser();
        return access.forUser(u.userId(), u.phone(), familyId);
    }

    @GetMapping("/menu-preferences")
    public ApiResponse<MenuPreferences> getPreferences(@PathVariable String familyId) {
        return ApiResponse.ok(preferences.get(member(familyId)));
    }

    @PutMapping("/menu-preferences")
    public ApiResponse<MenuPreferences> updatePreferences(@PathVariable String familyId,
                                                          @RequestBody UpdateMenuPreferencesRequest request) {
        var u = AuthContext.currentUser();
        return ApiResponse.ok(preferences.update(access.forHead(u.userId(), u.phone(), familyId), request));
    }

    @GetMapping("/meal-schedule")
    public ApiResponse<ScheduleResponse> schedule(@PathVariable String familyId) {
        return ApiResponse.ok(mealPlan.schedule(member(familyId)));
    }

    @PutMapping("/meal-schedule/{memberId}")
    public ApiResponse<ScheduleResponse> updateSchedule(@PathVariable String familyId, @PathVariable String memberId,
                                                        @RequestBody UpdateScheduleRequest request) {
        return ApiResponse.ok(mealPlan.updateSchedule(member(familyId), memberId, request));
    }

    @GetMapping("/meal-changes")
    public ApiResponse<List<MealChange>> changes(@PathVariable String familyId,
                                                 @RequestParam(required = false) String from,
                                                 @RequestParam(required = false) String to) {
        return ApiResponse.ok(mealPlan.listChanges(member(familyId), from, to));
    }

    @PostMapping("/meal-changes")
    public ApiResponse<MealChangeResult> createChange(@PathVariable String familyId, @RequestBody CreateMealChangeRequest request) {
        return ApiResponse.ok(mealPlan.createChange(member(familyId), request));
    }

    @DeleteMapping("/meal-changes/{changeId}")
    public ApiResponse<Void> deleteChange(@PathVariable String familyId, @PathVariable String changeId) {
        mealPlan.deleteChange(member(familyId), changeId);
        return ApiResponse.ok(null);
    }
}
