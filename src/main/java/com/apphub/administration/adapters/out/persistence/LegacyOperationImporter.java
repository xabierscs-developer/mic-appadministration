package com.apphub.administration.adapters.out.persistence;

import com.apphub.administration.application.port.out.Repositories;
import com.apphub.administration.domain.Models;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Importa una única vez el antiguo repositorio de operaciones en fichero JSON (operations.json) a SQLite. */
public class LegacyOperationImporter {
    private static final Logger log = LoggerFactory.getLogger(LegacyOperationImporter.class);
    private final Path file;
    private final Repositories.Operations operations;
    private final ObjectMapper mapper;

    public LegacyOperationImporter(Path dataDirectory, Repositories.Operations operations, ObjectMapper mapper) {
        this.file = dataDirectory.resolve("operations.json");
        this.operations = operations;
        this.mapper = mapper;
    }

    /** Devuelve cuántas operaciones se importaron. */
    public int importIfPresent() throws IOException {
        if (!Files.isRegularFile(file)) return 0;
        JsonNode root = mapper.readTree(file.toFile());
        int imported = 0;
        for (JsonNode entry : root) {
            JsonNode op = entry.path("operation");
            String id = op.path("id").asText(null);
            if (id == null || operations.hasImported(id)) continue;
            JsonNode error = op.path("error");
            Models.Problem problem = error.isMissingNode() || error.isNull() ? null
                : new Models.Problem(error.path("type").asText("about:blank"), error.path("title").asText("Acción fallida"),
                    error.path("status").asInt(503), error.path("detail").asText(""));
            String action = op.path("action").asText();
            Models.Operation operation = new Models.Operation(id, Models.Scope.DEPLOYMENT, op.path("appId").asText(),
                op.path("environment").asText(), action, null, op.path("status").asText("failed"), op.path("requestedBy").asText("admin"),
                instant(op.path("createdAt")), op.hasNonNull("finishedAt") ? instant(op.path("finishedAt")) : null, problem, null, null, null);
            String key = entry.path("key").asText(null);
            operations.insert(new Models.StoredOperation(operation, key == null ? null : key.toLowerCase(), action));
            imported++;
        }
        Files.move(file, file.resolveSibling("operations.json.imported"), StandardCopyOption.REPLACE_EXISTING);
        log.info("Importadas {} operaciones del repositorio JSON antiguo", imported);
        return imported;
    }

    private static Instant instant(JsonNode node) {
        if (node.isNumber()) {
            double seconds = node.asDouble();
            return Instant.ofEpochMilli((long) (seconds * 1000));
        }
        return Instant.parse(node.asText());
    }
}
