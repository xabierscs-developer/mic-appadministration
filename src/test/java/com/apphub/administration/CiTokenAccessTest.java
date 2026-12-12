package com.apphub.administration;

import com.apphub.administration.adapters.out.runtime.FakeRuntime;
import com.apphub.administration.application.port.out.RuntimePort;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Contrato 1.3.0: el token CI (deployToken) autoriza exactamente createRelease, rollbackDeployment y getDeploymentOperation. */
class CiTokenAccessTest extends IntegrationTestBase {
    private static final String APP = "libreria-punto-aparte";
    @Autowired RuntimePort runtime;

    private String image(char c) { return "ghcr.io/acme/libreria@sha256:" + String.valueOf(c).repeat(64); }

    private String release(String image) {
        return "{\"image\":\"" + image + "\",\"gitSha\":\"" + "9".repeat(40) + "\",\"ref\":\"refs/heads/main\"}";
    }

    private String token(String name, String scopes, String deploymentIds) throws Exception {
        return json(mvc.perform(write(post(BASE + "/ci-tokens"), admin()).contentType("application/json")
            .content("{\"name\":\"" + name + "\",\"scopes\":" + scopes + ",\"deploymentIds\":" + deploymentIds + "}"))
            .andExpect(status().isCreated()).andReturn()).path("secret").asText();
    }

    private String operationUrl(String environment, String id) { return BASE + "/apps/" + APP + "/environments/" + environment + "/operations/" + id; }

    /** Una operacion de PRO creada por un administrador, ya terminada. */
    private String proOperation() throws Exception {
        Login admin = admin();
        MvcResult accepted = mvc.perform(write(post(BASE + "/apps/" + APP + "/environments/pro/operations"), admin, key())
            .contentType("application/json").content("{\"action\":\"restart\"}")).andExpect(status().isAccepted()).andReturn();
        String id = json(accepted).path("id").asText();
        waitFor(admin, APP, "pro", id);
        return id;
    }

