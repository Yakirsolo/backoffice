package com.backoffice.backend.web;

import com.backoffice.backend.domain.entity.AppUser;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.TenantRepository;
import com.backoffice.backend.domain.repository.UserRepository;
import com.backoffice.backend.security.JwtService;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PlatformTenantApiTest {

    private static final String URL = "/api/v1/platform/tenants";

    @Autowired private MockMvc mvc;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;

    @Test
    void nonPlatformUserForbidden() throws Exception {
        mvc.perform(post(URL).header("Authorization", bearer(false)).contentType(MediaType.APPLICATION_JSON)
                        .content(body(newEmail(), "longEnoughPass1")))
                .andExpect(status().isForbidden());
    }

    @Test
    void platformAdminCreatesTenantAndOwnerCanLogIn() throws Exception {
        String email = newEmail();
        mvc.perform(post(URL).header("Authorization", bearer(true)).contentType(MediaType.APPLICATION_JSON)
                        .content(body(email, "longEnoughPass1")))
                .andExpect(status().isCreated());

        String login = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"longEnoughPass1\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String accessToken = JsonPath.read(login, "$.accessToken");

        mvc.perform(get("/api/v1/customers").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
    }

    @Test
    void duplicateEmailConflict() throws Exception {
        String email = newEmail();
        String admin = bearer(true);
        mvc.perform(post(URL).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(body(email, "longEnoughPass1"))).andExpect(status().isCreated());
        mvc.perform(post(URL).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(body(email, "longEnoughPass1"))).andExpect(status().isConflict());
    }

    @Test
    void shortPasswordRejected() throws Exception {
        mvc.perform(post(URL).header("Authorization", bearer(true)).contentType(MediaType.APPLICATION_JSON)
                        .content(body(newEmail(), "elevenchars")))
                .andExpect(status().isBadRequest());
    }

    private String body(String email, String password) {
        return "{\"tenantName\":\"New Coaching\",\"userName\":\"Coach\",\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    private static String newEmail() {
        return "new-" + UUID.randomUUID() + "@test.local";
    }

    private String bearer(boolean platformAdmin) {
        Tenant tenant = new Tenant();
        tenant.setName("Caller " + UUID.randomUUID());
        AppUser user = new AppUser();
        user.setEmail(newEmail());
        user.setPasswordHash("x");
        user.setName("Caller");
        user.setTenantId(tenantRepository.save(tenant).getId());
        user.setPlatformAdmin(platformAdmin);
        user = userRepository.save(user);
        return "Bearer " + jwtService.generateAccessToken(user.getId(), user.getEmail());
    }
}
