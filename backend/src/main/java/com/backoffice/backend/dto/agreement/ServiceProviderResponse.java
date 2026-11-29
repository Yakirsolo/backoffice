package com.backoffice.backend.dto.agreement;

import com.backoffice.backend.config.ServiceProviderProperties;
import org.springframework.util.StringUtils;

/** Blank/unset values are sent as null so the agreement shows a placeholder, never a stray value. */
public record ServiceProviderResponse(String name, String idNumber, String address, String signatureName) {

    public static ServiceProviderResponse from(ServiceProviderProperties p) {
        return new ServiceProviderResponse(clean(p.name()), clean(p.idNumber()), clean(p.address()), clean(p.signatureName()));
    }

    private static String clean(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
