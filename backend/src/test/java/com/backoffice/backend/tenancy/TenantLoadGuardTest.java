package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.Customer;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.CustomerRepository;
import com.backoffice.backend.domain.repository.TenantRepository;
import com.backoffice.backend.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void findByIdOfOtherTenantThrowsNotFound() {
        assertThatThrownBy(() -> TenantContext.callAs(tenantA, () -> customerRepository.findById(cB.getId())))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void findByIdOfOwnTenantWorks() {
        assertThat(TenantContext.callAs(tenantB, () -> customerRepository.findById(cB.getId()))).isPresent();
    }

    @Test
    void deleteByIdOfOtherTenantLeavesRow() {
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> customerRepository.deleteById(cB.getId())))
                .isInstanceOf(NotFoundException.class);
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
