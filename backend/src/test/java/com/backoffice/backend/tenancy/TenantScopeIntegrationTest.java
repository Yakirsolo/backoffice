package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.Customer;
import com.backoffice.backend.domain.repository.CustomerRepository;
import com.backoffice.backend.exception.NotFoundException;
import com.backoffice.backend.tenancy.TwoTenantFixture.TenantData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Tenant scope vs. transactions, sessions and request boundaries. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TenantScopeIntegrationTest {

    @Autowired private TwoTenantFixture fixture;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private EntityManager entityManager;
    @Autowired private TransactionTemplate tx;
    @Autowired private MockMvc mvc;

    private TenantData a;
    private TenantData b;

    @BeforeEach
    void setUp() {
        a = fixture.create();
        b = fixture.create();
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void switchingTenantInsideAnOpenTransactionIsRefused() {
        assertThatThrownBy(() -> TenantContext.runAs(a.tenantId(), () -> tx.executeWithoutResult(s ->
                TenantContext.runAs(b.tenantId(), () -> customerRepository.findAll()))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void findByIdOfAnotherTenantIsEmptyAndLeavesTheTransactionUsable() {
        UUID saved = TenantContext.callAs(a.tenantId(), () -> tx.execute(s -> {
            assertThat(customerRepository.findById(b.customerId())).isEmpty();
            Customer c = TenantFilteringTest.newCustomer();
            return customerRepository.save(c).getId();
        }));
        assertThat(TenantContext.callAs(a.tenantId(), () -> customerRepository.findById(saved))).isPresent();
    }

    @Test
    void guardChecksTheSessionsTenantNotTheThreads() {
        // Direct EntityManager.find bypasses the filtered findById; the load guard is the backstop.
        assertThatThrownBy(() -> TenantContext.runAs(a.tenantId(), () -> tx.executeWithoutResult(s ->
                entityManager.find(Customer.class, b.customerId()))))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void swallowingAGuardRejectionCannotCommitPartialWork() {
        UUID attempted = UUID.randomUUID();
        assertThatThrownBy(() -> TenantContext.runAs(a.tenantId(), () -> tx.executeWithoutResult(s -> {
            Customer c = TenantFilteringTest.newCustomer();
            c.setName("partial-" + attempted);
            customerRepository.save(c);
            try {
                entityManager.find(Customer.class, b.customerId());
            } catch (NotFoundException ignored) {
                // a buggy caller carrying on after the rejection
            }
        }))).isInstanceOf(UnexpectedRollbackException.class);

        assertThat(TenantContext.callAsRoot(() -> customerRepository.findAll()))
                .noneMatch(c -> c.getName().equals("partial-" + attempted));
    }

    @Test
    void noTenantScopeRemainsOnTheThreadAfterARequest() throws Exception {
        mvc.perform(get("/api/v1/customers").header("Authorization", a.bearerToken())).andExpect(status().isOk());
        assertThat(TenantContext.current()).isEqualTo(TenantContext.NO_TENANT);
    }
}
