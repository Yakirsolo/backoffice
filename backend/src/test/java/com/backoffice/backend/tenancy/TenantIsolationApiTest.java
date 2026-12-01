package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.repository.*;
import com.backoffice.backend.service.StorageService;
import com.backoffice.backend.tenancy.TwoTenantFixture.TenantData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Tenant A's token against tenant B's data, on every endpoint. Any failure here is a real
 * cross-tenant leak: fix the owning code (resolver, load guard, interceptor), never the test.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TenantIsolationApiTest {

    private static final String API = "/api/v1";
    private static final String PAYMENT = "{\"amount\":100,\"date\":\"2026-02-01\",\"status\":\"paid\"}";
    private static final String MEASUREMENT = "{\"date\":\"2026-02-01\",\"weight\":70}";
    private static final String EXPENSE = "{\"amount\":5,\"date\":\"2026-02-01\",\"category\":\"other\",\"description\":\"hacked\"}";

    @Autowired private MockMvc mvc;
    @Autowired private TwoTenantFixture fixture;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private MeetingRepository meetingRepository;
    @Autowired private ProgressMeasurementRepository measurementRepository;
    @Autowired private PhotoRepository photoRepository;
    @Autowired private DocumentRepository documentRepository;
    @Autowired private ExpenseRepository expenseRepository;
    @Autowired private TodoRepository todoRepository;
    @Autowired private SignatureRequestRepository signatureRequestRepository;
    @MockBean private StorageService storageService;

    private TenantData a;
    private TenantData b;

    @BeforeEach
    void setUp() {
        a = fixture.create();
        b = fixture.create();
        // Storage itself isn't configured in tests, but the ownership checks on client-supplied keys must be real.
        org.mockito.Mockito.doCallRealMethod().when(storageService).tenantPrefix();
        org.mockito.Mockito.doCallRealMethod().when(storageService).requireOwnedCustomerKey(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.doCallRealMethod().when(storageService).requireOwnedTenantKey(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void everyChildCreateOrUploadUnderAnotherTenantsCustomerIsNotFound() throws Exception {
        String c = "/customers/" + b.customerId();
        String upload = "{\"fileName\":\"x.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":10}";
        expect404(HttpMethod.POST, c + "/meetings", "{\"date\":\"2026-03-01\",\"time\":\"10:00\",\"type\":\"x\"}");
        expect404(HttpMethod.POST, c + "/photos/upload-url", "{\"fileName\":\"x.jpg\",\"contentType\":\"image/jpeg\"}");
        expect404(HttpMethod.POST, c + "/photos", "{\"storageKey\":\"k\",\"type\":\"progress\",\"date\":\"2026-02-01\"}");
        expect404(HttpMethod.POST, c + "/documents/upload-url", upload);
        expect404(HttpMethod.POST, c + "/documents", "{\"storageKey\":\"k\",\"type\":\"other\",\"name\":\"n\",\"date\":\"2026-03-01\","
                + "\"contentType\":\"application/pdf\",\"sizeBytes\":10}");
        assertBUnchanged();
        assertThat(jdbc.queryForObject("select count(*) from meetings where customer_id = ?", Long.class, b.customerId())).isEqualTo(1L);
    }

    @Test
    void anotherTenantsStorageKeyIsRejected() throws Exception {
        String foreignKey = "tenants/" + b.tenantId() + "/customers/" + a.customerId() + "/documents/x.pdf";
        MvcResult doc = call(HttpMethod.POST, "/customers/" + a.customerId() + "/documents", "{\"storageKey\":\"" + foreignKey
                + "\",\"type\":\"other\",\"name\":\"n\",\"date\":\"2026-03-01\",\"contentType\":\"application/pdf\",\"sizeBytes\":10}", a);
        assertThat(doc.getResponse().getStatus()).isEqualTo(400);

        MvcResult photo = call(HttpMethod.POST, "/customers/" + a.customerId() + "/photos",
                "{\"storageKey\":\"tenants/" + b.tenantId() + "/customers/" + a.customerId() + "/photos/x.jpg\",\"type\":\"progress\",\"date\":\"2026-03-01\"}", a);
        assertThat(photo.getResponse().getStatus()).isEqualTo(400);

        MvcResult expense = call(HttpMethod.POST, "/expenses", "{\"amount\":5,\"date\":\"2026-02-01\",\"category\":\"other\",\"description\":\"d\","
                + "\"receiptStorageKey\":\"tenants/" + b.tenantId() + "/expenses/receipts/r.pdf\",\"receiptContentType\":\"application/pdf\",\"receiptSizeBytes\":10}", a);
        assertThat(expense.getResponse().getStatus()).isEqualTo(400);
        assertThat(jdbc.queryForObject("select count(*) from documents where storage_key = ?", Long.class, foreignKey)).isZero();
    }

    @Test
    void injectedTenantOrAdminFieldsInBodiesAreIgnored() throws Exception {
        String customer = "{\"name\":\"Injected\",\"program\":\"P\",\"price\":500,\"billingIntervalValue\":1,\"billingIntervalUnit\":\"month\","
                + "\"startDate\":\"2026-02-01\",\"source\":\"instagram\",\"startWeight\":80,\"targetWeight\":70,\"tenantId\":\"" + b.tenantId() + "\"}";
        MvcResult created = call(HttpMethod.POST, "/customers", customer, a);
        UUID id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
        assertThat(tenantOf("customers", id)).isEqualTo(a.tenantId());

        call(HttpMethod.PATCH, "/me", "{\"name\":\"Coach\",\"tenantId\":\"" + b.tenantId() + "\",\"platformAdmin\":true,\"email\":\"evil@x.test\"}", a);
        UUID userId = jdbc.queryForObject("select id from users where tenant_id = ? order by created_at limit 1", UUID.class, a.tenantId());
        assertThat(jdbc.queryForObject("select tenant_id from users where id = ?", UUID.class, userId)).isEqualTo(a.tenantId());
        assertThat(jdbc.queryForObject("select platform_admin from users where id = ?", Boolean.class, userId)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from users where email = 'evil@x.test'", Long.class)).isZero();
        assertThat(call(HttpMethod.POST, "/platform/tenants", "{\"tenantName\":\"x\",\"userName\":\"x\",\"email\":\"" + UUID.randomUUID()
                + "@x.test\",\"password\":\"longEnoughPass1\"}", a).getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void signingLinkActsInItsOwnTenantEvenWhenAnotherCoachIsLoggedIn() throws Exception {
        TenantData one = fixture.createIn(com.backoffice.backend.domain.entity.Tenant.FIRST_TENANT_ID);
        MvcResult created = call(HttpMethod.POST, "/agreements/signature-requests", "{\"customerName\":\"Signer\",\"customerIdNumber\":\"1\","
                + "\"customerAddress\":\"a\",\"program\":\"P\",\"agreementDate\":\"2026-01-01\"}", one);
        String token = com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.token");
        MvcResult view = call(HttpMethod.GET, "/public/sign/" + token, null, b); // B's bearer token attached
        assertThat(view.getResponse().getStatus()).isEqualTo(200);
        assertThat(view.getResponse().getContentAsString()).contains("Signer");
        String bUnlinked = call(HttpMethod.GET, "/agreements/unlinked", null, b).getResponse().getContentAsString();
        assertThat(bUnlinked).doesNotContain("Signer");
    }

    @Test
    void listsContainOnlyOwnRows() throws Exception {
        for (String path : List.of("/customers", "/payments", "/meetings", "/expenses", "/todos", "/agreements/unlinked", "/dashboard")) {
            String body = call(HttpMethod.GET, path, null, a).getResponse().getContentAsString();
            assertThat(body).as(path).doesNotContain(allIds(b));
        }
        assertThat(call(HttpMethod.GET, "/customers", null, a).getResponse().getContentAsString()).contains(a.customerId().toString());
        assertThat(call(HttpMethod.GET, "/expenses", null, a).getResponse().getContentAsString()).contains(a.expenseId().toString());
    }

    @Test
    void otherTenantsCustomerIsNotFound() throws Exception {
        String c = "/customers/" + b.customerId();
        expect404(HttpMethod.GET, c, null);
        expect404(HttpMethod.PATCH, c, "{\"name\":\"hacked\"}");
        expect404(HttpMethod.DELETE, c, null);
        for (String child : List.of("payments", "meetings", "measurements", "photos", "documents", "timeline")) {
            expect404(HttpMethod.GET, c + "/" + child, null);
        }
        expect404(HttpMethod.POST, c + "/payments", PAYMENT);
        expect404(HttpMethod.POST, c + "/measurements", MEASUREMENT);
        assertBUnchanged();
    }

    @Test
    void mixedIdsAreNotFound() throws Exception {
        String c = "/customers/" + a.customerId();
        expect404(HttpMethod.PATCH, c + "/payments/" + b.paymentId(), PAYMENT);
        expect404(HttpMethod.PATCH, c + "/meetings/" + b.meetingId(), "{\"notes\":\"hacked\"}");
        expect404(HttpMethod.DELETE, c + "/meetings/" + b.meetingId(), null);
        expect404(HttpMethod.PATCH, c + "/measurements/" + b.measurementId(), MEASUREMENT);
        expect404(HttpMethod.DELETE, c + "/measurements/" + b.measurementId(), null);
        expect404(HttpMethod.DELETE, c + "/photos/" + b.photoId(), null);
        expect404(HttpMethod.DELETE, c + "/documents/" + b.documentId(), null);
        assertBUnchanged();
    }

    @Test
    void otherTenantsTopLevelRowsAreNotFound() throws Exception {
        expect404(HttpMethod.PATCH, "/expenses/" + b.expenseId(), EXPENSE);
        expect404(HttpMethod.DELETE, "/expenses/" + b.expenseId(), null);
        expect404(HttpMethod.DELETE, "/todos/" + b.todoId(), null);
        expect404(HttpMethod.POST, "/agreements/unlinked/" + b.unlinkedSignatureRequestId() + "/attach", "{\"customerId\":\"" + a.customerId() + "\"}");
        expect404(HttpMethod.DELETE, "/agreements/unlinked/" + b.unlinkedSignatureRequestId(), null);
        TenantData one = fixture.createIn(com.backoffice.backend.domain.entity.Tenant.FIRST_TENANT_ID);
        assertThat(call(HttpMethod.POST, "/agreements/unlinked/" + one.unlinkedSignatureRequestId() + "/attach",
                "{\"customerId\":\"" + b.customerId() + "\"}", one).getResponse().getStatus()).isEqualTo(404);
        assertThat(call(HttpMethod.POST, "/agreements/signature-requests", "{\"customerId\":\"" + b.customerId() + "\",\"customerName\":\"X\","
                + "\"customerIdNumber\":\"1\",\"customerAddress\":\"a\",\"program\":\"P\",\"agreementDate\":\"2026-01-01\"}", one)
                .getResponse().getStatus()).isEqualTo(404);
        assertThat(jdbc.queryForObject("select count(*) from signature_requests where customer_id = ?", Long.class, b.customerId())).isZero();
        assertBUnchanged();
    }

    @Test
    void photoCannotBeLinkedToAnotherTenantsOrCustomersMeasurement() throws Exception {
        String photos = "/customers/" + a.customerId() + "/photos";
        expect404(HttpMethod.POST, photos, photoBody(a, a.customerId(), b.measurementId()));

        UUID otherCustomerOfA = TenantContext.callAs(a.tenantId(), () -> customerRepository.save(TenantFilteringTest.newCustomer()).getId());
        expect404(HttpMethod.POST, "/customers/" + otherCustomerOfA + "/photos", photoBody(a, otherCustomerOfA, a.measurementId()));

        assertThat(jdbc.queryForObject("select count(*) from photos where measurement_id in (?, ?)", Long.class,
                a.measurementId(), b.measurementId())).isZero();

        MvcResult ok = call(HttpMethod.POST, photos, photoBody(a, a.customerId(), a.measurementId()), a);
        assertThat(ok.getResponse().getStatus()).isBetween(200, 201);
        assertBUnchanged();
    }

    @Test
    void agreementGenerationForAnotherTenantsCustomerIsNotFound() throws Exception {
        expect404(HttpMethod.POST, "/agreements/generate", "{\"customerId\":\"" + b.customerId() + "\"}");
    }

    private static String photoBody(TenantData owner, UUID customerId, UUID measurementId) {
        return "{\"storageKey\":\"tenants/" + owner.tenantId() + "/customers/" + customerId + "/photos/x.jpg\",\"type\":\"progress\",\"date\":\"2026-02-01\",\"measurementId\":\"" + measurementId + "\"}";
    }

    @Test
    void createsAreStampedWithCallersTenant() throws Exception {
        String customer = "{\"name\":\"New\",\"program\":\"P\",\"price\":500,\"billingIntervalValue\":1,\"billingIntervalUnit\":\"month\","
                + "\"startDate\":\"2026-02-01\",\"source\":\"instagram\",\"startWeight\":80,\"targetWeight\":70}";
        MvcResult created = call(HttpMethod.POST, "/customers", customer, a);
        assertThat(created.getResponse().getStatus()).isBetween(200, 201);
        UUID newId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.id"));
        assertThat(tenantOf("customers", newId)).isEqualTo(a.tenantId());
        assertThat(jdbc.queryForList("select tenant_id from timeline_events where customer_id = ?", UUID.class, newId))
                .isNotEmpty().allMatch(a.tenantId()::equals);
    }

    @Test
    void meetingScheduledAfterCommitKeepsCallersTenant() throws Exception {
        MvcResult done = call(HttpMethod.PATCH, "/customers/" + a.customerId() + "/meetings/" + a.meetingId(), "{\"completed\":true}", a);
        assertThat(done.getResponse().getStatus()).isEqualTo(200);
        List<UUID> tenants = jdbc.queryForList("select tenant_id from meetings where customer_id = ?", UUID.class, a.customerId());
        assertThat(tenants).hasSizeGreaterThanOrEqualTo(2).allMatch(a.tenantId()::equals);
    }

    @Test
    void existingLegacyReceiptKeyCanBeResentOnUpdate() throws Exception {
        jdbc.update("update expenses set receipt_storage_key = 'expenses/receipts/legacy.pdf', receipt_content_type = 'application/pdf' where id = ?", a.expenseId());
        String body = "{\"amount\":5,\"date\":\"2026-02-01\",\"category\":\"other\",\"description\":\"edited\","
                + "\"receiptStorageKey\":\"expenses/receipts/legacy.pdf\",\"receiptContentType\":\"application/pdf\",\"receiptSizeBytes\":10}";
        assertThat(call(HttpMethod.PATCH, "/expenses/" + a.expenseId(), body, a).getResponse().getStatus()).isEqualTo(200);
    }

    private void assertBUnchanged() {
        TenantContext.runAs(b.tenantId(), () -> {
            assertThat(customerRepository.findById(b.customerId())).get().extracting("name").isEqualTo(b.customerName());
            assertThat(paymentRepository.findById(b.paymentId())).get().extracting("amount").isEqualTo(new BigDecimal("500.00"));
            assertThat(meetingRepository.findById(b.meetingId())).get().extracting("date").isEqualTo(b.meetingDate());
            assertThat(meetingRepository.findById(b.meetingId())).get().extracting("notes").isNull();
            assertThat(measurementRepository.findById(b.measurementId())).isPresent();
            assertThat(photoRepository.findById(b.photoId())).isPresent();
            assertThat(documentRepository.findById(b.documentId())).isPresent();
            assertThat(expenseRepository.findById(b.expenseId())).get().extracting("description").isEqualTo("expense");
            assertThat(todoRepository.findById(b.todoId())).isPresent();
            assertThat(signatureRequestRepository.findById(b.unlinkedSignatureRequestId())).get().extracting("customerId").isNull();
        });
        assertThat(jdbc.queryForObject("select count(*) from payments where customer_id = ?", Long.class, b.customerId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from progress_measurements where customer_id = ?", Long.class, b.customerId())).isEqualTo(1L);
    }

    private void expect404(HttpMethod method, String path, String body) throws Exception {
        assertThat(call(method, path, body, a).getResponse().getStatus()).as(method + " " + path).isEqualTo(404);
    }

    private MvcResult call(HttpMethod method, String path, String body, TenantData as) throws Exception {
        var builder = request(method, API + path).header("Authorization", as.bearerToken());
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andReturn();
    }

    private UUID tenantOf(String table, UUID id) {
        return jdbc.queryForObject("select tenant_id from " + table + " where id = ?", UUID.class, id);
    }

    private static String[] allIds(TenantData t) {
        return java.util.stream.Stream.of(t.customerId(), t.paymentId(), t.meetingId(), t.measurementId(), t.photoId(),
                t.documentId(), t.expenseId(), t.todoId(), t.unlinkedSignatureRequestId()).map(UUID::toString).toArray(String[]::new);
    }
}
