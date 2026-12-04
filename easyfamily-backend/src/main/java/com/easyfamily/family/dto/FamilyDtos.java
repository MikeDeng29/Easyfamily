package com.easyfamily.family.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.util.List;

public final class FamilyDtos {

    private FamilyDtos() {
    }

    // ------------------------------------------------ legacy /api/v1/family/members

    public record FamilyMemberItem(
            String memberId,
            String name,
            String phone,
            String relation
    ) {
    }

    public record FamilyMemberCreateRequest(
            @NotBlank String name,
            @Pattern(regexp = "^1\\d{10}$", message = "invalid mainland phone format")
            String phone,
            @NotBlank String relation
    ) {
    }

    public record FamilyMemberUpdateRequest(
            @NotBlank String name,
            @Pattern(regexp = "^1\\d{10}$", message = "invalid mainland phone format")
            String phone,
            @NotBlank String relation
    ) {
    }

    // ------------------------------------------------------------- families

    public record FamilySummary(
            String familyId,
            String name,
            String myRole,
            String myMemberId,
            boolean isDefault,
            String headName,
            int memberCount,
            int pendingCount
    ) {
    }

    public record FamilyDetail(
            String familyId,
            String name,
            String myRole,
            String myMemberId,
            boolean isDefault,
            List<FamilyMember> members
    ) {
    }

    public record FamilyMember(
            String memberId,
            String displayName,
            String relation,
            String ageBand,
            String role,
            String status,
            boolean hasApp,
            boolean isMe,
            String phoneMasked
    ) {
    }

    public record CreateFamilyRequest(String name) {
    }

    public record SetDefaultFamilyRequest(@NotBlank String familyId) {
    }

    public record RenameFamilyRequest(String name) {
    }

    public record TransferHeadRequest(@NotBlank String memberId) {
    }

    public record AddMemberRequest(
            String displayName,
            String relation,
            String ageBand,
            String phone,
            Boolean guardianConsent
    ) {
    }

    public record UpdateMemberRequest(
            String displayName,
            String relation,
            String ageBand,
            String phone
    ) {
    }

    // -------------------------------------------------------------- invites

    public record CreateInviteRequest(
            String memberId,
            String displayName,
            String relation,
            String ageBand,
            String phone,
            Boolean guardianConsent
    ) {
    }

    public record Invite(
            String code,
            String inviteUrl,
            String familyId,
            String familyName,
            String memberId,
            String displayName,
            String inviterName,
            String phoneMasked,
            String status,
            String expiresAt
    ) {
    }

    public record InvitePreview(
            String familyName,
            String inviterName,
            String displayName,
            String status,
            String expiresAt
    ) {
    }

    public record AcceptInviteRequest(Boolean setDefault) {
    }

    // ----------------------------------------------------------------- diet

    public record Diet(List<String> avoid, List<String> allergies, boolean consented) {
    }

    public record UpdateDietRequest(List<String> avoid, List<String> allergies, Boolean consent) {
    }

    // -------------------------------------------------------------- devices

    public record PairingRequest(String deviceName) {
    }

    public record PairingStart(String pairingCode, String pollSecret, String qrPayload, String expiresAt) {
    }

    public record PairingStatus(String status, String deviceToken, String familyId, String familyName) {
    }

    public record BindDeviceRequest(@NotBlank String pairingCode) {
    }

    public record Device(String deviceId, String deviceName, String boundAt, String boundByName, String lastSeenAt) {
    }

    public record DeviceMember(String memberId, String displayName, String ageBand) {
    }

    public record DeviceMe(String deviceId, String deviceName, String familyId, String familyName,
                           List<DeviceMember> members) {
    }
}
