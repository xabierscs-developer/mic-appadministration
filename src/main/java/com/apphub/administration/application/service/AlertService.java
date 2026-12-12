package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

public class AlertService implements AlertUseCase {
    private final Repositories.Alerts alerts;
    private final EventPublisherPort events;
    private final NotificationDispatcher dispatcher;
    private final AuditLog audit;
    private final Clock clock;

    public AlertService(Repositories.Alerts alerts, EventPublisherPort events, NotificationDispatcher dispatcher, AuditLog audit, Clock clock) {
        this.alerts = alerts;
        this.events = events;
        this.dispatcher = dispatcher;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public void receive(Actor actor, AlertmanagerPayload payload) {
        if (payload.alerts() == null || payload.alerts().isEmpty() || payload.alerts().size() > 100) {
            throw AdministrationException.invalid("Número de alertas inválido.");
        }
        for (IncomingAlert incoming : payload.alerts()) {
            Map<String, String> labels = incoming.labels() == null ? Map.of() : incoming.labels();
            if (labels.size() > 50 || incoming.startsAt() == null) throw AdministrationException.invalid("Alerta inválida.");
            String status = "resolved".equals(incoming.status()) ? "resolved" : "firing";
            String severity = switch (labels.getOrDefault("severity", "warning")) {
                case "critical" -> "critical";
                case "info" -> "info";
                default -> "warning";
            };
            String name = labels.getOrDefault("alertname", "alert");
            String id = incoming.fingerprint() != null && !incoming.fingerprint().isBlank() ? incoming.fingerprint()
                : AuthService.sha256(new TreeMap<>(labels) + incoming.startsAt().toString()).substring(0, 16);
            String deployment = labels.get("deployment");
            if (deployment == null && labels.get("app") != null && labels.get("environment") != null) {
                deployment = labels.get("app") + ":" + labels.get("environment");
            }
            String summary = incoming.annotations() == null ? null
                : incoming.annotations().getOrDefault("summary", incoming.annotations().get("description"));
            Instant ends = "resolved".equals(status) ? (incoming.endsAt() != null ? incoming.endsAt() : clock.instant()) : null;
            Models.Alert alert = new Models.Alert(id, name, severity, status, summary, deployment, labels, incoming.startsAt(), ends);
            Optional<Models.Alert> previous = alerts.upsert(alert);
            if (previous.isEmpty() || !previous.get().status().equals(status)) {
                events.publish("resolved".equals(status) ? "alert.resolved" : "alert.fired", environmentOf(deployment), alert);
                dispatcher.dispatch(new Models.NotificationMessage((status.equals("firing") ? "[FIRING] " : "[RESUELTA] ") + name,
                    summary == null ? name : summary, severity, status));
            }
        }
        audit.success(actor, "alert.received", "alertmanager", Map.of("count", payload.alerts().size()));
    }

    private static String environmentOf(String deployment) {
        if (deployment == null) return null;
        return deployment.endsWith(":pre") ? "pre" : deployment.endsWith(":pro") ? "pro" : null;
    }

    @Override
    public Models.Page<Models.Alert> list(Actor actor, String status, String severity, Integer limit, String cursor) {
        audit.requireViewer(actor);
        String filter = status == null ? "firing" : status;
        if (!List.of("firing", "resolved", "all").contains(filter)) throw AdministrationException.invalid("status inválido.");
        if (severity != null) Validation.severity(severity);
        return alerts.list(filter, severity, Validation.limit(limit), cursor);
    }
}
