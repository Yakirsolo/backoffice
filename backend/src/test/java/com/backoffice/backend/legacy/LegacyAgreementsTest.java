package com.backoffice.backend.legacy;

import com.backoffice.backend.domain.entity.AppUser;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.UserRepository;
import com.backoffice.backend.service.StorageService;
import com.backoffice.backend.tenancy.TwoTenantFixture;
import com.backoffice.backend.tenancy.TwoTenantFixture.TenantData;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** LEGACY agreement feature: tenant #1 (Doreen) keeps everything, every other tenant gets 404. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LegacyAgreementsTest {

    private static final String SIGN_BODY = "{\"customerName\":\"Client\",\"customerIdNumber\":\"1\",\"customerAddress\":\"a\",\"program\":\"P\",\"agreementDate\":\"2026-01-01\"}";

    @Autowired private MockMvc mvc;
    @Autowired private TwoTenantFixture fixture;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @MockBean private StorageService storageService;

    private TenantData one;
    private TenantData other;

    @BeforeEach
    void setUp() {
        one = fixture.createIn(Tenant.FIRST_TENANT_ID);
        other = fixture.create();
    }

    @Test
    void otherTenantGets404OnEveryAgreementEndpoint() throws Exception {
        assertThat(status(HttpMethod.GET, "/agreements/unlinked", null, other)).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/agreements/generate", "{\"customerId\":\"" + other.customerId() + "\"}", other)).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/agreements/signature-requests", SIGN_BODY, other)).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/agreements/unlinked/" + other.unlinkedSignatureRequestId() + "/attach",
                "{\"customerId\":\"" + other.customerId() + "\"}", other)).isEqualTo(404);
        assertThat(status(HttpMethod.DELETE, "/agreements/unlinked/" + other.unlinkedSignatureRequestId(), null, other)).isEqualTo(404);
        assertThat(status(HttpMethod.GET, "/agreements/provider", null, other)).as("future endpoints under the prefix too").isEqualTo(404);
        // nothing was created, attached or deleted for the other tenant
        assertThat(jdbc.queryForObject("select count(*) from signature_requests where tenant_id = ?", Long.class, other.tenantId())).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select customer_id from signature_requests where id = ?", UUID.class, other.unlinkedSignatureRequestId())).isNull();
    }

    @Test
    void otherTenantsSigningLinksAre404OnAllPublicEndpoints() throws Exception {
        String token = "legacy-test-" + UUID.randomUUID();
        jdbc.update("update signature_requests set token_hash = ?, status = 'pending', signed_at = null where id = ?",
                sha256(token), other.unlinkedSignatureRequestId());
        assertThat(status(HttpMethod.GET, "/public/sign/" + token, null, null)).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/public/sign/" + token + "/upload-url", null, null)).isEqualTo(404);
        assertThat(status(HttpMethod.POST, "/public/sign/" + token + "/complete", null, null)).isEqualTo(404);
        assertThat(jdbc.queryForObject("select status from signature_requests where id = ?", String.class, other.unlinkedSignatureRequestId()))
                .isEqualTo("pending");
    }

    @Test
    void firstTenantKeepsEveryAgreementFeature() throws Exception {
        assertThat(status(HttpMethod.GET, "/agreements/unlinked", null, one)).isEqualTo(200);
        assertThat(status(HttpMethod.POST, "/agreements/generate", "{\"customerId\":\"" + one.customerId() + "\"}", one)).isEqualTo(200);
        String created = mvc.perform(request(HttpMethod.POST, "/api/v1/agreements/signature-requests")
                .header("Authorization", one.bearerToken()).contentType(MediaType.APPLICATION_JSON).content(SIGN_BODY))
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(created, "$.token");
        assertThat(status(HttpMethod.GET, "/public/sign/" + token, null, null)).as("Doreen's public signing link").isEqualTo(200);
        assertThat(status(HttpMethod.POST, "/agreements/unlinked/" + one.unlinkedSignatureRequestId() + "/attach",
                "{\"customerId\":\"" + one.customerId() + "\"}", one)).isBetween(200, 204);
    }

    @Test
    void loginReportsTheLegacyFlag() throws Exception {
        assertThat(loginFlag(Tenant.FIRST_TENANT_ID)).isTrue();
        assertThat(loginFlag(other.tenantId())).isFalse();
    }

    private boolean loginFlag(UUID tenantId) throws Exception {
        AppUser user = new AppUser();
        user.setEmail("legacy-" + UUID.randomUUID() + "@test.local");
        user.setPasswordHash(passwordEncoder.encode("longEnoughPass1"));
        user.setName("Coach");
        user.setTenantId(tenantId);
        userRepository.save(user);
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"longEnoughPass1\"}"))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.user.legacyAgreements");
    }

    private int status(HttpMethod method, String path, String body, TenantData as) throws Exception {
        var builder = request(method, "/api/v1" + path);
        if (as != null) {
            builder.header("Authorization", as.bearerToken());
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andReturn().getResponse().getStatus();
    }

    private static String sha256(String token) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    }
}
