package com.apphub.administration.domain;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Reglas de validación puras. */
public final class Validation {
    private static final Pattern IMAGE = Pattern.compile("^[a-z0-9][a-z0-9./_:-]*@sha256:[a-f0-9]{64}$");
    private static final Pattern GIT_SHA = Pattern.compile("^[a-f0-9]{40}$");
    private static final Pattern USERNAME = Pattern.compile("^[a-z0-9._-]{3,40}$");
    private static final Pattern UUID = Pattern.compile("(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    public static final Set<String> DEPLOYMENT_ACTIONS = Set.of("start", "stop", "restart", "shutdown", "pause", "unpause");
    public static final Set<String> HOST_OPERATIONS = Set.of("docker-prune", "reboot", "shutdown", "refresh-images", "run-backup", "restore-test");
    public static final Set<String> SEVERITIES = Set.of("info", "warning", "critical");
    public static final Set<String> CHANNEL_TYPES = Set.of("ntfy", "telegram", "email", "webhook");
    public static final Map<String, List<String>> CHANNEL_REQUIRED = Map.of(
        "ntfy", List.of("url", "topic"), "telegram", List.of("botToken", "chatId"), "email", List.of("to"), "webhook", List.of("url"));
    public static final Map<String, Set<String>> CHANNEL_SECRETS = Map.of(
        "ntfy", Set.of("token"), "telegram", Set.of("botToken"), "email", Set.of("smtpPassword"), "webhook", Set.of("secret"));

    private Validation() {}

    public static String idempotencyKey(String key) {
        if (key == null || !UUID.matcher(key).matches()) throw AdministrationException.invalid("Idempotency-Key debe ser un UUID.");
        return key.toLowerCase(java.util.Locale.ROOT);
    }

    public static String uuid(String value) {
        if (value == null || !UUID.matcher(value).matches()) throw AdministrationException.invalid("Identificador inválido.");
        return value.toLowerCase(java.util.Locale.ROOT);
    }

    public static String image(String image) {
        if (image == null || !IMAGE.matcher(image).matches() || image.length() > 300) {
            throw AdministrationException.invalid("La imagen debe indicarse por digest inmutable (repo@sha256:...).");
        }
        return image;
    }

    public static String gitSha(String sha) {
        if (sha == null || !GIT_SHA.matcher(sha).matches()) throw AdministrationException.invalid("gitSha inválido.");
        return sha;
    }

    public static String username(String name) {
        if (name == null || !USERNAME.matcher(name).matches()) throw AdministrationException.invalid("Nombre de usuario inválido.");
        return name;
    }

    public static void password(String password) {
        if (password == null || password.length() < 12 || password.length() > 200) {
            throw AdministrationException.invalid("La contraseña debe tener entre 12 y 200 caracteres.");
        }
    }

    public static String severity(String severity) {
        if (severity == null || !SEVERITIES.contains(severity)) throw AdministrationException.invalid("Severidad inválida.");
        return severity;
    }

    public static String digestOf(String image) {
        int at = image == null ? -1 : image.indexOf('@');
        return at < 0 ? null : image.substring(at + 1);
    }

    public static int limit(Integer limit) {
        int value = limit == null ? 50 : limit;
        if (value < 1 || value > 200) throw AdministrationException.invalid("limit debe estar entre 1 y 200.");
        return value;
    }

    public static String encodeCursor(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static String decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) return null;
        try {
            return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException error) {
            throw AdministrationException.invalid("Cursor inválido.");
        }
    }
}
