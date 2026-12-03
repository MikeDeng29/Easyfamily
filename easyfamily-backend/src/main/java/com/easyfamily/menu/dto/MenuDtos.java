package com.easyfamily.menu.dto;

import jakarta.validation.constraints.NotBlank;

import java.util.List;

public final class MenuDtos {

    private MenuDtos() {}

    /** The one shared menu every member of a family sees for a given week. */
    public record WeeklyMenuResponse(
            String familyId,         // family head's userId
            String weekOf,           // ISO week start date (Monday): "2026-07-06"
            String city,             // city used for generation
            List<DayMenu> days,      // always 7 days, Monday through Sunday
            String seasonTip,        // seasonal cooking tip ("" until generated)
            boolean generated        // true once the auto-generated menu exists for this week
    ) {}

    public record DayMenu(
            String date,             // "2026-07-06"
            String dayLabel,         // "周一"
            String breakfast,        // dish names for the meal joined with "；" (kept for older clients)
            String lunch,
            String dinner,
            List<String> keyVegetables,  // 2-3 seasonal vegetables highlighted for this day
            List<MenuItem> items         // every dish for the day, auto and manual
    ) {}

    public record MenuItem(
            String itemId,
            String date,             // "2026-07-06"
            String mealType,         // BREAKFAST | LUNCH | DINNER
            String dishName,
            String source,           // AUTO | MANUAL
            String createdBy,        // userId of the member who added it; null for AUTO
            String createdAt         // ISO-8601 local time, Asia/Shanghai
    ) {}

    public record AddMenuItemRequest(
            @NotBlank String date,       // "yyyy-MM-dd"
            @NotBlank String mealType,   // BREAKFAST | LUNCH | DINNER (case-insensitive)
            @NotBlank String dishName
    ) {}

    public record PreferenceRequest(String dishName) {}

    /** Shape the LLM is asked to return; stored as AUTO items. */
    public record GeneratedMenu(String weekOf, String city, List<GeneratedDay> days, String seasonTip) {}

    public record GeneratedDay(String date, String dayLabel, String breakfast, String lunch, String dinner,
                               List<String> keyVegetables) {}
}
