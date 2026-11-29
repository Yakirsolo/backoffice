package com.backoffice.backend.service;

import com.backoffice.backend.domain.entity.AppUser;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.entity.UserRole;
import com.backoffice.backend.domain.repository.TenantRepository;
import com.backoffice.backend.domain.repository.UserRepository;
import com.backoffice.backend.dto.platform.CreateTenantRequest;
import com.backoffice.backend.dto.platform.TenantCreatedResponse;
import com.backoffice.backend.exception.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates a new coaching business with its first user. Platform-admin only (see SecurityConfig). */
@Service
@RequiredArgsConstructor
public class TenantService {

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public TenantCreatedResponse createTenantWithOwner(CreateTenantRequest request) {
        if (userRepository.existsByEmail(request.email())) {
            throw new ApiException(HttpStatus.CONFLICT, "Email already in use");
        }
        Tenant tenant = new Tenant();
        tenant.setName(request.tenantName());
        tenant = tenantRepository.save(tenant);

        AppUser user = new AppUser();
        user.setTenantId(tenant.getId());
        user.setEmail(request.email());
        user.setName(request.userName());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRole(UserRole.ADMIN);
        user.setPlatformAdmin(false);
        try {
            // Flush now so a concurrent request that slipped past existsByEmail hits the unique constraint here,
            // inside this method: it becomes a 409 and the whole transaction (incl. the new tenant) rolls back.
            user = userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "Email already in use");
        }

        return new TenantCreatedResponse(tenant.getId(), user.getId());
    }
}