    @Test
    void tokenReleasesRollsBackAndReadsItsOperationsWithoutCsrf() throws Exception {
        String secret = token("ci-allowed", "[\"release:pre\"]", "[]");
        String bearer = "Bearer " + secret;
        Login admin = admin();

        MvcResult first = mvc.perform(post(BASE + "/deployments/" + APP + ":pre/releases").header("Authorization", bearer).header("Idempotency-Key", key())
            .contentType("application/json").content(release(image('1')))).andExpect(status().isAccepted())
            .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith(BASE + "/apps/" + APP + "/environments/pre/operations/"))).andReturn();
        String firstId = json(first).path("id").asText();
        mvc.perform(get(operationUrl("pre", firstId)).header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(firstId)).andExpect(jsonPath("$.requestedBy").value("token:ci-allowed"));
        assertThat(waitFor(admin, APP, "pre", firstId).path("status").asText()).isEqualTo("succeeded");

        String secondId = json(mvc.perform(post(BASE + "/deployments/" + APP + ":pre/releases").header("Authorization", bearer)
            .header("Idempotency-Key", key()).contentType("application/json").content(release(image('2')))).andExpect(status().isAccepted()).andReturn())
            .path("id").asText();
        assertThat(waitFor(admin, APP, "pre", secondId).path("status").asText()).isEqualTo("succeeded");

        MvcResult rollback = mvc.perform(post(BASE + "/deployments/" + APP + ":pre/rollback").header("Authorization", bearer)
            .header("Idempotency-Key", key())).andExpect(status().isAccepted()).andReturn();
        String rollbackId = json(rollback).path("id").asText();
        assertThat(json(rollback).path("action").asText()).isEqualTo("rollback");
        mvc.perform(get(operationUrl("pre", rollbackId)).header("Authorization", bearer)).andExpect(status().isOk());
        assertThat(waitFor(admin, APP, "pre", rollbackId).path("status").asText()).isEqualTo("succeeded");
    }

    @Test
    void tokenIsDeniedInOtherEnvironments() throws Exception {
        String proOperation = proOperation();
        String preToken = "Bearer " + token("ci-pre-only", "[\"release:pre\"]", "[]");
        mvc.perform(post(BASE + "/deployments/" + APP + ":pro/releases").header("Authorization", preToken).header("Idempotency-Key", key())
            .contentType("application/json").content(release(image('3')))).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/deployments/" + APP + ":pro/rollback").header("Authorization", preToken).header("Idempotency-Key", key()))
            .andExpect(status().isForbidden());
        mvc.perform(get(operationUrl("pro", proOperation)).header("Authorization", preToken)).andExpect(status().isForbidden());

        String proToken = "Bearer " + token("ci-pro-only", "[\"release:pro\"]", "[]");
        mvc.perform(get(operationUrl("pro", proOperation)).header("Authorization", proToken)).andExpect(status().isOk());
        mvc.perform(post(BASE + "/deployments/" + APP + ":pre/rollback").header("Authorization", proToken).header("Idempotency-Key", key()))
            .andExpect(status().isForbidden());
    }

    @Test
    void tokenRestrictedToDeploymentIdsIsDeniedOnOthers() throws Exception {
        String proOperation = proOperation();
        String restricted = "Bearer " + token("ci-restricted", "[\"release:pre\",\"release:pro\"]", "[\"" + APP + ":pre\"]");
        mvc.perform(get(operationUrl("pro", proOperation)).header("Authorization", restricted)).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/deployments/" + APP + ":pro/releases").header("Authorization", restricted).header("Idempotency-Key", key())
            .contentType("application/json").content(release(image('4')))).andExpect(status().isForbidden());
    }

    @Test
    void tokenIsDeniedOnEveryOtherEndpoint() throws Exception {
        String bearer = "Bearer " + token("ci-everything-else", "[\"release:pre\",\"release:pro\"]", "[]");
        String pre = BASE + "/apps/" + APP + "/environments/pre";
        String opId = "00000000-0000-4000-8000-000000000000";
        for (String path : new String[] {"/apps", "/me", "/session", "/applications", "/applications/" + APP, "/environments", "/alerts", "/audit",
            "/users", "/ci-tokens", "/events", "/metrics/host", "/deployments/" + APP + ":pre/releases", "/deployments/" + APP + ":pre/health",
            "/deployments/" + APP + ":pre/versions", "/deployments/" + APP + ":pre/logs/snapshot", "/notification-channels", "/backups",
            "/host/operations/" + opId, "/apps/" + APP + "/environments/pre"}) {
            mvc.perform(get(BASE + path).header("Authorization", bearer)).andExpect(status().isForbidden());
        }
        // Otros metodos sobre las rutas permitidas: no existe handler, nunca llegan a ejecutarse
        mvc.perform(delete(pre + "/operations/" + opId).header("Authorization", bearer)).andExpect(status().isMethodNotAllowed());
        mvc.perform(get(BASE + "/deployments/" + APP + ":pre/rollback").header("Authorization", bearer)).andExpect(status().isMethodNotAllowed());
        for (String path : new String[] {"/apps/" + APP + "/environments/pre/operations", "/deployments/" + APP + ":pre/pause",
            "/deployments/" + APP + ":pre/unpause", "/environments/pre/activate", "/environments/pre/deactivate", "/users", "/ci-tokens",
            "/host/operations", "/backups/run", "/notification-channels"}) {
            mvc.perform(post(BASE + path).header("Authorization", bearer).header("Idempotency-Key", key())
                .contentType("application/json").content("{\"action\":\"stop\"}")).andExpect(status().isForbidden());
        }
        mvc.perform(post(BASE + "/session").header("Authorization", bearer).contentType("application/json")
            .content("{\"password\":\"administration-test-password\"}")).andExpect(status().isForbidden());
        mvc.perform(delete(BASE + "/session").header("Authorization", bearer)).andExpect(status().isForbidden());
    }

    @Test
    void invalidTokensAreUnauthorizedAndDeniedAttemptsAreAudited() throws Exception {
        mvc.perform(get(BASE + "/apps").header("Authorization", "Bearer ci_desconocido")).andExpect(status().isUnauthorized());
        String bearer = "Bearer " + token("ci-audited", "[\"release:pre\"]", "[]");
        mvc.perform(get(BASE + "/apps").header("Authorization", bearer)).andExpect(status().isForbidden());
        mvc.perform(read(get(BASE + "/audit?result=denied&actor=token:ci-audited"), admin())).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].actorType").value("ci-token")).andExpect(jsonPath("$.items[0].action").value("access.denied"));
    }

    @Test
    void failedReleaseExposesRolledBackToAndSuccessDoesNot() throws Exception {
        Login admin = admin();
        String bearer = "Bearer " + token("ci-rolledback", "[\"release:pre\"]", "[]");
        ((FakeRuntime) runtime).failRelease(image('e'));
        String failedId = json(mvc.perform(post(BASE + "/deployments/" + APP + ":pre/releases").header("Authorization", bearer)
            .header("Idempotency-Key", key()).contentType("application/json").content(release(image('e')))).andExpect(status().isAccepted()).andReturn())
            .path("id").asText();
        JsonNode failed = waitFor(admin, APP, "pre", failedId);
        assertThat(failed.path("status").asText()).isEqualTo("failed");
        assertThat(failed.path("rolledBackTo").asText()).startsWith("ghcr.io/acme/libreria@sha256:");
        mvc.perform(get(operationUrl("pre", failedId)).header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.rolledBackTo").value(failed.path("rolledBackTo").asText()));

        String okId = json(mvc.perform(post(BASE + "/deployments/" + APP + ":pre/releases").header("Authorization", bearer)
            .header("Idempotency-Key", key()).contentType("application/json").content(release(image('d')))).andExpect(status().isAccepted()).andReturn())
            .path("id").asText();
        JsonNode ok = waitFor(admin, APP, "pre", okId);
        assertThat(ok.path("status").asText()).isEqualTo("succeeded");
        assertThat(ok.has("rolledBackTo")).isFalse();
    }
}
