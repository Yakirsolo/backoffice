package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.Customer;
import com.backoffice.backend.domain.entity.CustomerStatus;
import com.backoffice.backend.domain.entity.LeadSource;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.CustomerRepository;
import com.backoffice.backend.domain.repository.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
public class TenantFilteringTest {

    @Autowired private TenantRepository tenantRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private JdbcTemplate jdbc;

    private UUID tenantA;
    private UUID tenantB;
    private Customer cA;
    private Customer cB;

    @BeforeEach
    void setUp() {
        tenantA = newTenant();
        tenantB = newTenant();
        cA = TenantContext.callAs(tenantA, () -> customerRepository.save(newCustomer()));
        cB = TenantContext.callAs(tenantB, () -> customerRepository.save(newCustomer()));
    }

    @Test
    void queriesSeeOnlyCurrentTenant() {
        TenantContext.runAs(tenantA, () -> {
            assertThat(customerRepository.findAll()).extracting(Customer::getId).containsExactly(cA.getId());
            assertThat(customerRepository.findByStatus(CustomerStatus.active)).extracting(Customer::getId).containsExactly(cA.getId());
        });
    }

    @Test
    void insertStampsCurrentTenant() {
        UUID stored = jdbc.queryForObject("select tenant_id from customers where id = ?", UUID.class, cA.getId());
        assertThat(stored).isEqualTo(tenantA);
    }

    @Test
    void noScopeSeesNothingAndCannotInsert() {
        assertThat(customerRepository.findAll()).isEmpty();
        assertThatThrownBy(() -> customerRepository.save(newCustomer())).isInstanceOf(RuntimeException.class);
    }

    @Test
    void rootSeesAllTenants() {
        assertThat(TenantContext.callAsRoot(() -> customerRepository.findAll()))
                .extracting(Customer::getId).contains(cA.getId(), cB.getId());
    }

    private UUID newTenant() {
        Tenant t = new Tenant();
        t.setName("Test tenant " + UUID.randomUUID());
        return tenantRepository.save(t).getId();
    }

    public static Customer newCustomer() {
        Customer c = new Customer();
        c.setName("Client " + UUID.randomUUID());
        c.setSource(LeadSource.instagram);
        c.setStatus(CustomerStatus.active);
        c.setProgram("P");
        c.setStartDate(LocalDate.of(2026, 1, 1));
        c.setStartWeight(new BigDecimal("80"));
        c.setTargetWeight(new BigDecimal("70"));
        c.setCurrentWeight(new BigDecimal("78"));
        return c;
    }
}
