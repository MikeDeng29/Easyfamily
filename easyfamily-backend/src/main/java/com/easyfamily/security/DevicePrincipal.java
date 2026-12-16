package com.easyfamily.security;

/** A shared device (e.g. the kitchen iPad) bound to one family. Not a user. */
public record DevicePrincipal(String deviceId, String familyId) {
}
