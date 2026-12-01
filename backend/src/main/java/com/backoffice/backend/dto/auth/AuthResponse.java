package com.backoffice.backend.dto.auth;

import java.util.UUID;

public record AuthResponse(
        String accessToken,
        long expiresInSeconds,
        UserSummary user
) {
    /** legacyAgreements: whether the Doreen-only agreement feature is shown (LEGACY, see LegacyAgreements). */
    public record UserSummary(UUID id, String email, String name, String role, boolean legacyAgreements) {
    }
}
