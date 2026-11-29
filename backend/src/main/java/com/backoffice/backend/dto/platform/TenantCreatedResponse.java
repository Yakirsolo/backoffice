package com.backoffice.backend.dto.platform;

import java.util.UUID;

public record TenantCreatedResponse(UUID tenantId, UUID userId) {
}
