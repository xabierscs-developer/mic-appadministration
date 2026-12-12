package com.apphub.administration.domain;

import java.util.Set;

/** Quien ejecuta una acción: usuario con sesión, token CI, sistema (scheduler) o Alertmanager. */
public record Actor(Type type, String id, String name, Role role, Role preRole, Role proRole,
                    Set<String> scopes, Set<String> deploymentIds, String ip, String requestId) {
    public enum Type {
        USER("user"), CI_TOKEN("ci-token"), SYSTEM("system"), ALERTMANAGER("alertmanager");

        private final String wire;

        Type(String wire) { this.wire = wire; }

        public String wire() { return wire; }
    }

    public static Actor user(String id, String name, Role role, Role pre, Role pro, String ip, String requestId) {
        return new Actor(Type.USER, id, name, role, Role.min(role, pre == null ? role : pre),
            Role.min(role, pro == null ? role : pro), Set.of(), Set.of(), ip, requestId);
    }

    public static Actor ciToken(String id, String name, Set<String> scopes, Set<String> deploymentIds, String ip, String requestId) {
        return new Actor(Type.CI_TOKEN, id, "token:" + name, Role.VIEWER, Role.VIEWER, Role.VIEWER, scopes, deploymentIds, ip, requestId);
    }

    public static Actor system() {
        return new Actor(Type.SYSTEM, "system", "system", Role.ADMIN, Role.ADMIN, Role.ADMIN, Set.of(), Set.of(), null, null);
    }

    public static Actor alertmanager(String ip, String requestId) {
        return new Actor(Type.ALERTMANAGER, "alertmanager", "alertmanager", Role.VIEWER, Role.VIEWER, Role.VIEWER, Set.of(), Set.of(), ip, requestId);
    }

    public Actor withRequest(String newIp, String newRequestId) {
        return new Actor(type, id, name, role, preRole, proRole, scopes, deploymentIds, newIp, newRequestId);
    }

    public Role roleFor(String environment) { return "pre".equals(environment) ? preRole : proRole; }

    public boolean isCi() { return type == Type.CI_TOKEN; }

    public boolean isUser() { return type == Type.USER; }

    public boolean canReleaseTo(DeploymentId deployment) {
        return scopes.contains("release:" + deployment.environment())
            && (deploymentIds.isEmpty() || deploymentIds.contains(deployment.toString()));
    }
}
