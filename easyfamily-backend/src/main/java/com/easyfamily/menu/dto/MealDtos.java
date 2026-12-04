package com.easyfamily.menu.dto;

import java.util.List;

/** Meal settings: who eats at home (schedule + one-off changes) and 饮食偏好. */
public final class MealDtos {

    private MealDtos() {}

    public record MealFlags(boolean breakfast, boolean lunch, boolean dinner) {}

    public record MemberSchedule(String memberId, String displayName, boolean canEdit, MealFlags weekday, MealFlags weekend) {}

    public record ScheduleResponse(List<MemberSchedule> members) {}

    public record UpdateScheduleRequest(MealFlags weekday, MealFlags weekend) {}

    public record CreateMealChangeRequest(
            String type,            // AWAY | HOME | GUESTS
            String memberId,
            Integer guestCount,
            String startDate,
            String endDate,
            List<String> meals,
            String note
    ) {}

    public record MealChange(
            String changeId,
            String type,
            String memberId,
            String memberName,
            Integer guestCount,
            String startDate,
            String endDate,
            List<String> meals,
            String note,
            String createdByMemberId,
            String createdByName,
            boolean canDelete
    ) {}

    public record AffectedMeal(String date, String mealType, int headcount, int targetDishCount, int currentDishCount) {}

    public record MealChangeResult(MealChange change, List<AffectedMeal> affectedMeals) {}

    public record MenuPreferences(String city, List<String> cuisines, String suggestedCity, boolean canEdit) {}

    public record UpdateMenuPreferencesRequest(String city, List<String> cuisines) {}
}
