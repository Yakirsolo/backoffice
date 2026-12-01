package com.backoffice.backend.tenancy;

import com.backoffice.backend.domain.entity.*;
import com.backoffice.backend.domain.repository.*;
import com.backoffice.backend.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

/** Builds one tenant with a logged-in user and one row of every tenant-owned type. */
@Component
@RequiredArgsConstructor
public class TwoTenantFixture {

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final CustomerRepository customerRepository;
    private final PaymentRepository paymentRepository;
    private final MeetingRepository meetingRepository;
    private final ProgressMeasurementRepository measurementRepository;
    private final PhotoRepository photoRepository;
    private final DocumentRepository documentRepository;
    private final ExpenseRepository expenseRepository;
    private final TodoRepository todoRepository;
    private final SignatureRequestRepository signatureRequestRepository;
    private final JwtService jwtService;

    public record TenantData(UUID tenantId, String bearerToken, UUID customerId, String customerName, UUID paymentId,
                             UUID meetingId, LocalDate meetingDate, UUID measurementId, UUID photoId, UUID documentId,
                             UUID expenseId, UUID todoId, UUID unlinkedSignatureRequestId) {
    }

    public TenantData create() {
        Tenant tenant = new Tenant();
        tenant.setName("Fixture " + UUID.randomUUID());
        return createIn(tenantRepository.save(tenant).getId());
    }

    /** Same data set inside an existing tenant, e.g. Tenant.FIRST_TENANT_ID for the legacy agreement feature. */
    public TenantData createIn(UUID tenantId) {

        AppUser user = new AppUser();
        user.setEmail("fixture-" + UUID.randomUUID() + "@test.local");
        user.setPasswordHash("x");
        user.setName("Coach");
        user.setTenantId(tenantId);
        user = userRepository.save(user);
        String bearer = "Bearer " + jwtService.generateAccessToken(user.getId(), user.getEmail());

        return TenantContext.callAs(tenantId, () -> {
            Customer customer = customerRepository.save(TenantFilteringTest.newCustomer());
            UUID cid = customer.getId();

            Payment payment = new Payment();
            payment.setCustomerId(cid);
            payment.setAmount(new BigDecimal("500.00"));
            payment.setDate(LocalDate.of(2026, 1, 5));
            payment.setStatus(PaymentStatus.pending);

            Meeting meeting = new Meeting();
            meeting.setCustomerId(cid);
            meeting.setDate(LocalDate.of(2026, 1, 10));
            meeting.setTime(LocalTime.of(10, 0));
            meeting.setType("פגישה");

            ProgressMeasurement measurement = new ProgressMeasurement();
            measurement.setCustomerId(cid);
            measurement.setDate(LocalDate.of(2026, 1, 3));
            measurement.setWeight(new BigDecimal("79"));

            Photo photo = new Photo();
            photo.setCustomerId(cid);
            photo.setType(PhotoType.before);
            photo.setStorageKey("tenants/" + tenantId + "/customers/" + cid + "/photos/p.jpg");
            photo.setDate(LocalDate.of(2026, 1, 3));

            CustomerDocument document = new CustomerDocument();
            document.setCustomerId(cid);
            document.setType(DocumentType.other);
            document.setName("doc");
            document.setStorageKey("tenants/" + tenantId + "/customers/" + cid + "/documents/d.pdf");
            document.setDate(LocalDate.of(2026, 1, 3));

            Expense expense = new Expense();
            expense.setAmount(new BigDecimal("10"));
            expense.setDate(LocalDate.of(2026, 1, 3));
            expense.setCategory(ExpenseCategory.other);
            expense.setDescription("expense");

            Todo todo = new Todo();
            todo.setText("todo");

            SignatureRequest unlinked = new SignatureRequest();
            unlinked.setTokenHash("fixture-" + UUID.randomUUID());
            unlinked.setStatus(SignatureRequestStatus.signed);
            unlinked.setSignedAt(Instant.now());
            unlinked.setCustomerName("Lead");
            unlinked.setCustomerIdNumber("1");
            unlinked.setCustomerAddress("a");
            unlinked.setProgram("P");
            unlinked.setAgreementDate(LocalDate.of(2026, 1, 1));
            unlinked.setStorageKey("tenants/" + tenantId + "/leads/x/agreements/a.pdf");
            unlinked.setContentType("application/pdf"); // a signed request always carries these (set on completion)
            unlinked.setSizeBytes(1234L);

            return new TenantData(tenantId, bearer, cid, customer.getName(),
                    paymentRepository.save(payment).getId(),
                    meetingRepository.save(meeting).getId(), meeting.getDate(),
                    measurementRepository.save(measurement).getId(),
                    photoRepository.save(photo).getId(),
                    documentRepository.save(document).getId(),
                    expenseRepository.save(expense).getId(),
                    todoRepository.save(todo).getId(),
                    signatureRequestRepository.save(unlinked).getId());
        });
    }
}
