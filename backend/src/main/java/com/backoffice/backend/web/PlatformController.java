package com.backoffice.backend.web;

import com.backoffice.backend.dto.platform.CreateTenantRequest;
import com.backoffice.backend.dto.platform.TenantCreatedResponse;
import com.backoffice.backend.service.TenantService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Platform administration (across tenants). Access restricted to ROLE_PLATFORM_ADMIN in SecurityConfig. */
@RestController
@RequestMapping("/api/v1/platform")
@RequiredArgsConstructor
public class PlatformController {

    private final TenantService tenantService;

    @PostMapping("/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantCreatedResponse createTenant(@Valid @RequestBody CreateTenantRequest request) {
        return tenantService.createTenantWithOwner(request);
    }
}
