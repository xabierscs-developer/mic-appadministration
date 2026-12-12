package com.apphub.administration.domain;

public class AdministrationException extends RuntimeException {
    public enum Reason {
        INVALID_REQUEST(400), UNAUTHORIZED(401), FORBIDDEN(403), NOT_FOUND(404), CONFLICT(409), TOO_MANY_REQUESTS(429), UNAVAILABLE(503);

        private final int status;

        Reason(int status) { this.status = status; }

        public int status() { return status; }
    }

    private final Reason reason;

    public AdministrationException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() { return reason; }

    public static AdministrationException invalid(String message) { return new AdministrationException(Reason.INVALID_REQUEST, message); }
    public static AdministrationException notFound(String message) { return new AdministrationException(Reason.NOT_FOUND, message); }
    public static AdministrationException conflict(String message) { return new AdministrationException(Reason.CONFLICT, message); }
    public static AdministrationException unavailable(String message) { return new AdministrationException(Reason.UNAVAILABLE, message); }
    public static AdministrationException forbidden(String message) { return new AdministrationException(Reason.FORBIDDEN, message); }
    public static AdministrationException unauthorized(String message) { return new AdministrationException(Reason.UNAUTHORIZED, message); }
}
