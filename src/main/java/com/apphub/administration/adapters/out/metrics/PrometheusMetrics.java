package com.apphub.administration.adapters.out.metrics;

import com.apphub.administration.application.port.out.MetricsPort;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.DeploymentId;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Consulta la API HTTP de Prometheus. Sin URL configurada, {@code configured()} es false y las consultas fallan con UNAVAILABLE. */
public class PrometheusMetrics implements MetricsPort {
    private static final String IFACE = "device!~\"lo|veth.*|docker.*|br-.*\"";
    private static final String FS = "fstype!~\"tmpfs|overlay|squashfs|ramfs\"";
    private static final Pattern SAFE = Pattern.compile("^[a-zA-Z0-9_.-]{1,64}$");
    private final URI base;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    public PrometheusMetrics(URI base, ObjectMapper mapper) {
        this.base = base;
        this.mapper = mapper;
    }

    @Override
    public boolean configured() { return base != null; }

    private JsonNode call(String path) {
        if (base == null) throw AdministrationException.unavailable("Prometheus no está configurado.");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base.toString().replaceAll("/+$", "") + path)).timeout(Duration.ofSeconds(8)).GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) throw AdministrationException.unavailable("Prometheus respondió " + response.statusCode() + ".");
            JsonNode root = mapper.readTree(response.body());
            if (!"success".equals(root.path("status").asText())) throw AdministrationException.unavailable("Consulta rechazada por Prometheus.");
            return root.path("data");
        } catch (IOException error) {
            throw AdministrationException.unavailable("Prometheus no responde.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw AdministrationException.unavailable("Consulta interrumpida.");
        }
    }

    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private List<JsonNode> instant(String query) { return toList(call("/api/v1/query?query=" + enc(query)).path("result")); }

    private static List<JsonNode> toList(JsonNode array) {
        List<JsonNode> list = new ArrayList<>();
        array.forEach(list::add);
        return list;
    }

    private static double value(JsonNode sample) { return sample.path("value").path(1).asDouble(Double.NaN); }

    private Optional<Double> scalar(String query) {
        List<JsonNode> result = instant(query);
        if (result.isEmpty()) return Optional.empty();
        double value = value(result.get(0));
        return Double.isNaN(value) ? Optional.empty() : Optional.of(value);
    }

    @Override
    public Models.HostSample hostSample() {
        double cpu = scalar("100 - (avg(rate(node_cpu_seconds_total{mode=\"idle\"}[2m])) * 100)").orElse(0.0);
        int cores = scalar("count(count by (cpu) (node_cpu_seconds_total{mode=\"idle\"}))").orElse(1.0).intValue();
        long total = scalar("sum(node_memory_MemTotal_bytes)").orElse(0.0).longValue();
        long available = scalar("sum(node_memory_MemAvailable_bytes)").orElse(0.0).longValue();
        Long swap = scalar("sum(node_memory_SwapTotal_bytes) - sum(node_memory_SwapFree_bytes)").map(Double::longValue).orElse(null);
        List<Double> load = new ArrayList<>();
        for (String metric : List.of("node_load1", "node_load5", "node_load15")) {
            Optional<Double> sample = scalar(metric);
            if (sample.isEmpty()) {
                load = null;
                break;
            }
            load.add(sample.get());
        }
        List<Models.DiskUsage> disks = new ArrayList<>();
        for (JsonNode size : instant("node_filesystem_size_bytes{" + FS + "}")) {
            String mount = size.path("metric").path("mountpoint").asText();
            String device = size.path("metric").path("device").asText();
            if (mount.startsWith("/var/lib/docker") || mount.startsWith("/run") || mount.startsWith("/sys") || mount.startsWith("/proc")) continue;
            long sizeBytes = (long) value(size);
            scalar("node_filesystem_avail_bytes{mountpoint=\"" + mount.replace("\\", "\\\\").replace("\"", "\\\"") + "\",device=\"" + device + "\"}")
                .ifPresent(free -> disks.add(new Models.DiskUsage(mount, sizeBytes, sizeBytes - free.longValue())));
        }
        List<Models.NetworkUsage> network = new ArrayList<>();
        for (JsonNode rx : instant("rate(node_network_receive_bytes_total{" + IFACE + "}[2m])")) {
            String device = rx.path("metric").path("device").asText();
            double tx = scalar("rate(node_network_transmit_bytes_total{device=\"" + device + "\"}[2m])").orElse(0.0);
            network.add(new Models.NetworkUsage(device, value(rx), tx));
        }
        return new Models.HostSample(load, cpu, cores, total, Math.max(0, total - available), swap, disks, network);
    }

    private String hostQuery(String metric) {
        return switch (metric) {
            case "cpu" -> "100 - (avg(rate(node_cpu_seconds_total{mode=\"idle\"}[2m])) * 100)";
            case "memory" -> "sum(node_memory_MemTotal_bytes) - sum(node_memory_MemAvailable_bytes)";
            case "disk" -> "100 * (1 - node_filesystem_avail_bytes{mountpoint=\"/\"} / node_filesystem_size_bytes{mountpoint=\"/\"})";
            case "temperature" -> "max(node_hwmon_temp_celsius)";
            case "network-rx" -> "sum(rate(node_network_receive_bytes_total{" + IFACE + "}[2m]))";
            case "network-tx" -> "sum(rate(node_network_transmit_bytes_total{" + IFACE + "}[2m]))";
            case "power" -> "sum(rate(node_rapl_package_joules_total[2m]))";
            default -> throw AdministrationException.invalid("Métrica inválida.");
        };
    }

    private static String unit(String metric) {
        return switch (metric) {
            case "cpu", "disk" -> "percent";
            case "memory" -> "bytes";
            case "temperature" -> "celsius";
            case "power" -> "watts";
            default -> "bytes/s";
        };
    }

    private Models.MetricSeries range(String metric, String query, Instant from, Instant to, int step) {
        JsonNode data = call("/api/v1/query_range?query=" + enc(query) + "&start=" + from.getEpochSecond() + "&end=" + to.getEpochSecond() + "&step=" + step);
        List<Models.MetricPoint> points = new ArrayList<>();
        JsonNode first = data.path("result").path(0).path("values");
        for (JsonNode pair : first) {
            double v = pair.path(1).asDouble(Double.NaN);
            points.add(new Models.MetricPoint(Instant.ofEpochSecond((long) pair.path(0).asDouble()), Double.isNaN(v) ? null : v));
        }
        boolean available = !data.path("result").isEmpty();
        return new Models.MetricSeries(metric, unit(metric), from, to, step, available, points);
    }

    @Override
    public Models.MetricSeries hostSeries(String metric, Instant from, Instant to, int step) { return range(metric, hostQuery(metric), from, to, step); }

    @Override
    public Models.MetricSeries deploymentSeries(DeploymentId deployment, String project, String metric, String service, Instant from, Instant to, int step) {
        if (project == null || !SAFE.matcher(project).matches()) throw AdministrationException.invalid("Proyecto invalido.");
        String selector = "container_label_com_docker_compose_project=\"" + project + "\"";
        if (service != null) {
            if (!SAFE.matcher(service).matches()) throw AdministrationException.invalid("Servicio inválido.");
            selector += ",container_label_com_docker_compose_service=\"" + service + "\"";
        }
        String query = switch (metric) {
            case "cpu" -> "sum(rate(container_cpu_usage_seconds_total{" + selector + "}[2m])) * 100";
            case "memory" -> "sum(container_memory_working_set_bytes{" + selector + "})";
            case "network-rx" -> "sum(rate(container_network_receive_bytes_total{" + selector + "}[2m]))";
            case "network-tx" -> "sum(rate(container_network_transmit_bytes_total{" + selector + "}[2m]))";
            default -> throw AdministrationException.invalid("Métrica inválida.");
        };
        return range(metric, query, from, to, step);
    }

    @Override
    public Optional<Models.BackupMetrics> backupMetrics() {
        Optional<Double> last = scalar("max(backup_last_success_timestamp)");
        if (last.isEmpty()) return Optional.empty();
        Long size = scalar("max(backup_last_size_bytes)").map(Double::longValue).orElse(null);
        Instant restore = scalar("max(restore_test_last_success_timestamp)").map(v -> Instant.ofEpochSecond(v.longValue())).orElse(null);
        return Optional.of(new Models.BackupMetrics(Instant.ofEpochSecond(last.get().longValue()), size, restore));
    }
}
