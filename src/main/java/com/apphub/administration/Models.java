package com.apphub.administration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.List;

public final class Models {
    private Models() {}

    public record LoginRequest(@NotBlank String password) {}
    public record Session(String user, String csrfToken) {}
    public record Application(String id, String name, List<Deployment> deployments) {}
    public record Service(String name, String state) {}
    public record Deployment(String appId, String environment, String state, List<Service> services,
                             Instant observedAt, String activeOperationId) {
        public Deployment withOperation(String id) {
            return new Deployment(appId, environment, state, services, observedAt, id);
        }
    }
    public record OperationRequest(@NotBlank @Pattern(regexp = "start|stop|restart|shutdown") String action) {}
    public record Problem(String type, String title, int status, String detail) {}
    public record Operation(String id, String appId, String environment, String action, String status,
                            String requestedBy, Instant createdAt, Instant finishedAt, Problem error) {
        public boolean active() {
            return status.equals("queued") || status.equals("running");
        }

        public Operation withStatus(String next, Problem problem) {
            Instant finished = next.equals("running") ? null : Instant.now();
            return new Operation(id, appId, environment, action, next, requestedBy, createdAt, finished, problem);
        }
    }
}
