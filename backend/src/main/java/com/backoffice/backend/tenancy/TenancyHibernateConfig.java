package com.backoffice.backend.tenancy;

import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TenancyHibernateConfig {

    @Bean
    public HibernatePropertiesCustomizer tenantResolverCustomizer() {
        return props -> props.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, new TenantIdentifierResolver());
    }

    /** Registers the by-id tenant check once the EntityManagerFactory exists. */
    @Configuration
    static class LoadGuardRegistration {

        private final EntityManagerFactory entityManagerFactory;

        LoadGuardRegistration(EntityManagerFactory entityManagerFactory) {
            this.entityManagerFactory = entityManagerFactory;
        }

        @PostConstruct
        void register() {
            entityManagerFactory.unwrap(SessionFactoryImplementor.class)
                    .getServiceRegistry()
                    .getService(EventListenerRegistry.class)
                    .appendListeners(EventType.POST_LOAD, new TenantLoadGuard());
        }
    }
}
