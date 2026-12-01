package com.backoffice.backend.web;

import com.backoffice.backend.dto.signature.SignatureRequestPublicResponse;
import com.backoffice.backend.dto.storage.UploadUrlResponse;
import com.backoffice.backend.service.SignatureRequestService;
import com.backoffice.backend.service.SigningTenantLookup;
import com.backoffice.backend.tenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

// LEGACY - Doreen-only (tenant #1) agreement feature, planned for removal; guarded by legacy.LegacyAgreements.
@RestController
@RequestMapping("/api/v1/public/sign")
@RequiredArgsConstructor
public class PublicSigningController {

    private final SignatureRequestService signatureRequestService;
    private final SigningTenantLookup signingTenantLookup;

    @GetMapping("/{token}")
    public SignatureRequestPublicResponse view(@PathVariable String token) {
        return TenantContext.callAs(signingTenantLookup.tenantForToken(token), () -> signatureRequestService.getPublicView(token));
    }

    @PostMapping("/{token}/upload-url")
    public UploadUrlResponse createUploadUrl(@PathVariable String token) {
        return TenantContext.callAs(signingTenantLookup.tenantForToken(token), () -> signatureRequestService.createUploadUrl(token));
    }

    @PostMapping("/{token}/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@PathVariable String token) {
        TenantContext.runAs(signingTenantLookup.tenantForToken(token), () -> signatureRequestService.complete(token));
    }
}
