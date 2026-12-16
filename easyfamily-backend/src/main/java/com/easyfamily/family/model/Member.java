package com.easyfamily.family.model;

/** A row of family_membership. userId is null for members without the app. */
public record Member(
        String memberId,
        String familyId,
        String userId,
        String displayName,
        String relation,
        String ageBand,
        String phone,
        String role,
        String status,
        String weekdayMeals,
        String weekendMeals
) {
    public static final String ROLE_HEAD = "HEAD";
    public static final String ROLE_MEMBER = "MEMBER";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_LEFT = "LEFT";
    public static final String STATUS_REMOVED = "REMOVED";

    public boolean isHead() {
        return ROLE_HEAD.equals(role);
    }

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }
}
