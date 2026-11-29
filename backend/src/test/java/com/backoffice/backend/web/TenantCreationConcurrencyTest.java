package com.backoffice.backend.web;

import com.backoffice.backend.domain.entity.AppUser;
import com.backoffice.backend.domain.entity.Tenant;
import com.backoffice.backend.domain.repository.TenantRepository;
import com.backoffice.backend.domain.repository.UserRepository;
import com.backoffice.backend.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TenantCreationConcurrencyTest {

    private static final String URL = "/api/v1/platform/tenants";

    @Autowired private MockMvc mvc;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private JwtService jwtService;
    @Autowired private JdbcTemplate jdbc;
    @SpyBean private UserRepository userRepository;

    private String admin;

    @BeforeEach
    void setUp() {
        reset(userRepository);
        Tenant tenant = new Tenant();
        tenant.setName("Caller " + UUID.randomUUID());
        AppUser user = new AppUser();
        user.setEmail("caller-" + UUID.randomUUID() + "@test.local");
        user.setPasswordHash("x");
        user.setName("Caller");
        user.setTenantId(tenantRepository.save(tenant).getId());
        user.setPlatformAdmin(true);
        user = userRepository.save(user);
        admin = "Bearer " + jwtService.generateAccessToken(user.getId(), user.getEmail());
    }

    @Test
    void concurrentCreatesWithTheSameEmailYieldOne201AndOnly409s() throws Exception {
        String email = "race-" + UUID.randomUUID() + "@test.local";
        String tenantName = "Race " + UUID.randomUUID();
        int callers = 10;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<Integer>> calls = java.util.stream.IntStream.range(0, callers).<Callable<Integer>>mapToObj(i -> () -> {
                start.await();
                return mvc.perform(post(URL).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                        .content(body(tenantName, email))).andReturn().getResponse().getStatus();
            }).toList();
            List<Future<Integer>> futures = calls.stream().map(pool::submit).toList();
            start.countDown();
            List<Integer> statuses = new java.util.ArrayList<>();
            for (Future<Integer> f : futures) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsOnly(201, 409);
            assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("select count(*) from users where email = ?", Long.class, email)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from tenants where name = ?", Long.class, tenantName))
                .as("losing requests must not leave orphan tenants").isEqualTo(1L);
    }

    @Test
    void insertCollisionAfterThePreCheckIsA409NotA500() throws Exception {
        String email = "collide-" + UUID.randomUUID() + "@test.local";
        String tenantName = "Collide " + UUID.randomUUID();
        assertThat(mvc.perform(post(URL).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(body("First " + tenantName, email))).andReturn().getResponse().getStatus()).isEqualTo(201);

        // Simulate the race: the pre-check says "free", but the row is already there.
        doReturn(false).when(userRepository).existsByEmail(anyString());

        assertThat(mvc.perform(post(URL).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(body(tenantName, email))).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(jdbc.queryForObject("select count(*) from tenants where name = ?", Long.class, tenantName)).isZero();
    }

    private static String body(String tenantName, String email) {
        return "{\"tenantName\":\"" + tenantName + "\",\"userName\":\"Coach\",\"email\":\"" + email + "\",\"password\":\"longEnoughPass1\"}";
    }
}
