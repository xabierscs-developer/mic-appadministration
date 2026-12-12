package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.time.*;
import java.util.*;

/** Traduce el estado del executor al vocabulario del contrato. */
final class StatusMapper {
    private StatusMapper() {}

    static String catalogState(String runtimeState) {
        return switch (runtimeState == null ? "" : runtimeState) {
            case "running", "stopped", "paused", "degraded" -> runtimeState;
            default -> "unknown";
        };
    }

    static String deploymentState(String runtimeState) {
        String state = catalogState(runtimeState);
        return state.equals("paused") ? "degraded" : state;
    }

    static String serviceState(Models.ServiceStatus service) {
        String state = service.state() == null ? "" : service.state();
        String health = service.health() == null ? "" : service.health();
        if (health.equals("unhealthy")) return "unhealthy";
        if (health.equals("starting") || state.equals("restarting") || state.equals("starting")) return "starting";
        return switch (state) {
            case "running" -> "running";
            case "exited", "stopped", "dead", "created", "paused" -> "stopped";
            default -> "unknown";
        };
    }

    static String health(Models.RuntimeStatus status) {
        if (status == null) return "unknown";
        String state = catalogState(status.state());
        if (state.equals("unknown") || state.equals("stopped") || state.equals("paused")) return "unknown";
        boolean unhealthy = status.services().stream().anyMatch(s -> "unhealthy".equals(s.health()));
        if (unhealthy) return "unhealthy";
        if (state.equals("degraded") || status.services().stream().anyMatch(s -> !"running".equals(s.state()))) return "degraded";
        return "healthy";
    }

    static String image(Models.RuntimeStatus status) {
        if (status == null) return null;
        return status.services().stream().filter(s -> s.imageDigest() != null && !s.imageDigest().isBlank()).findFirst()
            .map(s -> repository(s.image()) + "@" + s.imageDigest()).orElse(null);
    }

    static String version(Models.RuntimeStatus status) {
        if (status == null) return null;
        return status.services().stream().map(Models.ServiceStatus::image).filter(Objects::nonNull).map(image -> {
            int at = image.indexOf('@');
            String name = at >= 0 ? image.substring(0, at) : image;
            int colon = name.lastIndexOf(':');
            return colon > name.lastIndexOf('/') ? name.substring(colon + 1) : null;
        }).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static String repository(String image) {
        if (image == null) return "";
        int at = image.indexOf('@');
        String name = at >= 0 ? image.substring(0, at) : image;
        int colon = name.lastIndexOf(':');
        return colon > name.lastIndexOf('/') ? name.substring(0, colon) : name;
    }
}