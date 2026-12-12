package com.apphub.administration;

import com.apphub.administration.adapters.out.runtime.FakeRuntime;
import com.apphub.administration.application.port.out.RuntimePort;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ApiSecurityTest extends IntegrationTestBase {
    private static final String APP = "libreria-punto-aparte";
    private static final String PRE = BASE + "/apps/" + APP + "/environments/pre/operations";
    private static final String PRO = BASE + "/apps/" + APP + "/environments/pro/operations";
    @Autowired JdbcClient db;
    @Autowired RuntimePort runtime;

    private String image(char c) { return "ghcr.io/acme/libreria@sha256:" + String.valueOf(c).repeat(64); }

    private String release(String image) {
        return "{\"image\":\"" + image + "\",\"gitSha\":\"" + "9".repeat(40) + "\",\"ref\":\"refs/heads/main\"}";
    }

    @Test
    void requestsWithoutSessionAreRejectedAsProblemJson() throws Exception {
        mvc.perform(get(BASE + "/apps")).andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith("application/problem+json")).andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void responsesCarrySecurityHeaders() throws Exception {
        Login admin = admin();
        mvc.perform(read(get(BASE + "/apps"), admin)).andExpect(status().isOk())
            .andExpect(header().string("X-Content-Type-Options", "nosniff")).andExpect(header().string("X-Frame-Options", "DENY"))
            .andExpect(header().string("Cache-Control", "no-store")).andExpect(header().exists("Content-Security-Policy"))
            .andExpect(header().exists("X-Request-Id"));
    }

    @Test
    void wrongPasswordIsRejectedAndRepeatedFailuresAreRateLimited() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(post(BASE + "/session").header("Origin", ORIGIN).contentType("application/json")
                .content("{\"username\":\"locktest\",\"password\":\"incorrecta\"}").with(r -> { r.setRemoteAddr("10.9.9.9"); return r; }))
                .andExpect(status().isUnauthorized());
        }
        mvc.perform(post(BASE + "/session").header("Origin", ORIGIN).contentType("application/json")
            .content("{\"username\":\"locktest\",\"password\":\"incorrecta\"}").with(r -> { r.setRemoteAddr("10.9.9.9"); return r; }))
            .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
    }

    @Test
    void writesNeedOriginAndCsrf() throws Exception {
        Login admin = admin();
        String body = "{\"action\":\"stop\"}";
        mvc.perform(post(PRE).session(admin.session()).header("X-CSRF-Token", admin.csrf()).header("Idempotency-Key", key())
            .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post(PRE).session(admin.session()).header("Origin", ORIGIN).header("X-CSRF-Token", "falso").header("Idempotency-Key", key())
            .contentType("application/json").content(body)).andExpect(status().isForbidden());
        mvc.perform(post(PRE).session(admin.session()).header("Origin", "https://evil.example").header("X-CSRF-Token", admin.csrf())
            .header("Idempotency-Key", key()).contentType("application/json").content(body)).andExpect(status().isForbidden());
    }

    @Test
    void operatorManagesPreButNotProAndViewerCannotWrite() throws Exception {
        Login operator = userWithRole("oscar", "operator");
        Login viewer = userWithRole("vera", "viewer");
        String stop = "{\"action\":\"stop\"}";
        mvc.perform(write(post(PRO), operator, key()).contentType("application/json").content(stop)).andExpect(status().isForbidden());
        mvc.perform(write(post(PRE), viewer, key()).contentType("application/json").content(stop)).andExpect(status().isForbidden());
        mvc.perform(read(get(BASE + "/apps"), viewer)).andExpect(status().isOk());
        MvcResult accepted = mvc.perform(write(post(PRE), operator, key()).contentType("application/json").content("{\"action\":\"start\"}"))
            .andExpect(status().isAccepted()).andExpect(header().exists("Location")).andReturn();
        assertThat(waitFor(operator, APP, "pre", json(accepted).path("id").asText()).path("status").asText()).isEqualTo("succeeded");
    }

    @Test
    void idempotencyReturnsTheSameOperationAndRejectsAnotherBody() throws Exception {
        Login admin = admin();
        String key = key();
        JsonNode first = json(mvc.perform(write(post(PRO), admin, key).contentType("application/json").content("{\"action\":\"restart\"}"))
            .andExpect(status().isAccepted()).andReturn());
        JsonNode replay = json(mvc.perform(write(post(PRO), admin, key).contentType("application/json").content("{\"action\":\"restart\"}"))
            .andExpect(status().isAccepted()).andReturn());
        assertThat(replay.path("id").asText()).isEqualTo(first.path("id").asText());
        mvc.perform(write(post(PRO), admin, key).contentType("application/json").content("{\"action\":\"stop\"}")).andExpect(status().isConflict());
        mvc.perform(write(post(PRO), admin, key()).contentType("application/json").content("{\"action\":\"restart\"}")).andExpect(status().isConflict());
        waitFor(admin, APP, "pro", first.path("id").asText());
        mvc.perform(write(post(PRO), admin).contentType("application/json").content("{\"action\":\"restart\"}")).andExpect(status().isBadRequest());
        mvc.perform(write(post(PRO), admin, "no-uuid").contentType("application/json").content("{\"action\":\"restart\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void unknownFieldsAndActionsAreRejected() throws Exception {
        Login admin = admin();
        mvc.perform(write(post(PRO), admin, key()).contentType("application/json").content("{\"action\":\"restart\",\"extra\":1}")).andExpect(status().isBadRequest());
        mvc.perform(write(post(PRO), admin, key()).contentType("application/json").content("{\"action\":\"format\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void deployerReleasesAndRollsBackByDigest() throws Exception {
        Login deployer = userWithRole("dario", "deployer");
        String url = BASE + "/deployments/" + APP + ":pre/releases";
        JsonNode first = json(mvc.perform(write(post(url), deployer, key()).contentType("application/json").content(release(image('1'))))
            .andExpect(status().isAccepted()).andReturn());
        assertThat(waitFor(deployer, APP, "pre", first.path("id").asText()).path("status").asText()).isEqualTo("succeeded");
        JsonNode second = json(mvc.perform(write(post(url), deployer, key()).contentType("application/json").content(release(image('2'))))
            .andExpect(status().isAccepted()).andReturn());
        waitFor(deployer, APP, "pre", second.path("id").asText());
        JsonNode rollback = json(mvc.perform(write(post(BASE + "/deployments/" + APP + ":pre/rollback"), deployer, key()))
            .andExpect(status().isAccepted()).andReturn());
        assertThat(rollback.path("action").asText()).isEqualTo("rollback");
        assertThat(waitFor(deployer, APP, "pre", rollback.path("id").asText()).path("status").asText()).isEqualTo("succeeded");
        JsonNode releases = json(mvc.perform(read(get(url), deployer)).andExpect(status().isOk()).andReturn()).path("items");
        assertThat(releases.get(0).path("kind").asText()).isEqualTo("rollback");
        assertThat(releases.get(0).path("image").asText()).isEqualTo(image('1'));
        assertThat(releases.get(0).path("previousImage").asText()).isEqualTo(image('2'));
        JsonNode versions = json(mvc.perform(read(get(BASE + "/deployments/" + APP + ":pre/versions"), deployer)).andExpect(status().isOk()).andReturn());
        assertThat(versions.findValuesAsText("image")).contains(image('1'), image('2'));
        mvc.perform(write(post(url), deployer, key()).contentType("application/json").content(release("ghcr.io/acme/libreria:latest")))
            .andExpect(status().isBadRequest());
    }

    @Test
    void failedReleaseIsRecordedAsRolledBack() throws Exception {
        Login deployer = userWithRole("dario", "deployer");
        ((FakeRuntime) runtime).failRelease(image('f'));
        String url = BASE + "/deployments/" + APP + ":pre/releases";
        JsonNode op = json(mvc.perform(write(post(url), deployer, key()).contentType("application/json").content(release(image('f'))))
            .andExpect(status().isAccepted()).andReturn());
        assertThat(waitFor(deployer, APP, "pre", op.path("id").asText()).path("status").asText()).isEqualTo("failed");
        JsonNode releases = json(mvc.perform(read(get(url), deployer)).andReturn()).path("items");
        assertThat(releases.get(0).path("status").asText()).isEqualTo("rolled_back");
    }

    @Test
    void operatorCannotRelease() throws Exception {
        Login operator = userWithRole("oscar", "operator");
        mvc.perform(write(post(BASE + "/deployments/" + APP + ":pre/releases"), operator, key()).contentType("application/json").content(release(image('3'))))
            .andExpect(status().isForbidden());
    }

    @Test
    void ciTokensOnlyCreateReleasesWithinTheirScope() throws Exception {
        Login admin = admin();
        JsonNode created = json(mvc.perform(write(post(BASE + "/ci-tokens"), admin).contentType("application/json")
            .content("{\"name\":\"github\",\"scopes\":[\"release:pre\"],\"deploymentIds\":[\"" + APP + ":pre\"]}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.secret").exists()).andReturn());
        String secret = created.path("secret").asText();
        String url = BASE + "/deployments/" + APP + ":pre/releases";
        MvcResult accepted = mvc.perform(post(url).header("Authorization", "Bearer " + secret).header("Idempotency-Key", key())
            .contentType("application/json").content(release(image('4')))).andExpect(status().isAccepted()).andReturn();
        assertThat(json(accepted).path("requestedBy").asText()).isEqualTo("token:github");
        mvc.perform(post(BASE + "/deployments/" + APP + ":pro/releases").header("Authorization", "Bearer " + secret).header("Idempotency-Key", key())
            .contentType("application/json").content(release(image('4')))).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/apps").header("Authorization", "Bearer " + secret)).andExpect(status().isForbidden());
        mvc.perform(post(PRE).header("Authorization", "Bearer " + secret).header("Idempotency-Key", key()).contentType("application/json")
            .content("{\"action\":\"stop\"}")).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/apps").header("Authorization", "Bearer ci_desconocido")).andExpect(status().isUnauthorized());
        waitFor(admin, APP, "pre", json(accepted).path("id").asText());

        MvcResult list = mvc.perform(read(get(BASE + "/ci-tokens"), admin)).andExpect(status().isOk()).andReturn();
        assertThat(list.getResponse().getContentAsString()).doesNotContain(secret).doesNotContain("secret");
        String hash = db.sql("SELECT token_hash FROM ci_tokens WHERE id = ?").param(created.path("id").asText()).query(String.class).single();
        assertThat(hash).hasSize(64).isNotEqualTo(secret);

        mvc.perform(write(delete(BASE + "/ci-tokens/" + created.path("id").asText()), admin)).andExpect(status().isNoContent());
        mvc.perform(post(url).header("Authorization", "Bearer " + secret).header("Idempotency-Key", key()).contentType("application/json")
            .content(release(image('5')))).andExpect(status().isUnauthorized());
    }

    @Test
    void hostOperationsRequireAdminReauthenticationAndConfirmation() throws Exception {
        Login admin = admin();
        Login operator = userWithRole("oscar", "operator");
        String url = BASE + "/host/operations";
        mvc.perform(write(post(url), operator, key()).contentType("application/json")
            .content("{\"operation\":\"docker-prune\",\"confirm\":\"docker-prune\",\"reauthPassword\":\"x\"}")).andExpect(status().isForbidden());
        mvc.perform(write(post(url), admin, key()).contentType("application/json")
            .content("{\"operation\":\"docker-prune\",\"confirm\":\"docker-prune\",\"reauthPassword\":\"incorrecta\"}")).andExpect(status().isUnauthorized());
        mvc.perform(write(post(url), admin, key()).contentType("application/json")
            .content("{\"operation\":\"docker-prune\",\"confirm\":\"reboot\",\"reauthPassword\":\"administration-test-password\"}")).andExpect(status().isBadRequest());
        mvc.perform(write(post(url), admin, key()).contentType("application/json")
            .content("{\"operation\":\"rm-rf\",\"confirm\":\"rm-rf\",\"reauthPassword\":\"administration-test-password\"}")).andExpect(status().isBadRequest());
        MvcResult accepted = mvc.perform(write(post(url), admin, key()).contentType("application/json")
            .content("{\"operation\":\"docker-prune\",\"confirm\":\"docker-prune\",\"reauthPassword\":\"administration-test-password\"}"))
            .andExpect(status().isAccepted()).andReturn();
        String id = json(accepted).path("id").asText();
        for (int i = 0; i < 50 && !mvc.perform(read(get(url + "/" + id), admin)).andReturn().getResponse().getContentAsString().contains("succeeded"); i++) Thread.sleep(100);
        mvc.perform(write(post(BASE + "/backups/run"), admin, key()).contentType("application/json")
            .content("{\"confirm\":\"run-backup\",\"reauthPassword\":\"administration-test-password\"}")).andExpect(status().isAccepted());
        mvc.perform(read(get(BASE + "/audit?action=host.operation.docker-prune"), admin)).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].result").value("success"));
    }

    @Test
    void auditIsAdminOnlyAndRecordsDeniedAttempts() throws Exception {
        Login operator = userWithRole("oscar", "operator");
        mvc.perform(read(get(BASE + "/audit"), operator)).andExpect(status().isForbidden());
        mvc.perform(write(post(PRO), operator, key()).contentType("application/json").content("{\"action\":\"stop\"}")).andExpect(status().isForbidden());
        mvc.perform(read(get(BASE + "/audit?result=denied&actor=oscar"), admin())).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].action").value("deployment.stop")).andExpect(jsonPath("$.items[0].actorType").value("user"));
    }

    @Test
    void lastAdminCannotBeDemoted() throws Exception {
        Login admin = admin();
        String id = json(mvc.perform(read(get(BASE + "/me"), admin)).andReturn()).path("id").asText();
        mvc.perform(write(patch(BASE + "/users/" + id), admin).contentType("application/json").content("{\"role\":\"viewer\"}")).andExpect(status().isConflict());
        mvc.perform(write(patch(BASE + "/users/" + id), admin).contentType("application/json").content("{\"active\":false}")).andExpect(status().isConflict());
    }

    @Test
    void usersNeedStrongPasswordsAndPasswordsAreHashed() throws Exception {
        Login admin = admin();
        mvc.perform(write(post(BASE + "/users"), admin).contentType("application/json")
            .content("{\"username\":\"debil\",\"password\":\"corta\",\"role\":\"viewer\"}")).andExpect(status().isBadRequest());
        userWithRole("hashed", "viewer");
        String hash = db.sql("SELECT password_hash FROM users WHERE username = 'hashed'").query(String.class).single();
        assertThat(hash).startsWith("$2").doesNotContain(PASSWORD);
    }

    @Test
    void notificationSecretsAreEncryptedAtRestAndMaskedInResponses() throws Exception {
        Login admin = admin();
        MvcResult created = mvc.perform(write(post(BASE + "/notification-channels"), admin).contentType("application/json")
            .content("{\"name\":\"movil\",\"type\":\"ntfy\",\"config\":{\"url\":\"https://ntfy.example.ts.net\",\"topic\":\"appadmin\",\"token\":\"tk-super-secreto\"}}"))
            .andExpect(status().isCreated()).andReturn();
        assertThat(created.getResponse().getContentAsString()).doesNotContain("tk-super-secreto").contains("********");
        String stored = db.sql("SELECT config_json FROM notification_channels WHERE name = 'movil'").query(String.class).single();
        assertThat(stored).doesNotContain("tk-super-secreto").contains("v1:");
        mvc.perform(write(post(BASE + "/notification-channels"), admin).contentType("application/json")
            .content("{\"name\":\"movil\",\"type\":\"ntfy\",\"config\":{\"url\":\"https://x.example\",\"topic\":\"a\"}}")).andExpect(status().isConflict());
        mvc.perform(write(post(BASE + "/notification-channels"), admin).contentType("application/json")
            .content("{\"name\":\"malo\",\"type\":\"webhook\",\"config\":{\"url\":\"file:///etc/passwd\"}}")).andExpect(status().isBadRequest());
    }

    @Test
    void alertmanagerWebhookRequiresAValidHmacSignature() throws Exception {
        String payload = "{\"version\":\"4\",\"status\":\"firing\",\"alerts\":[{\"status\":\"firing\",\"labels\":{\"alertname\":\"DiskAlmostFull\","
            + "\"severity\":\"critical\",\"deployment\":\"" + APP + ":pro\"},\"annotations\":{\"summary\":\"Disco lleno\"},\"startsAt\":\""
            + Instant.now() + "\",\"fingerprint\":\"abc123\"}]}";
        String url = BASE + "/alerts/webhook/alertmanager";
        mvc.perform(post(url).contentType("application/json").content(payload)).andExpect(status().isUnauthorized());
        mvc.perform(post(url).header("X-Signature", "sha256=" + "0".repeat(64)).contentType("application/json").content(payload)).andExpect(status().isUnauthorized());
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-webhook-secret".getBytes(), "HmacSHA256"));
        String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(payload.getBytes()));
        mvc.perform(post(url).header("X-Signature", signature).contentType("application/json").content(payload)).andExpect(status().isNoContent());
        mvc.perform(read(get(BASE + "/alerts"), admin())).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].name").value("DiskAlmostFull"))
            .andExpect(jsonPath("$.items[0].severity").value("critical"));
    }

    @Test
    void preCanBeActivatedWithTtlInDependencyOrderAndDeactivated() throws Exception {
        Login operator = userWithRole("oscar", "operator");
        MvcResult accepted = mvc.perform(write(post(BASE + "/environments/pre/activate"), operator, key()).contentType("application/json")
            .content("{\"ttlMinutes\":60}")).andExpect(status().isAccepted()).andReturn();
        String id = json(accepted).path("id").asText();
        assertThat(waitFor(operator, "platform", "pre", id).path("status").asText()).isEqualTo("succeeded");
        JsonNode pre = json(mvc.perform(read(get(BASE + "/environments"), operator)).andExpect(status().isOk()).andReturn()).get(0);
        assertThat(pre.path("state").asText()).isEqualTo("active");
        assertThat(pre.path("expiresAt").asText()).isNotEmpty();
        MvcResult off = mvc.perform(write(post(BASE + "/environments/pre/deactivate"), operator, key())).andExpect(status().isAccepted()).andReturn();
        assertThat(waitFor(operator, "platform", "pre", json(off).path("id").asText()).path("status").asText()).isEqualTo("succeeded");
        assertThat(json(mvc.perform(read(get(BASE + "/environments"), operator)).andReturn()).get(0).path("state").asText()).isEqualTo("inactive");
        mvc.perform(write(post(BASE + "/environments/pre/activate"), operator, key()).contentType("application/json").content("{\"ttlMinutes\":1}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void dependencyGraphListsOrderAndDependents() throws Exception {
        Login viewer = userWithRole("vera", "viewer");
        mvc.perform(read(get(BASE + "/applications/" + APP + "/dependencies?environment=pro"), viewer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.startOrder[0][0]").value("shared-postgres:pro")).andExpect(jsonPath("$.stopOrder[0][0]").value(APP + ":pro"));
        mvc.perform(read(get(BASE + "/applications/shared-postgres/dependencies?environment=pro"), viewer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.dependents[0].app").value(APP));
        mvc.perform(read(get(BASE + "/applications/" + APP + "/dependencies?environment=xx"), viewer)).andExpect(status().isBadRequest());
        mvc.perform(read(get(BASE + "/applications/inexistente"), viewer)).andExpect(status().isNotFound());
    }

    @Test
    void pauseIsRejectedWhenTheDeploymentDoesNotSupportIt() throws Exception {
        Login admin = admin();
        mvc.perform(write(post(BASE + "/deployments/shared-postgres:pro/pause"), admin, key())).andExpect(status().isConflict());
    }

    @Test
    void logoutInvalidatesTheSession() throws Exception {
        Login user = userWithRole("sali", "viewer");
        mvc.perform(write(delete(BASE + "/session"), user)).andExpect(status().isNoContent());
        mvc.perform(read(get(BASE + "/apps"), user)).andExpect(status().isUnauthorized());
    }

    @Test
    void meReportsRoleAndPerEnvironmentPermissions() throws Exception {
        Login admin = admin();
        mvc.perform(write(post(BASE + "/users"), admin).contentType("application/json")
            .content("{\"username\":\"limitada\",\"password\":\"" + PASSWORD + "\",\"role\":\"admin\",\"permissions\":{\"pre\":\"admin\",\"pro\":\"viewer\"}}"))
            .andExpect(status().isCreated());
        Login limited = login("limitada", PASSWORD);
        mvc.perform(read(get(BASE + "/me"), limited)).andExpect(status().isOk()).andExpect(jsonPath("$.permissions.pro").value("viewer"));
        mvc.perform(write(post(PRO), limited, key()).contentType("application/json").content("{\"action\":\"stop\"}")).andExpect(status().isForbidden());
    }

    @Test
    void eventStreamIsReservedToUsersAndAdvertisesSse() throws Exception {
        mvc.perform(get(BASE + "/events")).andExpect(status().isUnauthorized());
        Login viewer = userWithRole("vera", "viewer");
        mvc.perform(read(get(BASE + "/events?types=bogus").accept("text/event-stream"), viewer)).andExpect(status().isBadRequest());
        MvcResult stream = mvc.perform(read(get(BASE + "/events").accept("text/event-stream"), viewer)).andExpect(request().asyncStarted()).andReturn();
        assertThat(stream.getRequest().isAsyncStarted()).isTrue();
        assertThat(Map.of()).isEmpty();
    }
}
