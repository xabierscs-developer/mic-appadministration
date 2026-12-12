package com.apphub.administration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Contexto compartido: perfil test (FakeRuntime), SQLite temporal y MockMvc. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTestBase {
    protected static final String BASE = "/api/administration/v1";
    protected static final String ORIGIN = "http://localhost:5173";
    protected static final String PASSWORD = "long-enough-password-1";
    private static final Path DATA = temporaryDirectory();

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper mapper;

    public record Login(MockHttpSession session, String csrf, String username) {}

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("appadministration-test-");
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) { registry.add("admin.data-dir", DATA::toString); }

    protected Login login(String username, String password) throws Exception {
        MvcResult result = mvc.perform(post(BASE + "/session").header("Origin", ORIGIN).contentType("application/json")
            .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}")
            .with(request -> { request.setRemoteAddr("10.1." + (Math.abs(username.hashCode()) % 200) + ".1"); return request; }))
            .andExpect(status().isOk()).andReturn();
        return new Login((MockHttpSession) result.getRequest().getSession(false), json(result).path("csrfToken").asText(), username);
    }

    protected Login admin() throws Exception { return login("admin", "administration-test-password"); }

    protected Login userWithRole(String name, String role) throws Exception {
        Login admin = admin();
        MvcResult result = mvc.perform(write(post(BASE + "/users"), admin).contentType("application/json")
            .content("{\"username\":\"" + name + "\",\"password\":\"" + PASSWORD + "\",\"role\":\"" + role + "\"}")).andReturn();
        if (result.getResponse().getStatus() != 201 && result.getResponse().getStatus() != 409) {
            throw new AssertionError("No se pudo crear el usuario: " + result.getResponse().getContentAsString());
        }
        return login(name, PASSWORD);
    }

    protected MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder builder, Login login) {
        return builder.session(login.session()).header("Origin", ORIGIN).header("X-CSRF-Token", login.csrf());
    }

    protected MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder builder, Login login, String key) {
        return write(builder, login).header("Idempotency-Key", key);
    }

    protected MockHttpServletRequestBuilder read(MockHttpServletRequestBuilder builder, Login login) { return builder.session(login.session()); }

    protected JsonNode json(MvcResult result) throws Exception { return mapper.readTree(result.getResponse().getContentAsString()); }

    protected String key() { return UUID.randomUUID().toString(); }

    /** Espera a que una operación de despliegue termine y devuelve su estado final. */
    protected JsonNode waitFor(Login login, String appId, String environment, String operationId) throws Exception {
        for (int i = 0; i < 100; i++) {
            JsonNode op = json(mvc.perform(read(get(BASE + "/apps/" + appId + "/environments/" + environment + "/operations/" + operationId), login))
                .andExpect(status().isOk()).andReturn());
            String state = op.path("status").asText();
            if (state.equals("succeeded") || state.equals("failed")) return op;
            Thread.sleep(100);
        }
        throw new AssertionError("La operación no terminó");
    }
}
