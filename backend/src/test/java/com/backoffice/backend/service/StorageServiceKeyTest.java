package com.backoffice.backend.service;

import com.backoffice.backend.config.StorageProperties;
import com.backoffice.backend.exception.ApiException;
import com.backoffice.backend.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageServiceKeyTest {

    private final StorageService storage = new StorageService(new StorageProperties("r2", "", "auto", "", "", "", 10));
    private final UUID tenantA = UUID.randomUUID();
    private final UUID tenantB = UUID.randomUUID();
    private final UUID customer = UUID.randomUUID();

    @Test
    void customerKeyIsTenantPrefixed() {
        String key = TenantContext.callAs(tenantA, () -> storage.buildKey(customer, "photos", "a b.jpg"));
        assertThat(key).startsWith("tenants/" + tenantA + "/customers/" + customer + "/photos/").endsWith("-a_b.jpg");
    }

    @Test
    void businessKeyIsTenantPrefixed() {
        String key = TenantContext.callAs(tenantA, () -> storage.buildKey("expenses/receipts", "r.pdf"));
        assertThat(key).startsWith("tenants/" + tenantA + "/expenses/receipts/");
    }

    @Test
    void ownCustomerKeyAccepted() {
        String key = TenantContext.callAs(tenantA, () -> storage.buildKey(customer, "photos", "x.jpg"));
        assertThatCode(() -> TenantContext.runAs(tenantA, () -> storage.requireOwnedCustomerKey(key, customer)))
                .doesNotThrowAnyException();
    }

    @Test
    void foreignTenantKeyRejected() {
        String foreign = "tenants/" + tenantB + "/customers/" + customer + "/photos/x";
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> storage.requireOwnedCustomerKey(foreign, customer)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void otherCustomerKeyRejected() {
        String otherCustomer = "tenants/" + tenantA + "/customers/" + UUID.randomUUID() + "/photos/x";
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> storage.requireOwnedCustomerKey(otherCustomer, customer)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void legacyKeyRejectedOnConfirm() {
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> storage.requireOwnedCustomerKey("customers/" + customer + "/photos/x", customer)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void tenantKeyCheck() {
        assertThatCode(() -> TenantContext.runAs(tenantA, () -> storage.requireOwnedTenantKey("tenants/" + tenantA + "/expenses/receipts/x")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> TenantContext.runAs(tenantA, () -> storage.requireOwnedTenantKey("tenants/" + tenantB + "/expenses/receipts/x")))
                .isInstanceOf(ApiException.class);
    }
}
