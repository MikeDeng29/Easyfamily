package com.easyfamily.menu.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.menu.dto.MenuDtos.AddMenuItemRequest;
import com.easyfamily.menu.dto.MenuDtos.AdjustRequest;
import com.easyfamily.menu.dto.MenuDtos.AdjustResult;
import com.easyfamily.menu.dto.MenuDtos.DeleteResult;
import com.easyfamily.menu.dto.MenuDtos.DishDetail;
import com.easyfamily.menu.dto.MenuDtos.GenerateRequest;
import com.easyfamily.menu.dto.MenuDtos.MenuItem;
import com.easyfamily.menu.dto.MenuDtos.PreferenceRequest;
import com.easyfamily.menu.dto.MenuDtos.WeeklyMenuResponse;
import com.easyfamily.menu.service.MenuService;
import com.easyfamily.security.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * The family's shared weekly menu. Logged-in members and bound iPads (device token
 * + X-Acting-Member for likes and adds) both use these endpoints.
 */
@RestController
@RequestMapping("/api/v1/menu")
public class MenuController {

    private static final String ACTING = FamilyAccessService.ACTING_MEMBER_HEADER;

    private final MenuService menuService;
    private final FamilyAccessService access;

    public MenuController(MenuService menuService, FamilyAccessService access) {
        this.menuService = menuService;
        this.access = access;
    }

    private FamilyContext actor(String familyId, String acting, boolean requireActing) {
        return access.currentActor(familyId, acting, requireActing);
    }

    /** {@code weekOf} is any date in the week (yyyy-MM-dd); omitted = this week (Asia/Shanghai). */
    @GetMapping("/weekly")
    public ApiResponse<WeeklyMenuResponse> getWeeklyMenu(@RequestParam(required = false) String weekOf,
                                                         @RequestParam(required = false) String familyId,
                                                         @RequestHeader(value = ACTING, required = false) String acting) {
        return ApiResponse.ok(menuService.getWeeklyMenu(actor(familyId, acting, false), weekOf));
    }

    @PostMapping("/weekly/generate")
    public ApiResponse<WeeklyMenuResponse> generate(@RequestBody(required = false) GenerateRequest request) {
        String familyId = request == null ? null : request.familyId();
        return ApiResponse.ok(menuService.generateNow(actor(familyId, null, false), request == null ? null : request.weekOf()));
    }

    @PostMapping("/items")
    public ApiResponse<MenuItem> addItem(@Valid @RequestBody AddMenuItemRequest request,
                                         @RequestHeader(value = ACTING, required = false) String acting) {
        return ApiResponse.ok(menuService.addManualItem(actor(request.familyId(), acting, true), request));
    }

    @DeleteMapping("/items/{itemId}")
    public ApiResponse<DeleteResult> deleteItem(@PathVariable String itemId, @RequestParam(required = false) String familyId) {
        return ApiResponse.ok(menuService.deleteItem(actor(familyId, null, false), itemId));
    }

    @PostMapping("/items/{itemId}/restore")
    public ApiResponse<MenuItem> restoreItem(@PathVariable String itemId, @RequestParam(required = false) String familyId) {
        return ApiResponse.ok(menuService.restoreItem(actor(familyId, null, false), itemId));
    }

    @PostMapping("/items/{itemId}/swap")
    public ApiResponse<MenuItem> swap(@PathVariable String itemId, @RequestParam(required = false) String familyId) {
        return ApiResponse.ok(menuService.swap(actor(familyId, null, false), itemId));
    }

    @PostMapping("/items/{itemId}/swap/undo")
    public ApiResponse<MenuItem> undoSwap(@PathVariable String itemId, @RequestParam(required = false) String familyId) {
        return ApiResponse.ok(menuService.undoSwap(actor(familyId, null, false), itemId));
    }

    @GetMapping("/items/{itemId}/detail")
    public ApiResponse<DishDetail> detail(@PathVariable String itemId, @RequestParam(required = false) String familyId,
                                          @RequestHeader(value = ACTING, required = false) String acting) {
        return ApiResponse.ok(menuService.detail(actor(familyId, acting, false), itemId));
    }

    @PutMapping("/items/{itemId}/like")
    public ApiResponse<MenuItem> like(@PathVariable String itemId, @RequestParam(required = false) String familyId,
                                      @RequestHeader(value = ACTING, required = false) String acting) {
        return ApiResponse.ok(menuService.like(actor(familyId, acting, true), itemId, true));
    }

    @DeleteMapping("/items/{itemId}/like")
    public ApiResponse<MenuItem> unlike(@PathVariable String itemId, @RequestParam(required = false) String familyId,
                                        @RequestHeader(value = ACTING, required = false) String acting) {
        return ApiResponse.ok(menuService.like(actor(familyId, acting, true), itemId, false));
    }

    @PostMapping("/meals/adjust")
    public ApiResponse<AdjustResult> adjust(@RequestBody AdjustRequest request) {
        return ApiResponse.ok(menuService.adjustMeal(actor(request.familyId(), null, false), request.date(), request.mealType()));
    }

    @DeleteMapping("/adjustments/{adjustmentId}")
    public ApiResponse<Void> undoAdjustment(@PathVariable String adjustmentId, @RequestParam(required = false) String familyId) {
        menuService.undoAdjustment(actor(familyId, null, false), adjustmentId);
        return ApiResponse.ok(null);
    }

    /** Old endpoint: long-term taste signal only (+1 weight, once a day). */
    @PostMapping("/preference")
    public ApiResponse<Void> markPreference(@RequestBody PreferenceRequest request) {
        menuService.incrementDishWeight(AuthContext.currentUser().userId(), request.dishName());
        return ApiResponse.ok(null);
    }
}
