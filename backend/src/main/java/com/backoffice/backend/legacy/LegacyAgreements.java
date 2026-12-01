package com.backoffice.backend.legacy;

import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.exception.NotFoundException;
import com.backoffice.backend.tenancy.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.UUID;

/**
 * LEGACY - Doreen-only agreement generation and digital signing (tenant #1).
 *
 * Agreement generation is not a platform capability: it exists only for the first tenant and is
 * planned for removal. Every other tenant gets 404 from all agreement endpoints (this interceptor,
 * registered on /api/v1/agreements/**) and from public signing links (SigningTenantLookup).
 *
 * To remove the feature: delete this class and its registration in WebMvcConfig, AgreementController,
 * PublicSigningController, SigningTenantLookup, SignatureRequestService (+ entity/repository/DTOs and
 * a migration dropping signature_requests), and the frontend features/agreement, features/signing and
 * shared/components/agreement-document folders plus the `legacyAgreements` checks.
 */
@Component
public class LegacyAgreements implements HandlerInterceptor {

    public static boolean isEnabledFor(UUID tenantId) {
        return Tenant.FIRST_TENANT_ID.equals(tenantId);
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
        if (!isEnabledFor(TenantContext.current())) {
            throw new NotFoundException("Not found");
        }
        return true;
    }
}
