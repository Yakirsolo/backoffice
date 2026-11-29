package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.Customer;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.CustomerRepository;
import com.backoffice.backend.domain.repository.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class TenantLoadGuardTest {

    @Autowired private TenantRepository tenantRepository;
    @Autowired private CustomerRepository customerRepository;

    private UUID tenantA;
    private UUID tenantB;
    private Customer cB;

    @BeforeEach
    void setUp() {
        tenantA = newTenant();
        tenantB = newTenant();
        cB = TenantContext.callAs(tenantB, () -> customerRepository.save(TenantFilteringTest.newCustomer()));
    }

    @Test
    void findByIdOfOtherTenantIsEmpty() {
        assertThat(TenantContext.callAs(tenantA, () -> customerRepository.findById(cB.getId()))).isEmpty();
    }

    @Test
    void findByIdOfOwnTenantWorks() {
        assertThat(TenantContext.callAs(tenantB, () -> customerRepository.findById(cB.getId()))).isPresent();
    }

    @Test
    void deleteByIdOfOtherTenantLeavesRow() {
        TenantContext.runAs(tenantA, () -> customerRepository.deleteById(cB.getId())); // another tenant's id: a no-op
        assertThat(TenantContext.callAs(tenantB, () -> customerRepository.findById(cB.getId()))).isPresent();
    }

    @Test
    void rootCanLoadAnyById() {
        assertThat(TenantContext.callAsRoot(() -> customerRepository.findById(cB.getId()))).isPresent();
    }

    private UUID newTenant() {
        Tenant t = new Tenant();
        t.setName("Test tenant " + UUID.randomUUID());
        return tenantRepository.save(t).getId();
    }
}
