package com.backoffice.backend.dto.platform;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateTenantRequest(
        @NotBlank String tenantName,
        @NotBlank String userName,
        @NotBlank @Email String email,
        @NotNull @Size(min = 12) String password
) {
}
