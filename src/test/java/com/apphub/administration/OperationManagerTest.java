package com.apphub.administration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationManagerTest {
    @TempDir Path directory;

    @Test
    void restartPreservesIdempotencyAndMarksInterruptedOperationsFailed() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        ComposeGateway compose = mock(ComposeGateway.class);
        String key = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        Models.Operation interrupted = new Models.Operation(id, OperationManager.APP_ID, "pre", "start", "running", "admin", Instant.now(), null, null);
        mapper.writeValue(directory.resolve("operations.json").toFile(), List.of(new OperationManager.Entry(key, interrupted)));
        OperationManager manager = new OperationManager(directory.toString(), mapper, compose);
        manager.initialize();
        try {
            Models.Operation recovered = manager.create(OperationManager.APP_ID, "pre", key, "start", "admin");
            assertThat(recovered.id()).isEqualTo(id);
            assertThat(recovered.status()).isEqualTo("failed");
            assertThat(recovered.finishedAt()).isNotNull();
            assertThat(Files.readString(directory.resolve("operations.json"))).contains("failed");
            verifyNoInteractions(compose);
            OperationManager other = new OperationManager(directory.toString(), mapper, compose);
            assertThatThrownBy(other::initialize).isInstanceOf(RuntimeException.class);
        } finally { manager.close(); }
        OperationManager reopened = new OperationManager(directory.toString(), mapper, compose);
        reopened.initialize();
        reopened.close();
    }
}
