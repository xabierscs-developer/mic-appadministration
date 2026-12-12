package com.apphub.administration.adapters.in.rest;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.adapters.in.web.Views;
import com.apphub.administration.application.port.in.AuditUseCase;
import com.apphub.administration.application.port.in.HostUseCase;
import com.apphub.administration.domain.AdministrationException;
import com.apphub.administration.domain.Models;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/administration/v1")
public class HostController {
    public record HostBody(String operation, String confirm, String reauthPassword) {}

    public record BackupBody(String confirm, String reauthPassword) {}

    private final HostUseCase host;
    private final AuditUseCase audit;

    public HostController(HostUseCase host, AuditUseCase audit) {
        this.host = host;
        this.audit = audit;
    }

    private static ResponseEntity<Views.HostOperationView> accepted(Models.Operation operation) {
        return ResponseEntity.accepted().location(URI.create("/api/administration/v1/host/operations/" + operation.id())).body(Views.host(operation));
    }

    @PostMapping("/host/operations")
    ResponseEntity<Views.HostOperationView> create(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                   @RequestBody HostBody body, HttpServletRequest request) {
        return accepted(host.create(AccessInterceptor.actor(request), key, body.operation(), body.confirm(), body.reauthPassword()));
    }

    @GetMapping("/host/operations/{operationId}")
    Views.HostOperationView get(@PathVariable String operationId, HttpServletRequest request) {
        return Views.host(host.get(AccessInterceptor.actor(request), operationId));
    }

    @GetMapping("/backups")
    Models.BackupStatus backups(HttpServletRequest request) { return host.backupStatus(AccessInterceptor.actor(request)); }

    @PostMapping("/backups/run")
    ResponseEntity<Views.HostOperationView> run(@RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                @RequestBody BackupBody body, HttpServletRequest request) {
        if (!"run-backup".equals(body.confirm())) throw AdministrationException.invalid("confirm debe ser run-backup.");
        return accepted(host.create(AccessInterceptor.actor(request), key, "run-backup", body.confirm(), body.reauthPassword()));
    }

    @GetMapping("/audit")
    Models.Page<Views.AuditView> audit(@RequestParam(required = false) String actor, @RequestParam(required = false) String action,
            @RequestParam(required = false) String resource, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String result, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, HttpServletRequest request) {
        Models.AuditFilter filter = new Models.AuditFilter(actor, action, resource, from == null ? null : ObservabilityController.instant(from),
            to == null ? null : ObservabilityController.instant(to), result);
        return Views.page(audit.list(AccessInterceptor.actor(request), filter, limit, cursor), Views::audit);
    }
}
