package com.apphub.administration.adapters.in.rest;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.adapters.in.web.SecurityHeadersFilter;
import com.apphub.administration.application.port.in.AlertUseCase;
import com.apphub.administration.application.port.in.NotificationChannelUseCase;
import com.apphub.administration.application.service.AuditLog;
import com.apphub.administration.domain.Actor;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/administration/v1")
public class AlertsController {
    public record ChannelBody(String name, String type, Boolean enabled, String minSeverity, Map<String, Object> config) {}

    public record ChannelPatchBody(String name, Boolean enabled, String minSeverity, Map<String, Object> config) {}

    private static final int MAX_WEBHOOK_BYTES = 1_048_576;
    private final AlertUseCase alerts;
    private final NotificationChannelUseCase channels;
    private final AuditLog audit;
    private final ObjectMapper mapper;
    private final String webhookSecret;
    private final Clock clock;

    public AlertsController(AlertUseCase alerts, NotificationChannelUseCase channels, AuditLog audit, ObjectMapper mapper,
                            @Value("${admin.alertmanager-secret:}") String webhookSecret,
                            @Value("${admin.alertmanager-secret-file:}") String webhookSecretFile, Clock clock) throws IOException {
        this.alerts = alerts;
        this.channels = channels;
        this.audit = audit;
        this.mapper = mapper;
        this.webhookSecret = webhookSecretFile == null || webhookSecretFile.isBlank() ? webhookSecret
            : java.nio.file.Files.readString(java.nio.file.Path.of(webhookSecretFile), StandardCharsets.UTF_8).trim();
        this.clock = clock;
    }

    private static Actor actor(HttpServletRequest request) { return AccessInterceptor.actor(request); }

    @GetMapping("/alerts")
    Models.Page<Models.Alert> list(@RequestParam(required = false) String status, @RequestParam(required = false) String severity,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor, HttpServletRequest request) {
        return alerts.list(actor(request), status, severity, limit, cursor);
    }

    @PostMapping("/alerts/webhook/alertmanager")
    ResponseEntity<Void> webhook(@RequestBody byte[] body, @RequestHeader(value = "X-Signature", required = false) String signature,
                                 @RequestHeader(value = "Authorization", required = false) String authorization, HttpServletRequest request) throws IOException {
        Actor source = Actor.alertmanager(request.getRemoteAddr(), String.valueOf(request.getAttribute(SecurityHeadersFilter.REQUEST_ID)));
        if (body.length > MAX_WEBHOOK_BYTES) throw AdministrationException.invalid("Cuerpo demasiado grande.");
        if (!validBearer(authorization) && !validSignature(body, signature)) {
            audit.record(source, "alert.webhook", "alertmanager", "denied", Map.of("reason", "invalid-credentials"));
            throw AdministrationException.unauthorized("Firma o bearer ausente o inválida.");
        }
        AlertUseCase.AlertmanagerPayload payload;
        try {
            payload = mapper.copy().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .readValue(body, AlertUseCase.AlertmanagerPayload.class);
        } catch (IOException error) {
            throw AdministrationException.invalid("Cuerpo de Alertmanager inválido.");
        }
        alerts.receive(source, payload);
        return ResponseEntity.noContent().build();
    }

    /** Compara los digests SHA-256 para que el tiempo no dependa del contenido ni de la longitud del secreto. */
    private boolean validBearer(String header) {
        if (webhookSecret == null || webhookSecret.isBlank() || header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] given = sha.digest(header.substring(7).trim().getBytes(StandardCharsets.UTF_8));
            byte[] expected = sha.digest(webhookSecret.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(given, expected);
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private boolean validSignature(byte[] body, String header) {
        if (webhookSecret == null || webhookSecret.isBlank() || header == null || !header.startsWith("sha256=")) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = java.util.HexFormat.of().formatHex(mac.doFinal(body));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), header.substring(7).toLowerCase().getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }

    @GetMapping("/notification-channels")
    List<Models.NotificationChannel> listChannels(HttpServletRequest request) { return channels.list(actor(request)); }

    @PostMapping("/notification-channels")
    ResponseEntity<Models.NotificationChannel> create(@RequestBody ChannelBody body, HttpServletRequest request) {
        Models.NotificationChannel channel = channels.create(actor(request),
            new NotificationChannelUseCase.ChannelInput(body.name(), body.type(), body.enabled(), body.minSeverity(), body.config()));
        return ResponseEntity.created(URI.create("/api/administration/v1/notification-channels/" + channel.id())).body(channel);
    }

    @GetMapping("/notification-channels/{channelId}")
    Models.NotificationChannel get(@PathVariable String channelId, HttpServletRequest request) { return channels.get(actor(request), channelId); }

    @PatchMapping("/notification-channels/{channelId}")
    Models.NotificationChannel update(@PathVariable String channelId, @RequestBody ChannelPatchBody body, HttpServletRequest request) {
        return channels.update(actor(request), channelId,
            new NotificationChannelUseCase.ChannelInput(body.name(), null, body.enabled(), body.minSeverity(), body.config()));
    }

    @DeleteMapping("/notification-channels/{channelId}")
    ResponseEntity<Void> delete(@PathVariable String channelId, HttpServletRequest request) {
        channels.delete(actor(request), channelId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/notification-channels/{channelId}/test")
    Map<String, Object> test(@PathVariable String channelId, HttpServletRequest request) {
        Models.NotificationResult result = channels.test(actor(request), channelId);
        Map<String, Object> response = new java.util.LinkedHashMap<>();
        response.put("ok", result.ok());
        response.put("testedAt", Instant.now(clock));
        response.put("detail", result.detail());
        return response;
    }
}
