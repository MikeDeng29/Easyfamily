package com.easyfamily.menu.controller;

import com.easyfamily.common.api.ApiResponse;
import com.easyfamily.menu.dto.MenuDtos.AddMenuItemRequest;
import com.easyfamily.menu.dto.MenuDtos.MenuItem;
import com.easyfamily.menu.dto.MenuDtos.PreferenceRequest;
import com.easyfamily.menu.dto.MenuDtos.WeeklyMenuResponse;
import com.easyfamily.menu.service.MenuService;
import com.easyfamily.security.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/menu")
public class MenuController {

    private final MenuService menuService;

    public MenuController(MenuService menuService) {
        this.menuService = menuService;
    }

    /**
     * The family's shared menu for a week. {@code weekOf} is any date in the
     * week (yyyy-MM-dd); omitted = current week (Asia/Shanghai).
     */
    @GetMapping("/weekly")
    public ApiResponse<WeeklyMenuResponse> getWeeklyMenu(@RequestParam(required = false) String weekOf) {
        var current = AuthContext.currentUser();
        return ApiResponse.ok(menuService.getWeeklyMenu(current.userId(), current.phone(), weekOf));
    }

    /** Adds a dish to the family's shared menu. Visible to every family member. */
    @PostMapping("/items")
    public ApiResponse<MenuItem> addItem(@Valid @RequestBody AddMenuItemRequest request) {
        var current = AuthContext.currentUser();
        return ApiResponse.ok(menuService.addManualItem(current.userId(), current.phone(), request));
    }

    /** Removes a manually added dish from the family's shared menu. */
    @DeleteMapping("/items/{itemId}")
    public ApiResponse<Void> deleteItem(@PathVariable String itemId) {
        var current = AuthContext.currentUser();
        menuService.deleteManualItem(current.userId(), current.phone(), itemId);
        return ApiResponse.ok(null);
    }

    /** Records that the current user likes a dish; increments its weight by 1. */
    @PostMapping("/preference")
    public ApiResponse<Void> markPreference(@RequestBody PreferenceRequest request) {
        var current = AuthContext.currentUser();
        menuService.incrementDishWeight(current.userId(), request.dishName());
        return ApiResponse.ok(null);
    }
}
