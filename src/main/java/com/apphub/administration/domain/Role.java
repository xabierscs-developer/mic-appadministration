package com.apphub.administration.domain;

import java.util.Locale;

/** Jerarquía viewer &lt; operator &lt; deployer &lt; admin. */
public enum Role {
    VIEWER, OPERATOR, DEPLOYER, ADMIN;

    public String wire() { return name().toLowerCase(Locale.ROOT); }

    public boolean atLeast(Role other) { return compareTo(other) >= 0; }

    public static Role min(Role a, Role b) { return a.compareTo(b) <= 0 ? a : b; }

    public static Role parse(String value) {
        if (value == null) throw AdministrationException.invalid("Rol inválido.");
        try {
            return valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw AdministrationException.invalid("Rol inválido.");
        }
    }

    /** Rol mínimo para arrancar, parar, reiniciar, apagar, pausar o reanudar: operator en PRE, admin en PRO. */
    public static Role lifecycleRole(String environment) { return "pre".equals(environment) ? OPERATOR : ADMIN; }

    /** Release y rollback requieren deployer en ambos entornos. */
    public static Role releaseRole() { return DEPLOYER; }
}
