package com.backoffice.backend.config;

import com.backoffice.backend.legacy.LegacyAgreements;
import com.backoffice.backend.tenancy.CustomerOwnershipInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final CustomerOwnershipInterceptor customerOwnershipInterceptor;
    private final LegacyAgreements legacyAgreements;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(customerOwnershipInterceptor).addPathPatterns("/api/v1/customers/*/**");
        // LEGACY: agreement endpoints exist only for tenant #1 (Doreen); see LegacyAgreements.
        registry.addInterceptor(legacyAgreements).addPathPatterns("/api/v1/agreements/**");
    }
}
