package com.backoffice.backend.web;

import com.backoffice.backend.config.ServiceProviderProperties;
import com.backoffice.backend.dto.agreement.ServiceProviderResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.anonymous;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The service provider's details come from server configuration, never from code. Values here are fake. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "app.service-provider.name=Test Provider",
        "app.service-provider.id-number=000000018",
        "app.service-provider.address=1 Example Street, Testville",
        "app.service-provider.signature-name=T. Provider"
})
class ServiceProviderApiTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;

    @Test
    @WithMockUser
    void coachGetsConfiguredProviderDetails() throws Exception {
        mvc.perform(get("/api/v1/agreements/provider"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Test Provider"))
                .andExpect(jsonPath("$.idNumber").value("000000018"))
                .andExpect(jsonPath("$.address").value("1 Example Street, Testville"))
                .andExpect(jsonPath("$.signatureName").value("T. Provider"));
    }

    @Test
    void providerEndpointRequiresLogin() throws Exception {
        mvc.perform(get("/api/v1/agreements/provider").with(anonymous())).andExpect(status().is4xxClientError());
    }

    @Test
    @WithMockUser
    void publicSigningViewCarriesProviderDetails() throws Exception {
        String created = mvc.perform(post("/api/v1/agreements/signature-requests").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\":\"Client\",\"customerIdNumber\":\"1\",\"customerAddress\":\"a\",\"program\":\"P\",\"agreementDate\":\"2026-01-01\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = json.readTree(created).get("token").asText();

        mvc.perform(get("/api/v1/public/sign/" + token).with(anonymous()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider.name").value("Test Provider"))
                .andExpect(jsonPath("$.provider.idNumber").value("000000018"))
                .andExpect(jsonPath("$.provider.address").value("1 Example Street, Testville"));
    }

    @Test
    void unconfiguredValuesBecomeNullNotBlankStrings() {
        ServiceProviderResponse response = ServiceProviderResponse.from(new ServiceProviderProperties("  ", "", null, null));
        assertThat(response.name()).isNull();
        assertThat(response.idNumber()).isNull();
        assertThat(response.address()).isNull();
        assertThat(response.signatureName()).isNull();
    }
}
