package com.easyfamily.family.model;

/**
 * Who is acting on which family. For a logged-in user: userId set, member = their
 * membership. For a shared device: deviceId set, member = the "我是谁" member
 * (may be null when the device only reads).
 */
public record FamilyContext(
        String familyId,
        String familyName,
        String userId,
        String deviceId,
        Member member
) {
    public boolean isDevice() {
        return deviceId != null;
    }

    public String memberId() {
        return member == null ? null : member.memberId();
    }

    public boolean isHead() {
        return !isDevice() && member != null && member.isHead();
    }
}
