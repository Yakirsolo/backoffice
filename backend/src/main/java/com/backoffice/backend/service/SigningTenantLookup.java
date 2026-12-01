package com.backoffice.backend.service;

import com.backoffice.backend.domain.entity.SignatureRequest;
import com.backoffice.backend.domain.repository.SignatureRequestRepository;
import com.backoffice.backend.exception.NotFoundException;
import com.backoffice.backend.legacy.LegacyAgreements;
import com.backoffice.backend.tenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Finds which tenant a public signing link belongs to. The signer isn't logged in, so this is
 * the one lookup that bypasses tenant filtering (root scope) - safe because the token hash is
 * unique and unguessable. Deliberately not @Transactional: the Hibernate session's tenant is
 * fixed when a transaction opens, so this must run before the signer's transaction starts.
 */
@Service
@RequiredArgsConstructor
public class SigningTenantLookup {

    private final SignatureRequestRepository signatureRequestRepository;

    public UUID tenantForToken(String token) {
        return TenantContext.callAsRoot(() -> signatureRequestRepository.findByTokenHash(SignatureRequestService.hash(token)))
                .map(SignatureRequest::getTenantId)
                .filter(LegacyAgreements::isEnabledFor) // LEGACY: signing links only work for tenant #1 (Doreen)
                .orElseThrow(() -> new NotFoundException("Signing link not found"));
    }
}
