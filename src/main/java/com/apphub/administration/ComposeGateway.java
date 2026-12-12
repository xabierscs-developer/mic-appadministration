package com.apphub.administration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ComposeGateway {
    private final Path directory;
    private final ObjectMapper mapper;

    public ComposeGateway(@Value("${admin.hub-root}") String hubRoot, ObjectMapper mapper) {
        this.directory = Path.of(hubRoot).toAbsolutePath().normalize().resolve("apps/libreria-punto-aparte");
        this.mapper = mapper;
    }

    // Los argumentos proceden del catálogo y de acciones cerradas.
    List<String> arguments(String environment, List<String> action) {
        if (!List.of("pre", "pro").contains(environment)) throw new ApiException(404, "Entorno inexistente.");
        List<String> args = new ArrayList<>(List.of("docker", "compose", "--project-name", "libreria-" + environment,
            "--env-file", ".env." + environment, "-f", "compose.yaml"));
        if (environment.equals("pre")) args.addAll(List.of("-f", "compose.pre.yaml"));
        args.addAll(action);
        return args;
    }

    protected String command(String environment, List<String> action, int timeoutSeconds) throws IOException, InterruptedException {
        Path output = Files.createTempFile("appadministration-", ".log");
        Process process = null;
        try {
            process = new ProcessBuilder(arguments(environment, action)).directory(directory.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) throw new IOException("Compose timeout");
            if (process.exitValue() != 0) throw new IOException("Compose exit " + process.exitValue());
            if (Files.size(output) > 1024 * 1024) throw new IOException("Compose output limit");
            return Files.readString(output, StandardCharsets.UTF_8);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            Files.deleteIfExists(output);
        }
    }

    public Models.Deployment inspect(String appId, String environment) throws IOException, InterruptedException {
        String output = command(environment, List.of("ps", "--all", "--format", "json"), 10).trim();
        Map<String, JsonNode> rows = new HashMap<>();
        if (output.startsWith("[")) {
            for (JsonNode row : mapper.readTree(output)) rows.put(row.path("Service").asText(), row);
        } else if (!output.isEmpty()) {
            for (String line : output.split("\\R")) {
                JsonNode row = mapper.readTree(line);
                rows.put(row.path("Service").asText(), row);
            }
        }
        List<Models.Service> services = List.of(new Models.Service("app", serviceState(rows.get("app"))),
            new Models.Service("mysql", serviceState(rows.get("mysql"))));
        String state = "degraded";
        if (services.stream().allMatch(service -> service.state().equals("running"))) state = "running";
        if (services.stream().allMatch(service -> service.state().equals("stopped"))) state = "stopped";
        return new Models.Deployment(appId, environment, state, services, Instant.now(), null);
    }

    private String serviceState(JsonNode row) {
        if (row == null || List.of("exited", "dead", "created").contains(row.path("State").asText())) return "stopped";
        if (row.path("Health").asText().equals("unhealthy")) return "unhealthy";
        if (row.path("Health").asText().equals("starting") || row.path("State").asText().equals("restarting")) return "starting";
        if (row.path("State").asText().equals("running")) return "running";
        return "unknown";
    }

    public void run(String appId, String environment, String action) throws IOException, InterruptedException {
        List<String> args = switch (action) {
            case "start" -> List.of("up", "-d", "--no-build", "--wait", "--wait-timeout", "180");
            case "stop" -> List.of("stop", "app");
            case "restart" -> List.of("restart", "--no-deps", "app");
            case "shutdown" -> List.of("stop");
            default -> throw new ApiException(400, "Acción inválida.");
        };
        command(environment, args, 240);
        if (action.equals("stop") || action.equals("shutdown")) return;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
        while (System.nanoTime() < deadline) {
            if (inspect(appId, environment).state().equals("running")) return;
            Thread.sleep(2000);
        }
        throw new IOException("Deployment health timeout");
    }
}
