package com.apphub.administration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"admin.password=administration-test-password", "admin.origin=http://localhost:5173", "admin.cookie-secure=false"})
@AutoConfigureMockMvc
class AdministrationTest {
    private static final String BASE = "/api/administration/v1";
    private static final String DEPLOYMENT = BASE + "/apps/libreria-punto-aparte/environments/";
    private static final Path DATA = temporaryDirectory();
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired OperationManager manager;
    @MockitoBean ComposeGateway compose;
    private MockHttpSession session;
    private String csrf;

    static Path temporaryDirectory() {
        try { return Files.createTempDirectory("appadministration-test-"); }
        catch (IOException error) { throw new IllegalStateException(error); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("admin.data-dir", DATA::toString);
    }

    @BeforeEach
    void login() throws Exception {
        when(compose.inspect(anyString(), anyString())).thenAnswer(invocation -> new Models.Deployment(
            invocation.getArgument(0), invocation.getArgument(1), "running",
            List.of(new Models.Service("app", "running"), new Models.Service("mysql", "running")), Instant.now(), null));
        MvcResult result = mvc.perform(post(BASE + "/session").header("Origin", "http://localhost:5173")
            .contentType("application/json").content("{\"password\":\"administration-test-password\"}"))
            .andExpect(status().isOk()).andReturn();
        session = (MockHttpSession) result.getRequest().getSession(false);
        csrf = mapper.readTree(result.getResponse().getContentAsString()).path("csrfToken").asText();
    }

    MvcResult create(String environment, String key, String action) throws Exception {
        return mvc.perform(post(DEPLOYMENT + environment + "/operations").session(session)
            .header("Origin", "http://localhost:5173").header("X-CSRF-Token", csrf).header("Idempotency-Key", key)
            .contentType("application/json").content("{\"action\":\"" + action + "\"}")).andReturn();
    }

    Models.Operation awaitFinished(String environment, String id) throws InterruptedException {
        for (int attempt = 0; attempt < 100; attempt++) {
            Models.Operation operation = manager.get(OperationManager.APP_ID, environment, id);
            if (!operation.active()) return operation;
            Thread.sleep(20);
        }
        throw new AssertionError("Operation still active");
    }

    @Test
    void authenticationOriginCsrfAndUnknownPropertiesAreChecked() throws Exception {
        mvc.perform(get(BASE + "/apps")).andExpect(status().isUnauthorized());
        mvc.perform(post(BASE + "/session").header("Origin", "https://other.invalid")
            .contentType("application/json").content("{\"password\":\"administration-test-password\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(DEPLOYMENT + "pre/operations").session(session).header("Origin", "http://localhost:5173")
            .contentType("application/json").content("{\"action\":\"stop\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post(DEPLOYMENT + "pre/operations").session(session).header("Origin", "http://localhost:5173")
            .header("X-CSRF-Token", csrf).contentType("application/json").content("{\"action\":\"stop\",\"command\":\"invalid\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/apps").session(session)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].deployments[0].environment").value("pre"))
            .andExpect(jsonPath("$[0].deployments[1].environment").value("pro"))
            .andExpect(header().string("Cache-Control", "no-store"));
        session.setAttribute("expiresAt", Instant.now().minusSeconds(1));
        mvc.perform(get(BASE + "/session").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void retriesExecuteOnceAndPreAndProAreIndependent() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> { started.countDown(); release.await(5, TimeUnit.SECONDS); return null; })
            .when(compose).run(anyString(), anyString(), eq("stop"));
        String key = UUID.randomUUID().toString();
        try {
            MvcResult first = create("pre", key, "stop");
            assertThat(first.getResponse().getStatus()).isEqualTo(202);
            String id = mapper.readTree(first.getResponse().getContentAsString()).path("id").asText();
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            MvcResult retry = create("pre", key, "stop");
            assertThat(mapper.readTree(retry.getResponse().getContentAsString()).path("id").asText()).isEqualTo(id);
            assertThat(create("pre", key, "shutdown").getResponse().getStatus()).isEqualTo(409);
            assertThat(create("pre", UUID.randomUUID().toString(), "stop").getResponse().getStatus()).isEqualTo(409);
            mvc.perform(get(DEPLOYMENT + "pre").session(session)).andExpect(jsonPath("activeOperationId").value(id));
            mvc.perform(get(DEPLOYMENT + "pro/operations/" + id).session(session)).andExpect(status().isNotFound());
            MvcResult production = create("pro", key, "stop");
            assertThat(production.getResponse().getStatus()).isEqualTo(202);
            String proId = mapper.readTree(production.getResponse().getContentAsString()).path("id").asText();
            release.countDown();
            assertThat(awaitFinished("pre", id).status()).isEqualTo("succeeded");
            assertThat(awaitFinished("pro", proId).status()).isEqualTo("succeeded");
            verify(compose, times(1)).run(OperationManager.APP_ID, "pre", "stop");
            verify(compose, times(1)).run(OperationManager.APP_ID, "pro", "stop");
            assertThat(create("pre", key, "stop").getResponse().getContentAsString()).contains(id);
            assertThat(Files.readString(DATA.resolve("operations.json"))).contains(id, "succeeded");
        } finally { release.countDown(); }
    }

    @Test
    void restartRequiresStartedApplicationAndHealthyMysql() throws Exception {
        when(compose.inspect(anyString(), eq("pre"))).thenReturn(new Models.Deployment(OperationManager.APP_ID, "pre", "stopped",
            List.of(new Models.Service("app", "stopped"), new Models.Service("mysql", "stopped")), Instant.now(), null));
        assertThat(create("pre", UUID.randomUUID().toString(), "restart").getResponse().getStatus()).isEqualTo(409);
        when(compose.inspect(anyString(), eq("pre"))).thenReturn(new Models.Deployment(OperationManager.APP_ID, "pre", "degraded",
            List.of(new Models.Service("app", "unhealthy"), new Models.Service("mysql", "running")), Instant.now(), null));
        MvcResult response = create("pre", UUID.randomUUID().toString(), "restart");
        assertThat(response.getResponse().getStatus()).isEqualTo(202);
        String id = mapper.readTree(response.getResponse().getContentAsString()).path("id").asText();
        assertThat(awaitFinished("pre", id).status()).isEqualTo("succeeded");
    }

    @Test
    void failureIsSanitizedAndUnavailableEnvironmentsAreVisible() throws Exception {
        doThrow(new IOException("sensitive password")).when(compose).run(anyString(), eq("pre"), eq("start"));
        MvcResult result = create("pre", UUID.randomUUID().toString(), "start");
        String id = mapper.readTree(result.getResponse().getContentAsString()).path("id").asText();
        Models.Operation operation = awaitFinished("pre", id);
        assertThat(operation.status()).isEqualTo("failed");
        assertThat(operation.error().detail()).doesNotContain("sensitive");
        when(compose.inspect(anyString(), eq("pre"))).thenThrow(new IOException());
        mvc.perform(get(BASE + "/apps").session(session)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].deployments[0].state").value("unknown"))
            .andExpect(jsonPath("$[0].deployments[1].state").value("running"));
    }

    @Test
    void logoutInvalidatesSessionAndExpiresCookie() throws Exception {
        mvc.perform(delete(BASE + "/session").session(session).header("Origin", "http://localhost:5173").header("X-CSRF-Token", csrf))
            .andExpect(status().isNoContent()).andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Max-Age=0")));
        assertThat(session.isInvalid()).isTrue();
    }
}
