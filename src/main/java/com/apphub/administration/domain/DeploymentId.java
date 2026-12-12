package com.apphub.administration.domain;

import java.util.regex.Pattern;

public record DeploymentId(String app, String environment) {
    private static final Pattern FORMAT = Pattern.compile("^([a-z0-9]+(?:-[a-z0-9]+)*):(pre|pro)$");
    private static final Pattern APP = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    public static DeploymentId parse(String value) {
        var matcher = FORMAT.matcher(value == null ? "" : value);
        if (!matcher.matches()) throw AdministrationException.invalid("Identificador de despliegue inválido.");
        return new DeploymentId(matcher.group(1), matcher.group(2));
    }

    public static DeploymentId of(String app, String environment) {
        if (app == null || !APP.matcher(app).matches() || !isEnvironment(environment)) {
            throw AdministrationException.notFound("Aplicación o entorno inexistente.");
        }
        return new DeploymentId(app, environment);
    }

    public static boolean isEnvironment(String value) { return "pre".equals(value) || "pro".equals(value); }

    public static String requireEnvironment(String value) {
        if (!isEnvironment(value)) throw AdministrationException.invalid("El entorno debe ser pre o pro.");
        return value;
    }

    @Override
    public String toString() { return app + ":" + environment; }
}
