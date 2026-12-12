package com.apphub.administration;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/administration/v1")
public class AdministrationController {
    private final AdminAccess access;
    private final OperationManager operations;
    private final boolean secureCookie;

    public AdministrationController(AdminAccess access, OperationManager operations,
                                    @Value("${admin.cookie-secure}") boolean secureCookie) {
        this.access = access;
        this.operations = operations;
        this.secureCookie = secureCookie;
    }

    @PostMapping("/session")
    Models.Session login(@Valid @RequestBody Models.LoginRequest input, HttpServletRequest request) {
        return access.login(request, input.password());
    }

    @GetMapping("/session")
    Models.Session session(HttpServletRequest request) { return access.current(request); }

    @DeleteMapping("/session")
    ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        request.getSession(false).invalidate();
        ResponseCookie cookie = ResponseCookie.from("admin_session", "").httpOnly(true).secure(secureCookie)
            .sameSite("Strict").path("/api/administration/v1").maxAge(0).build();
        return ResponseEntity.noContent().header("Set-Cookie", cookie.toString()).build();
    }

    @GetMapping("/apps")
    List<Models.Application> apps() { return operations.applications(); }

    @GetMapping("/apps/{appId}/environments/{environment}")
    Models.Deployment deployment(@PathVariable String appId, @PathVariable String environment)
            throws IOException, InterruptedException {
        return operations.deployment(appId, environment);
    }

    @PostMapping("/apps/{appId}/environments/{environment}/operations")
    ResponseEntity<Models.Operation> create(@PathVariable String appId, @PathVariable String environment,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody Models.OperationRequest input, HttpServletRequest request) throws IOException, InterruptedException {
        Models.Operation operation = operations.create(appId, environment, key, input.action(), access.current(request).user());
        String location = "/api/administration/v1/apps/" + appId + "/environments/" + environment + "/operations/" + operation.id();
        return ResponseEntity.accepted().location(URI.create(location)).body(operation);
    }

    @GetMapping("/apps/{appId}/environments/{environment}/operations/{operationId}")
    Models.Operation operation(@PathVariable String appId, @PathVariable String environment, @PathVariable String operationId) {
        return operations.get(appId, environment, operationId);
    }
}
