package com.apphub.administration;

import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Contrato 1.3.0: webhook con X-Signature (HMAC) o Authorization: Bearer con el mismo secreto; POST /session con username opcional. */
class WebhookAndSessionTest extends IntegrationTestBase {
    private static final String SECRET = "test-webhook-secret";
    private static final String URL = BASE + "/alerts/webhook/alertmanager";

    private String payload(String fingerprint) {
        return "{\"version\":\"4\",\"status\":\"firing\",\"alerts\":[{\"status\":\"firing\",\"labels\":{\"alertname\":\"BearerAlert-" + fingerprint
            + "\",\"severity\":\"warning\"},\"annotations\":{\"summary\":\"prueba\"},\"startsAt\":\"" + Instant.now() + "\",\"fingerprint\":\"" + fingerprint + "\"}]}";
    }

    @Test
    void bearerWithTheSharedSecretIsAccepted() throws Exception {
        mvc.perform(post(URL).header("Authorization", "Bearer " + SECRET).contentType("application/json").content(payload("b1")))
            .andExpect(status().isNoContent());
        mvc.perform(post(URL).header("Authorization", "bearer   " + SECRET + " ").contentType("application/json").content(payload("b2")))
            .andExpect(status().isNoContent());
        mvc.perform(read(get(BASE + "/alerts"), admin())).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("BearerAlert-b1")));
    }

    @Test
    void wrongOrMissingBearerIsRejected() throws Exception {
        for (String header : new String[] {"Bearer wrong", "Bearer ", "Bearer " + SECRET + "x", "Bearer " + SECRET.substring(1), "Basic " + SECRET, SECRET}) {
            mvc.perform(post(URL).header("Authorization", header).contentType("application/json").content(payload("b3")))
                .andExpect(status().isUnauthorized());
        }
        mvc.perform(post(URL).contentType("application/json").content(payload("b3"))).andExpect(status().isUnauthorized());
    }

    @Test
    void bearerDoesNotSkipTheBodyValidationAndSignatureStillWorks() throws Exception {
        mvc.perform(post(URL).header("Authorization", "Bearer " + SECRET).contentType("application/json").content("no es json"))
            .andExpect(status().isBadRequest());
        String body = payload("b4");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(), "HmacSHA256"));
        String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes()));
        mvc.perform(post(URL).header("X-Signature", signature).contentType("application/json").content(body)).andExpect(status().isNoContent());
        // Son alternativas: con un bearer incorrecto pero firma valida basta la firma
        mvc.perform(post(URL).header("Authorization", "Bearer wrong").header("X-Signature", signature).contentType("application/json").content(body))
            .andExpect(status().isNoContent());
    }

    @Test
    void sessionUsernameIsOptionalAndDefaultsToAdmin() throws Exception {
        mvc.perform(post(BASE + "/session").header("Origin", ORIGIN).contentType("application/json")
            .content("{\"password\":\"administration-test-password\"}").with(r -> { r.setRemoteAddr("10.77.0.1"); return r; }))
            .andExpect(status().isOk()).andExpect(jsonPath("$.user").value("admin")).andExpect(jsonPath("$.csrfToken").isNotEmpty());
        mvc.perform(post(BASE + "/session").header("Origin", ORIGIN).contentType("application/json")
            .content("{\"username\":null,\"password\":\"administration-test-password\"}").with(r -> { r.setRemoteAddr("10.77.0.2"); return r; }))
            .andExpect(status().isOk()).andExpect(jsonPath("$.user").value("admin"));
        mvc.perform(post(BASE + "/session").header("Origin", ORIGIN).contentType("application/json")
            .content("{\"username\":\"nadie\",\"password\":\"administration-test-password\"}").with(r -> { r.setRemoteAddr("10.77.0.3"); return r; }))
            .andExpect(status().isUnauthorized());
    }
}
