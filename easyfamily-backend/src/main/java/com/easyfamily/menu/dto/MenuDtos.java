package com.easyfamily.menu.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

public final class MenuDtos {

    private MenuDtos() {}

    /** The one shared menu every member of a family sees for a given week. */
    public record WeeklyMenuResponse(
            String familyId,             // opaque family id ("F…"); null for guest city menus
            String familyName,
            String weekOf,               // Monday of the week
            String city,
            List<String> cuisines,
            String status,               // GENERATED | NOT_GENERATED | FAILED
            boolean generated,           // kept for older clients: status == GENERATED
            String scheduledGenerateAt,  // the Sunday 15:00 before this week
            boolean canGenerateNow,
            String seasonTip,
            List<DayMenu> days           // always 7 days, Monday through Sunday
    ) {}

    public record DayMenu(
            String date,
            String dayLabel,
            String breakfast,            // dish names joined with "；" (older clients)
            String lunch,
            String dinner,
            List<String> keyVegetables,
            List<MenuItem> items,        // every dish of the day (older clients)
            List<MealView> meals         // BREAKFAST, LUNCH, DINNER
    ) {}

    public record MealView(
            String mealType,
            int headcount,
            int targetDishCount,
            boolean isPast,
            List<MenuItem> items,
            Adjustment adjustment
    ) {}

    public record Adjustment(String adjustmentId, int headcount, List<String> addedItemIds) {}

    public record MemberRef(String memberId, String displayName) {}

    public record MenuItem(
            String itemId,
            String date,
            String mealType,
            String dishName,
            String category,             // MEAT | VEG | SOUP | STAPLE | OTHER; null for MANUAL
            Integer cookMinutes,
            String reason,
            String source,               // AUTO | MANUAL
            String createdBy,            // userId of who added it (older clients); null for AUTO / device
            MemberRef addedBy,
            String createdAt,
            int likeCount,
            boolean likedByMe,
            List<MemberRef> likedBy,
            boolean canSwap,
            boolean canDelete,
            String previousDishName,
            List<String> similarInWeek   // only filled in the add-dish response
    ) {}

    public record AddMenuItemRequest(
            @NotBlank String date,
            @NotBlank String mealType,
            @NotBlank String dishName,
            String familyId
    ) {}

    public record GenerateRequest(String weekOf, String familyId) {}

    public record AdjustRequest(String date, String mealType, String familyId) {}

    public record AdjustResult(String adjustmentId, int headcount, List<MenuItem> addedItems) {}

    public record DeleteResult(String undoToken, String undoExpiresAt) {}

    public record Ingredient(String name, String quantity) {}

    public record DishDetail(MenuItem item, int servings, List<Ingredient> ingredients, List<String> steps) {}

    public record PreferenceRequest(String dishName) {}
}
