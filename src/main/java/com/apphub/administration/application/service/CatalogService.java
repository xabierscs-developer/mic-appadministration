package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

import java.util.stream.Collectors;

public class CatalogService implements CatalogUseCase {
    private final CatalogProvider catalog;
    private final RuntimePort runtime;
    private final Repositories.Operations operations;
    private final Repositories.Releases releases;
    private final AuditLog audit;
    private final Clock clock;

    public CatalogService(CatalogProvider catalog, RuntimePort runtime, Repositories.Operations operations,
                          Repositories.Releases releases, AuditLog audit, Clock clock) {
        this.catalog = catalog;
        this.runtime = runtime;
        this.operations = operations;
        this.releases = releases;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public List<Catalog.ApplicationView> applications(Actor actor) {
        audit.requireViewer(actor);
        return catalog.apps().stream().map(app -> new Catalog.ApplicationView(app.id(), app.name(),
            app.deployments().stream().map(def -> viewOrUnknown(def)).toList())).toList();
    }

    @Override
    public Catalog.DeploymentView deployment(Actor actor, DeploymentId id) {
        audit.requireViewer(actor);
        return view(catalog.deployment(id), runtime.status(id.toString()));
    }

    private Catalog.DeploymentView viewOrUnknown(Catalog.DeploymentDef def) {
        try {
            return view(def, runtime.status(def.id()));
        } catch (AdministrationException error) {
            return view(def, null);
        }
    }

    private Catalog.DeploymentView view(Catalog.DeploymentDef def, Models.RuntimeStatus status) {
        List<Catalog.ServiceView> services = status == null ? List.of()
            : status.services().stream().map(s -> new Catalog.ServiceView(s.name(), StatusMapper.serviceState(s))).toList();
        String active = operations.activeFor(Models.Scope.DEPLOYMENT, def.app(), def.environment()).map(Models.Operation::id).orElse(null);
        String image = StatusMapper.image(status);
        if (image == null) image = releases.current(def.id()).map(Models.Release::image).orElse(null);
        return new Catalog.DeploymentView(def.app(), def.environment(), status == null ? "unknown" : StatusMapper.deploymentState(status.state()),
            services, clock.instant(), def.capabilities(), image, active);
    }

    private Catalog.CatalogDeployment catalogDeployment(Catalog.DeploymentDef def) {
        Models.RuntimeStatus status = null;
        try {
            status = runtime.status(def.id());
        } catch (AdministrationException error) {
            // El estado queda como unknown si el executor no responde.
        }
        String active = operations.activeFor(Models.Scope.DEPLOYMENT, def.app(), def.environment()).map(Models.Operation::id).orElse(null);
        Models.Release current = releases.current(def.id()).orElse(null);
        String image = StatusMapper.image(status);
        if (image == null && current != null) image = current.image();
        Instant deployedAt = current != null && current.finishedAt() != null ? current.finishedAt()
            : status == null ? null : status.services().stream().map(Models.ServiceStatus::startedAt).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
        return new Catalog.CatalogDeployment(def.id(), def.environment(), status == null ? "unknown" : StatusMapper.catalogState(status.state()),
            StatusMapper.health(status), StatusMapper.version(status), Validation.digestOf(image), deployedAt, def.capabilities(), active, clock.instant());
    }

    private Catalog.CatalogApplication toCatalog(Catalog.AppDef app, String environment) {
        return new Catalog.CatalogApplication(app.id(), app.name(), app.repository(), app.dependsOn(),
            app.deployments().stream().filter(d -> environment == null || d.environment().equals(environment))
                .map(this::catalogDeployment).toList());
    }

    @Override
    public Models.Page<Catalog.CatalogApplication> catalog(Actor actor, String query, String environment, Integer limit, String cursor) {
        audit.requireViewer(actor);
        int size = Validation.limit(limit);
        if (environment != null) DeploymentId.requireEnvironment(environment);
        String after = Validation.decodeCursor(cursor);
        String needle = query == null ? "" : query.toLowerCase(Locale.ROOT);
        List<Catalog.AppDef> matching = catalog.apps().stream()
            .filter(app -> needle.isEmpty() || app.id().contains(needle) || app.name().toLowerCase(Locale.ROOT).contains(needle))
            .filter(app -> environment == null || app.deployments().stream().anyMatch(d -> d.environment().equals(environment)))
            .filter(app -> after == null || app.id().compareTo(after) > 0)
            .sorted(Comparator.comparing(Catalog.AppDef::id)).limit(size + 1L).toList();
        boolean more = matching.size() > size;
        List<Catalog.AppDef> page = more ? matching.subList(0, size) : matching;
        return new Models.Page<>(page.stream().map(app -> toCatalog(app, environment)).toList(),
            more ? Validation.encodeCursor(page.get(page.size() - 1).id()) : null);
    }

    @Override
    public Catalog.CatalogApplication application(Actor actor, String app) {
        audit.requireViewer(actor);
        return toCatalog(catalog.app(app), null);
    }

    @Override
    public Catalog.DependencyGraph dependencies(Actor actor, String app, String environment) {
        audit.requireViewer(actor);
        DeploymentId id = DeploymentId.of(app, DeploymentId.requireEnvironment(environment));
        catalog.deployment(id);
        DependencyResolver resolver = catalog.resolver();
        List<List<String>> start = resolver.startOrderWithDependencies(id.toString());
        List<List<String>> stop = new ArrayList<>(start);
        Collections.reverse(stop);
        return new Catalog.DependencyGraph(app, environment, resolver.transitive(id.toString()), resolver.dependents(id.toString()), start, stop);
    }

    @Override
    public Catalog.HealthReport health(Actor actor, DeploymentId id) {
        audit.requireViewer(actor);
        catalog.deployment(id);
        Models.RuntimeStatus status = runtime.status(id.toString());
        Instant now = clock.instant();
        List<Catalog.HealthCheck> checks = status.services().stream().map(service -> {
            String state = StatusMapper.serviceState(service);
            String health = switch (state) {
                case "running" -> "healthy";
                case "unhealthy" -> "unhealthy";
                case "starting" -> "degraded";
                default -> "unknown";
            };
            return new Catalog.HealthCheck("container", service.name(), health,
                service.state() + (service.health() == null || service.health().isBlank() ? "" : "/" + service.health()), null, now);
        }).collect(Collectors.toList());
        return new Catalog.HealthReport(id.toString(), StatusMapper.health(status), checks, now);
    }

    @Override
    public List<Models.VersionInfo> versions(Actor actor, DeploymentId id) {
        audit.requireViewer(actor);
        catalog.deployment(id);
        List<Models.Release> succeeded = releases.succeeded(id.toString());
        String current = releases.current(id.toString()).map(Models.Release::image).orElse(null);
        Map<String, List<Models.Release>> byImage = new LinkedHashMap<>();
        succeeded.forEach(release -> byImage.computeIfAbsent(release.image(), k -> new ArrayList<>()).add(release));
        List<Models.VersionInfo> result = new ArrayList<>();
        byImage.forEach((image, list) -> {
            Models.Release latest = list.stream().max(Comparator.comparing(Models.Release::createdAt)).orElseThrow();
            Instant first = list.stream().map(Models.Release::createdAt).min(Comparator.naturalOrder()).orElseThrow();
            result.add(new Models.VersionInfo(image, null, latest.gitSha(), first, latest.finishedAt(), latest.id(), image.equals(current)));
        });
        result.sort(Comparator.comparing(Models.VersionInfo::firstDeployedAt).reversed());
        return result;
    }
}