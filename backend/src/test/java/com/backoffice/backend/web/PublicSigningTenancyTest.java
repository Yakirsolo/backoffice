package com.backoffice.backend.web;

import com.backoffice.backend.domain.entity.AppUser;
import com.backoffice.backend.domain.entity.Customer;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.CustomerRepository;
import com.backoffice.backend.domain.repository.TenantRepository;
import com.backoffice.backend.domain.repository.UserRepository;
import com.backoffice.backend.security.JwtService;
import com.backoffice.backend.service.StorageService;
import com.backoffice.backend.tenancy.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static com.backoffice.backend.tenancy.TenantFilteringTest.newCustomer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PublicSigningTenancyTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;
    @MockBean private StorageService storageService;

    private UUID tenantA;
    private String tokenA;
    private String tokenB;
    private Customer customerA;

    @BeforeEach
    void setUp() {
        tenantA = newTenant();
        tokenA = bearerFor(tenantA);
        tokenB = bearerFor(newTenant());
        customerA = TenantContext.callAs(tenantA, () -> customerRepository.save(newCustomer()));
        when(storageService.getObjectSize(anyString())).thenReturn(1234L);
    }

    @Test
    void publicViewWorksWithoutLogin() throws Exception {
        String signingToken = createSignatureRequest(null);
        mvc.perform(get("/api/v1/public/sign/" + signingToken)).andExpect(status().isOk());
    }

    @Test
    void unknownTokenIs404() throws Exception {
        mvc.perform(get("/api/v1/public/sign/nonexistent")).andExpect(status().isNotFound());
    }

    @Test
    void completeWritesInSignersTenant() throws Exception {
        String signingToken = createSignatureRequest(customerA.getId());
        jdbc.update("update signature_requests set storage_key = 'tenants/" + tenantA + "/customers/" + customerA.getId()
                + "/agreements/x.pdf' where customer_id = ?", customerA.getId());

        mvc.perform(post("/api/v1/public/sign/" + signingToken + "/complete")).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select status from signature_requests where customer_id = ?", String.class, customerA.getId()))
                .isEqualTo("signed");
        assertThat(jdbc.queryForList("select tenant_id from documents where customer_id = ?", UUID.class, customerA.getId()))
                .containsExactly(tenantA);
    }

    @Test
    void otherTenantDoesNotSeeIt() throws Exception {
        String signingToken = createSignatureRequest(null);
        mvc.perform(post("/api/v1/public/sign/" + signingToken + "/complete")).andReturn(); // may 400 without upload; irrelevant
        jdbc.update("update signature_requests set status = 'signed', signed_at = now() where tenant_id = ?", tenantA);

        String body = mvc.perform(get("/api/v1/agreements/unlinked").header("Authorization", tokenB))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).isEqualTo("[]");
    }

    private String createSignatureRequest(UUID customerId) throws Exception {
        Map<String, Object> request = new java.util.HashMap<>(Map.of(
                "customerName", "Client", "customerIdNumber", "123", "customerAddress", "Addr",
                "program", "P", "agreementDate", "2026-01-01"));
        if (customerId != null) {
            request.put("customerId", customerId);
        }
        String body = mvc.perform(post("/api/v1/agreements/signature-requests")
                        .header("Authorization", tokenA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request)))
                .andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("token").asText();
    }

    private UUID newTenant() {
        Tenant t = new Tenant();
        t.setName("Test tenant " + UUID.randomUUID());
        return tenantRepository.save(t).getId();
    }

    private String bearerFor(UUID tenantId) {
        AppUser user = new AppUser();
        user.setEmail("user-" + UUID.randomUUID() + "@test.local");
        user.setPasswordHash("x");
        user.setName("Coach");
        user.setTenantId(tenantId);
        user = userRepository.save(user);
        return "Bearer " + jwtService.generateAccessToken(user.getId(), user.getEmail());
    }
}
