package com.backoffice.backend.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The service provider (the coach) named as a party on client agreements. These are personal
 * details, so they live only in server configuration (SERVICE_PROVIDER_* env vars, sourced from
 * SSM in production) and are never committed or compiled into the frontend bundle.
 */
@ConfigurationProperties(prefix = "app.service-provider")
public record ServiceProviderProperties(
        String name,
        String idNumber,
        String address,
        String signatureName
) {
}
