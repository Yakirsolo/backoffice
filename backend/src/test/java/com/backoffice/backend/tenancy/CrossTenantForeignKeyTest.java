package com.backoffice.backend.tenancy;

import com.backoffice.backend.tenancy.TwoTenantFixture.TenantData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Database-level guarantee (V13): a child row can only reference a parent in the same tenant,
 * whatever the application code does. These inserts bypass the app entirely.
 */
@SpringBootTest
@ActiveProfiles("test")
class CrossTenantForeignKeyTest {

    @Autowired private TwoTenantFixture fixture;
    @Autowired private JdbcTemplate jdbc;

    private TenantData a;
    private TenantData b;

    @BeforeEach
    void setUp() {
        a = fixture.create();
        b = fixture.create();
    }

    @Test
    void childRowsCannotReferenceAnotherTenantsCustomer() {
        UUID bCustomer = b.customerId();
        UUID t = a.tenantId();
        rejected("insert into payments (customer_id, amount, date, status, tenant_id) values (?, 1, '2026-01-01', 'paid', ?)", bCustomer, t);
        rejected("insert into meetings (customer_id, date, time, type, tenant_id) values (?, '2026-01-01', '10:00', 'x', ?)", bCustomer, t);
        rejected("insert into progress_measurements (customer_id, date, weight, tenant_id) values (?, '2026-01-01', 70, ?)", bCustomer, t);
        rejected("insert into photos (customer_id, type, storage_key, date, tenant_id) values (?, 'before', 'k', '2026-01-01', ?)", bCustomer, t);
        rejected("insert into documents (customer_id, type, name, storage_key, date, tenant_id) values (?, 'other', 'n', 'k', '2026-01-01', ?)", bCustomer, t);
        rejected("insert into timeline_events (customer_id, type, date, tenant_id) values (?, 'customer_created', '2026-01-01', ?)", bCustomer, t);
        rejected("insert into signature_requests (customer_id, token_hash, customer_name, customer_id_number, customer_address, program, agreement_date, tenant_id) "
                + "values (?, ?, 'n', '1', 'a', 'p', '2026-01-01', ?)", bCustomer, "fk-" + UUID.randomUUID(), t);
    }

    @Test
    void photoCannotLinkToAnotherTenantsMeasurement() {
        rejected("update photos set measurement_id = ? where id = ?", b.measurementId(), a.photoId());
    }

    @Test
    void signatureRequestCannotLinkToAnotherTenantsDocument() {
        rejected("update signature_requests set document_id = ? where id = ?", b.documentId(), a.unlinkedSignatureRequestId());
    }

    @Test
    void rowCannotMoveToAnotherTenantAwayFromItsParent() {
        rejected("update payments set tenant_id = ? where id = ?", b.tenantId(), a.paymentId());
    }

    @Test
    void sameTenantLinksStillWork() {
        jdbc.update("update photos set measurement_id = ? where id = ?", a.measurementId(), a.photoId());
        // Deleting the measurement still unlinks the photo (on delete set null) without tripping the tenant FK.
        jdbc.update("delete from progress_measurements where id = ?", a.measurementId());
        assertThat(jdbc.queryForObject("select measurement_id from photos where id = ?", UUID.class, a.photoId())).isNull();
        // Deleting a customer still cascades to its children.
        jdbc.update("delete from customers where id = ?", a.customerId());
        assertThat(jdbc.queryForObject("select count(*) from payments where customer_id = ?", Long.class, a.customerId())).isZero();
    }

    private void rejected(String sql, Object... args) {
        assertThatThrownBy(() -> jdbc.update(sql, args)).as(sql).isInstanceOf(DataIntegrityViolationException.class);
    }
}
