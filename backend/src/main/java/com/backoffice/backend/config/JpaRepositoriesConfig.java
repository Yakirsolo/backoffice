package com.backoffice.backend.config;

import com.backoffice.backend.tenancy.TenantAwareJpaRepository;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@Configuration
@EnableJpaRepositories(basePackages = "com.backoffice.backend.domain.repository",
        repositoryBaseClass = TenantAwareJpaRepository.class)
public class JpaRepositoriesConfig {
}
