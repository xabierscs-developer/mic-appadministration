package com.apphub.administration.adapters.out.runtime;

import com.apphub.administration.application.port.out.RuntimePort;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Catalog;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Cliente HTTP del servicio executor. Es el único camino hacia los contenedores. */
public class ExecutorHttpRuntime implements RuntimePort {
    private static final Pattern ERROR = Pattern.compile("(?i)\\b(error|fatal|panic|exception)\\b");
    private static final Pattern WARN = Pattern.compile("(?i)\\b(warn|warning)\\b");
    private static final Pattern DEBUG = Pattern.compile("(?i)\\b(debug|trace)\\b");
    private final URI base;
    private final Supplier<String> token;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final Duration timeout;

    public ExecutorHttpRuntime(URI base, Supplier<String> token, ObjectMapper mapper, Duration timeout) {
        this.base = base;
        this.token = token;
        this.mapper = mapper;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Lee el token de un fichero en cada petición, para admitir rotación sin reiniciar. */
    public static Supplier<String> tokenFile(Path file) {
        return () -> {
            try {
                return Files.readString(file, StandardCharsets.UTF_8).trim();
            } catch (IOException error) {
                throw AdministrationException.unavailable("No se puede leer el token del executor.");
            }
        };
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base.toString().replaceAll("/+$", "") + path)).timeout(timeout)
            .header("Authorization", "Bearer " + token.get()).header("Accept", "application/json");
    }

    private JsonNode send(HttpRequest request) {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return check(response.statusCode(), response.body());
        } catch (IOException error) {
            throw AdministrationException.unavailable("El executor no responde.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw AdministrationException.unavailable("Petición interrumpida.");
        }
    }

    /** Los errores del executor son {"error":"...","code":"..."} (code opcional). */
    private String reason(String body) {
        try {
            String text = body == null || body.isBlank() ? "" : mapper.readTree(body).path("error").asText("");
            return text.isBlank() ? "" : ": " + (text.length() > 300 ? text.substring(0, 300) : text);
        } catch (IOException error) {
            return "";
        }
    }

    private JsonNode check(int status, String body) throws IOException {
        if (status == 404) throw AdministrationException.notFound("Recurso inexistente en el executor.");
        if (status == 409) throw AdministrationException.conflict("El executor rechazó la petición por conflicto" + reason(body) + ".");
        if (status == 400 || status == 422) throw AdministrationException.invalid("El executor rechazó la petición" + reason(body) + ".");
        if (status < 200 || status >= 300) throw AdministrationException.unavailable("El executor respondió " + status + ".");
        return body == null || body.isBlank() ? mapper.createObjectNode() : mapper.readTree(body);
    }

    private JsonNode get(String path) { return send(request(path).GET().build()); }

    private JsonNode post(String path, ObjectNode body) {
        return send(request(path).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build());
    }

    private ObjectNode body() { return mapper.createObjectNode(); }

    /** Formato del executor: {"apps":[{id,name,repo,dependsOn:[appId],environments:{env:{project,autostart,capabilities:[..]}}}],...}. */
    @Override
    public List<Catalog.AppDef> catalog() {
        JsonNode apps = get("/v1/catalog").path("apps");
        Map<String, Set<String>> environmentsByApp = new HashMap<>();
        for (JsonNode app : apps) {
            Set<String> names = new TreeSet<>();
            app.path("environments").fieldNames().forEachRemaining(names::add);
            environmentsByApp.put(app.path("id").asText(), names);
        }
        List<Catalog.AppDef> result = new ArrayList<>();
        for (JsonNode app : apps) {
            String id = app.path("id").asText();
            List<Catalog.DeploymentDef> deployments = new ArrayList<>();
            List<Catalog.DependencyRef> deps = new ArrayList<>();
            for (String environment : environmentsByApp.get(id)) {
                JsonNode env = app.path("environments").path(environment);
                Set<String> capabilities = new HashSet<>();
                env.path("capabilities").forEach(c -> capabilities.add(c.asText()));
                // selfManaged: la plataforma no se detiene/reinicia a si misma, solo admite release/rollback.
                boolean lifecycle = !env.path("selfManaged").asBoolean(false);
                deployments.add(new Catalog.DeploymentDef(id, environment, env.path("autostart").asBoolean(false),
                    new Catalog.Capabilities(lifecycle, lifecycle, lifecycle, lifecycle && capabilities.contains("pause"), true),
                    env.path("project").asText(null)));
                // dependsOn del executor son ids de aplicacion y se resuelven en el mismo entorno.
                for (JsonNode dep : app.path("dependsOn")) {
                    if (environmentsByApp.getOrDefault(dep.asText(), Set.of()).contains(environment)) {
                        deps.add(new Catalog.DependencyRef(dep.asText(), environment, true));
                    }
                }
            }
            result.add(new Catalog.AppDef(id, app.path("name").asText(id), app.path("repo").asText(null), deps, deployments));
        }
        return result;
    }
    private static Instant instant(JsonNode node) {
        try {
            return node == null || node.isNull() || node.isMissingNode() || node.asText().isBlank() ? null : Instant.parse(node.asText());
        } catch (java.time.format.DateTimeParseException error) {
            return null;
        }
    }

    @Override
    public Models.RuntimeStatus status(String deploymentId) {
        JsonNode root = get("/v1/deployments/" + deploymentId + "/status");
        List<Models.ServiceStatus> services = new ArrayList<>();
        for (JsonNode s : root.path("services")) {
            services.add(new Models.ServiceStatus(s.path("name").asText(), s.path("state").asText("unknown"), health(s.path("health").asText(null)),
                s.path("image").asText(null), s.path("imageDigest").asText(null), instant(s.path("startedAt")), s.path("restarts").asInt(0)));
        }
        return new Models.RuntimeStatus(root.path("state").asText("missing"), services);
    }

    @Override
    public String submitAction(String deploymentId, String action, String requestId) {
        return operationId(post("/v1/deployments/" + deploymentId + "/actions", body().put("action", action).put("requestId", requestId)));
    }

    @Override
    public String submitRelease(String deploymentId, String image, String requestId) {
        return operationId(post("/v1/deployments/" + deploymentId + "/release", body().put("image", image).put("requestId", requestId)));
    }

    @Override
    public String submitRollback(String deploymentId, String image, String requestId) {
        return operationId(post("/v1/deployments/" + deploymentId + "/rollback", body().put("image", image).put("requestId", requestId)));
    }

    @Override
    public String submitHostOperation(String operation, String requestId) {
        return operationId(post("/v1/host/operations", body().put("op", operation).put("requestId", requestId)));
    }

    private String operationId(JsonNode node) {
        String id = node.path("operationId").asText(null);
        if (id == null || id.isBlank()) throw AdministrationException.unavailable("Respuesta inválida del executor.");
        return id;
    }

    @Override
    public Models.RuntimeOperation operation(String operationId) {
        JsonNode root = get("/v1/operations/" + URLEncoder.encode(operationId, StandardCharsets.UTF_8));
        String state = root.path("state").asText("pending");
        return new Models.RuntimeOperation(state.equals("pending") ? "pending" : state, root.path("message").asText(null),
            instant(root.path("startedAt")), instant(root.path("finishedAt")), root.path("rolledBackTo").asText(null));
    }

    private static String health(String value) { return value == null || value.equals("none") || value.isBlank() ? null : value; }

    /** Formato del executor: {"services":[{service,cpu:"1.5%",memUsage:"10MiB / 1GiB",memPercent,netIO,blockIO}]} (salida de docker stats). */
    @Override
    public List<Models.ServiceStats> stats(String deploymentId) {
        List<Models.ServiceStats> result = new ArrayList<>();
        for (JsonNode s : get("/v1/deployments/" + deploymentId + "/stats").path("services")) {
            String name = s.path("service").asText();
            String[] memory = s.path("memUsage").asText("").split("/");
            Double limit = memory.length > 1 ? bytes(memory[1]) : null;
            Double used = memory.length > 0 ? bytes(memory[0]) : null;
            Double cpu = percent(s.path("cpu").asText(""));
            result.add(new Models.ServiceStats(name, name, cpu == null ? 0 : cpu, used == null ? 0 : used.longValue(),
                limit == null || limit == 0 ? null : limit.longValue(), null, null));
        }
        return result;
    }

    private static final Pattern QUANTITY = Pattern.compile("^\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([A-Za-z]*)\\s*$");

    public static Double percent(String text) {
        String value = text.trim();
        if (value.endsWith("%")) value = value.substring(0, value.length() - 1);
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException error) {
            return null;
        }
    }

    /** Convierte cantidades de docker ("1.5kB", "10MiB", "126B") a bytes. */
    public static Double bytes(String text) {
        Matcher m = QUANTITY.matcher(text);
        if (!m.matches()) return null;
        double value = Double.parseDouble(m.group(1));
        double factor = switch (m.group(2).toLowerCase(java.util.Locale.ROOT)) {
            case "", "b" -> 1;
            case "kb" -> 1e3;
            case "mb" -> 1e6;
            case "gb" -> 1e9;
            case "tb" -> 1e12;
            case "kib" -> 1024d;
            case "mib" -> 1024d * 1024;
            case "gib" -> 1024d * 1024 * 1024;
            case "tib" -> 1024d * 1024 * 1024 * 1024;
            default -> Double.NaN;
        };
        return Double.isNaN(factor) ? null : value * factor;
    }
    /** Formato del executor: {"uptimeSeconds":n,"temperatures":[{chip,label,celsius}],"power":null}. */
    @Override
    public Models.HostInfo hostInfo() {
        JsonNode root = get("/v1/host/info");
        List<Models.Sensor> sensors = new ArrayList<>();
        for (JsonNode t : root.path("temperatures")) {
            String chip = t.path("chip").asText("");
            String label = t.path("label").asText("sensor");
            sensors.add(new Models.Sensor(chip.isBlank() ? label : chip + " " + label, t.path("celsius").asDouble()));
        }
        JsonNode power = root.path("power");
        Double watts = power.isNumber() ? Double.valueOf(power.asDouble()) : null;
        return new Models.HostInfo(root.path("uptimeSeconds").asLong(), sensors, watts);
    }
    @Override
    public void streamLogs(String deploymentId, Models.LogQuery query, Consumer<Models.LogEntry> sink, BooleanSupplier cancelled) {
        StringBuilder path = new StringBuilder("/v1/deployments/").append(deploymentId).append("/logs?tail=").append(query.tail())
            .append("&follow=").append(query.follow());
        if (query.since() != null) path.append("&since=").append(URLEncoder.encode(query.since(), StandardCharsets.UTF_8));
        if (query.service() != null) path.append("&service=").append(URLEncoder.encode(query.service(), StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(base.toString().replaceAll("/+$", "") + path))
            .header("Authorization", "Bearer " + token.get()).header("Accept", "text/event-stream").GET().build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException error) {
            throw AdministrationException.unavailable("El executor no responde.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw AdministrationException.unavailable("Petición interrumpida.");
        }
        try (InputStream stream = response.body()) {
            if (response.statusCode() == 404) throw AdministrationException.notFound("Despliegue inexistente en el executor.");
            if (response.statusCode() != 200) throw AdministrationException.unavailable("El executor respondió " + response.statusCode() + ".");
            Thread watcher = Thread.ofVirtual().start(() -> {
                try {
                    while (!cancelled.getAsBoolean()) Thread.sleep(500);
                    stream.close();
                } catch (InterruptedException | IOException ignored) {
                    // Fin normal del flujo.
                }
            });
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                String event = null;
                while (!cancelled.getAsBoolean() && (line = reader.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        event = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if ("error".equals(event)) throw AdministrationException.unavailable("El stream de logs del executor termino con error.");
                        parseLine(line.substring(5).trim(), sink);
                    } else if (line.isEmpty()) {
                        event = null;
                    }
                }
            } finally {
                watcher.interrupt();
            }
        } catch (IOException error) {
            if (!cancelled.getAsBoolean()) throw AdministrationException.unavailable("Se interrumpió el flujo de logs.");
        }
    }

    private void parseLine(String json, Consumer<Models.LogEntry> sink) {
        try {
            JsonNode node = mapper.readTree(json);
            String text = node.path("line").asText("");
            Instant ts = instant(node.path("ts"));
            sink.accept(new Models.LogEntry(ts == null ? Instant.now() : ts, node.path("service").asText("app"), level(text), text));
        } catch (IOException error) {
            // Línea malformada: se ignora.
        }
    }

    static String level(String text) {
        if (ERROR.matcher(text).find()) return "error";
        if (WARN.matcher(text).find()) return "warn";
        if (DEBUG.matcher(text).find()) return "debug";
        return "info";
    }
}
