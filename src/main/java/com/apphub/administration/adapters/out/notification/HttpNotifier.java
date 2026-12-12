package com.apphub.administration.adapters.out.notification;

import com.apphub.administration.application.port.out.NotifierPort;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Notificadores HTTP: ntfy, telegram y webhook genérico (firmado con HMAC si hay secreto). */
public class HttpNotifier implements NotifierPort {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper mapper;
    private final String telegramBase;

    public HttpNotifier(ObjectMapper mapper, String telegramBase) {
        this.mapper = mapper;
        this.telegramBase = telegramBase;
    }

    @Override
    public boolean supports(String type) { return type.equals("ntfy") || type.equals("telegram") || type.equals("webhook"); }

    @Override
    public Models.NotificationResult send(Models.NotificationChannel channel, Models.NotificationMessage message) {
        try {
            HttpRequest request = switch (channel.type()) {
                case "ntfy" -> ntfy(channel.config(), message);
                case "telegram" -> telegram(channel.config(), message);
                default -> webhook(channel.config(), message);
            };
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            return new Models.NotificationResult(ok, ok ? "HTTP " + response.statusCode() : "El destino respondió HTTP " + response.statusCode());
        } catch (java.io.IOException | IllegalArgumentException error) {
            return new Models.NotificationResult(false, "No se pudo contactar con el destino.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return new Models.NotificationResult(false, "Envío interrumpido.");
        }
    }

    private HttpRequest ntfy(Map<String, Object> config, Models.NotificationMessage message) {
        String url = config.get("url").toString().replaceAll("/+$", "") + "/" + config.get("topic");
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
            .header("Title", ascii(message.title()))
            .header("Priority", switch (message.severity()) { case "critical" -> "urgent"; case "warning" -> "high"; default -> "default"; })
            .header("Tags", "resolved".equals(message.status()) ? "white_check_mark" : "warning");
        if (config.get("token") instanceof String token && !token.isEmpty()) builder.header("Authorization", "Bearer " + token);
        return builder.POST(HttpRequest.BodyPublishers.ofString(message.body(), StandardCharsets.UTF_8)).build();
    }

    private HttpRequest telegram(Map<String, Object> config, Models.NotificationMessage message) throws java.io.IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat_id", config.get("chatId"));
        body.put("text", message.title() + "\n" + message.body());
        return HttpRequest.newBuilder(URI.create(telegramBase + "/bot" + config.get("botToken") + "/sendMessage")).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
    }

    private HttpRequest webhook(Map<String, Object> config, Models.NotificationMessage message) throws java.io.IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", message.title());
        body.put("message", message.body());
        body.put("severity", message.severity());
        body.put("status", message.status());
        body.put("sentAt", Instant.now().toString());
        String json = mapper.writeValueAsString(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(config.get("url").toString())).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json");
        if (config.get("secret") instanceof String secret && !secret.isEmpty()) builder.header("X-Signature", "sha256=" + hmac(secret, json));
        return builder.POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
    }

    public static String hmac(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException(error);
        }
    }

    private static String ascii(String value) { return value.replaceAll("[^\\x20-\\x7E]", "?"); }
}
