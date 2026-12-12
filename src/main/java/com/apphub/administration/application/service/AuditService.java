package com.apphub.administration.application.service;

import com.apphub.administration.application.port.in.*;
import com.apphub.administration.application.port.out.*;
import com.apphub.administration.domain.*;
import java.util.*;

public class AuditService implements AuditUseCase {
    private final Repositories.Audit repository;
    private final AuditLog audit;

    public AuditService(Repositories.Audit repository, AuditLog audit) {
        this.repository = repository;
        this.audit = audit;
    }

    @Override
    public Models.Page<Models.AuditRecord> list(Actor actor, Models.AuditFilter filter, Integer limit, String cursor) {
        audit.require(actor, Role.ADMIN, null, "audit.list", "audit");
        if (filter.result() != null && !List.of("success", "failure", "denied").contains(filter.result())) {
            throw AdministrationException.invalid("result inválido.");
        }
        return repository.list(filter, Validation.limit(limit), cursor);
    }
}
