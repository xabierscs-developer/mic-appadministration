package com.apphub.administration.domain;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DomainTest {
    private static Catalog.AppDef app(String id, String... deps) {
        List<Catalog.DependencyRef> refs = java.util.Arrays.stream(deps).flatMap(dep -> java.util.stream.Stream.of(
            new Catalog.DependencyRef(dep, "pre", true), new Catalog.DependencyRef(dep, "pro", true))).toList();
        return new Catalog.AppDef(id, id, null, refs, List.of(
            new Catalog.DeploymentDef(id, "pre", true, Catalog.Capabilities.all()), new Catalog.DeploymentDef(id, "pro", false, Catalog.Capabilities.all())));
    }

    @Test
    void topologicalOrderPutsDependenciesFirstAndReversesForStop() {
        DependencyResolver resolver = new DependencyResolver(List.of(app("db"), app("api", "db"), app("web", "api", "db")));
        assertThat(resolver.startOrderWithDependencies("web:pro")).containsExactly(List.of("db:pro"), List.of("api:pro"), List.of("web:pro"));
        assertThat(resolver.stopOrder(List.of("web:pre", "api:pre", "db:pre"))).containsExactly(List.of("web:pre"), List.of("api:pre"), List.of("db:pre"));
        assertThat(resolver.startOrder(List.of("api:pre", "db:pre"))).containsExactly(List.of("db:pre"), List.of("api:pre"));
    }

    @Test
    void independentAppsShareALevelAndDependentsAreTransitive() {
        DependencyResolver resolver = new DependencyResolver(List.of(app("db"), app("a", "db"), app("b", "db"), app("c", "a")));
        assertThat(resolver.startOrder(List.of("a:pro", "b:pro", "db:pro"))).containsExactly(List.of("db:pro"), List.of("a:pro", "b:pro"));
        assertThat(resolver.dependents("db:pro")).extracting(Catalog.DependencyRef::app).containsExactlyInAnyOrder("a", "b", "c");
        assertThat(resolver.transitive("c:pro")).extracting(Catalog.DependencyRef::app).containsExactly("a", "db");
    }

    @Test
    void circularDependenciesAreRejected() {
        DependencyResolver resolver = new DependencyResolver(List.of(app("a", "b"), app("b", "a")));
        assertThatThrownBy(() -> resolver.startOrder(List.of("a:pro", "b:pro"))).isInstanceOf(AdministrationException.class);
    }

    @Test
    void rolesAreOrderedAndEnvironmentPermissionsCapTheGlobalRole() {
        assertThat(Role.ADMIN.atLeast(Role.DEPLOYER)).isTrue();
        assertThat(Role.OPERATOR.atLeast(Role.DEPLOYER)).isFalse();
        Actor actor = Actor.user("1", "ana", Role.ADMIN, null, Role.VIEWER, "127.0.0.1", "r");
        assertThat(actor.roleFor("pre")).isEqualTo(Role.ADMIN);
        assertThat(actor.roleFor("pro")).isEqualTo(Role.VIEWER);
        assertThat(Role.lifecycleRole("pre")).isEqualTo(Role.OPERATOR);
        assertThat(Role.lifecycleRole("pro")).isEqualTo(Role.ADMIN);
        assertThat(Role.releaseRole()).isEqualTo(Role.DEPLOYER);
    }

    @Test
    void ciTokenScopesAreEvaluatedPerEnvironmentAndDeployment() {
        Actor token = Actor.ciToken("t", "ci", Set.of("release:pre"), Set.of("libreria:pre"), null, null);
        assertThat(token.canReleaseTo(DeploymentId.parse("libreria:pre"))).isTrue();
        assertThat(token.canReleaseTo(DeploymentId.parse("libreria:pro"))).isFalse();
        assertThat(token.canReleaseTo(DeploymentId.parse("other:pre"))).isFalse();
    }

    @Test
    void imagesMustBePinnedByDigest() {
        assertThat(Validation.image("ghcr.io/acme/app@sha256:" + "a".repeat(64))).isNotNull();
        assertThatThrownBy(() -> Validation.image("ghcr.io/acme/app:latest")).isInstanceOf(AdministrationException.class);
        assertThatThrownBy(() -> Validation.idempotencyKey("no-es-uuid")).isInstanceOf(AdministrationException.class);
        assertThatThrownBy(() -> DeploymentId.parse("../etc:pro")).isInstanceOf(AdministrationException.class);
    }

    @Test
    void rateLimiterBlocksAfterTheMaximumAndRecoversAfterTheWindow() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(2, Duration.ofMinutes(1), Duration.ofMinutes(1), clock);
        assertThat(limiter.tryAcquire("k")).isTrue();
        assertThat(limiter.tryAcquire("k")).isTrue();
        assertThat(limiter.tryAcquire("k")).isFalse();
        assertThat(limiter.tryAcquire("other")).isTrue();
        clock.advance(Duration.ofMinutes(2));
        assertThat(limiter.tryAcquire("k")).isTrue();
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-12T10:00:00Z");

        void advance(Duration duration) { now = now.plus(duration); }

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
