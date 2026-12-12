package com.apphub.administration.adapters.in.rest;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.adapters.in.web.Views;
import com.apphub.administration.application.port.in.CatalogUseCase;
import com.apphub.administration.application.port.in.EnvironmentUseCase;
import com.apphub.administration.application.port.in.OperationUseCase;
import com.apphub.administration.application.port.in.ReleaseUseCase;
import com.apphub.administration.domain.Actor;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Catalog;
import com.apphub.administration.domain.DeploymentId;
import com.apphub.administration.domain.Models;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/administration/v1")
public class DeploymentsController {
    public record OperationBody(String action) {}

    public record ReleaseBody(String image, String gitSha, String ref, String runUrl) {}

    public record RollbackBody(String releaseId, String reason) {}

    public record ActivateBody(Integer ttlMinutes) {}

    private static final String BASE = "/api/administration/v1";
    private static final Set<String> BASIC_ACTIONS = Set.of("start", "stop", "restart", "shutdown");
    private final CatalogUseCase catalog;
    private final OperationUseCase operations;
    private final ReleaseUseCase releases;
    private final EnvironmentUseCase environments;

    public DeploymentsController(CatalogUseCase catalog, OperationUseCase operations, ReleaseUseCase releases, EnvironmentUseCase environments) {
        this.catalog = catalog;
        this.operations = operations;
        this.releases = releases;
        this.environments = environments;
    }

    private static Actor actor(HttpServletRequest request) { return AccessInterceptor.actor(request); }

    private ResponseEntity<Views.OperationView> accepted(OperationUseCase.Accepted accepted) {
        Models.Operation op = accepted.operation();
        ResponseEntity.BodyBuilder builder = ResponseEntity.accepted()
            .location(URI.create(BASE + "/apps/" + op.appId() + "/environments/" + op.environment() + "/operations/" + op.id()));
        if (!accepted.warnings().isEmpty()) builder.header("Warning", "199 - \"dependents: " + String.join(",", accepted.warnings()) + "\"");
        return builder.body(Views.operation(op));
    }

    @GetMapping("/apps")
    List<Catalog.ApplicationView> apps(HttpServletRequest request) { return catalog.applications(actor(request)); }

    @GetMapping("/apps/{appId}/environments/{environment}")
    Catalog.DeploymentView deployment(@PathVariable String appId, @PathVariable String environment, HttpServletRequest request) {
        return catalog.deployment(actor(request), DeploymentId.of(appId, environment));
    }

    @PostMapping("/apps/{appId}/environments/{environment}/operations")
    ResponseEntity<Views.OperationView> create(@PathVariable String appId, @PathVariable String environment,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody OperationBody body, HttpServletRequest request) {
        if (body == null || body.action() == null || !BASIC_ACTIONS.contains(body.action())) throw AdministrationException.invalid("Acción inválida.");
        return accepted(operations.create(actor(request), DeploymentId.of(appId, environment), body.action(), key));
    }

    @GetMapping("/apps/{appId}/environments/{environment}/operations/{operationId}")
    Views.OperationView operation(@PathVariable String appId, @PathVariable String environment, @PathVariable String operationId,
                                  HttpServletRequest request) {
        return Views.operation(operations.get(actor(request), DeploymentId.of(appId, environment), operationId));
    }

    @GetMapping("/applications")
    Models.Page<Catalog.CatalogApplication> applications(@RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String q, @RequestParam(required = false) String environment, HttpServletRequest request) {
        if (q != null && q.length() > 100) throw AdministrationException.invalid("q demasiado largo.");
        return catalog.catalog(actor(request), q, environment, limit, cursor);
    }

    @GetMapping("/applications/{app}")
    Catalog.CatalogApplication application(@PathVariable String app, HttpServletRequest request) { return catalog.application(actor(request), app); }

    @GetMapping("/applications/{app}/dependencies")
    Catalog.DependencyGraph dependencies(@PathVariable String app, @RequestParam String environment, HttpServletRequest request) {
        return catalog.dependencies(actor(request), app, environment);
    }

    @PostMapping("/deployments/{id}/pause")
    ResponseEntity<Views.OperationView> pause(@PathVariable String id, @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                              HttpServletRequest request) {
        return accepted(operations.create(actor(request), DeploymentId.parse(id), "pause", key));
    }

    @PostMapping("/deployments/{id}/unpause")
    ResponseEntity<Views.OperationView> unpause(@PathVariable String id, @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                HttpServletRequest request) {
        return accepted(operations.create(actor(request), DeploymentId.parse(id), "unpause", key));
    }

    @GetMapping("/environments")
    List<Catalog.EnvironmentStatus> environments(HttpServletRequest request) { return environments.list(actor(request)); }

    @PostMapping("/environments/pre/activate")
    ResponseEntity<Views.OperationView> activate(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                 @RequestBody(required = false) ActivateBody body, HttpServletRequest request) {
        return accepted(new OperationUseCase.Accepted(environments.activatePre(actor(request), key, body == null ? null : body.ttlMinutes()), List.of()));
    }

    @PostMapping("/environments/pre/deactivate")
    ResponseEntity<Views.OperationView> deactivate(@RequestHeader(value = "Idempotency-Key", required = false) String key, HttpServletRequest request) {
        return accepted(new OperationUseCase.Accepted(environments.deactivatePre(actor(request), key), List.of()));
    }

    @PostMapping("/deployments/{id}/releases")
    ResponseEntity<Views.OperationView> release(@PathVariable String id, @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                @RequestBody ReleaseBody body, HttpServletRequest request) {
        return accepted(releases.release(actor(request), DeploymentId.parse(id), key,
            new ReleaseUseCase.ReleaseCommand(body.image(), body.gitSha(), body.ref(), body.runUrl())));
    }

    @GetMapping("/deployments/{id}/releases")
    Models.Page<Models.Release> listReleases(@PathVariable String id, @RequestParam(required = false) Integer limit,
                                             @RequestParam(required = false) String cursor, HttpServletRequest request) {
        return releases.list(actor(request), DeploymentId.parse(id), limit, cursor);
    }

    @PostMapping("/deployments/{id}/rollback")
    ResponseEntity<Views.OperationView> rollback(@PathVariable String id, @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                 @RequestBody(required = false) RollbackBody body, HttpServletRequest request) {
        return accepted(releases.rollback(actor(request), DeploymentId.parse(id), key, body == null ? null : body.releaseId(),
            body == null ? null : body.reason()));
    }

    @GetMapping("/deployments/{id}/health")
    Catalog.HealthReport health(@PathVariable String id, HttpServletRequest request) {
        return catalog.health(actor(request), DeploymentId.parse(id));
    }

    @GetMapping("/deployments/{id}/versions")
    List<Models.VersionInfo> versions(@PathVariable String id, HttpServletRequest request) {
        return catalog.versions(actor(request), DeploymentId.parse(id));
    }
}
