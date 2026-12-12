package com.apphub.administration;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.yaml.snakeyaml.Yaml;
import static org.assertj.core.api.Assertions.assertThat;

/** Todas las operaciones de src/test/resources/openapi.yaml (copia de app-hub/platform/openapi.yaml v1.3.0) deben estar registradas. */
class ContractTest extends IntegrationTestBase {
    @Autowired RequestMappingHandlerMapping mapping;

    private static String normalize(String path) { return path.replaceAll("\\{[^}]+}", "{}"); }

    @SuppressWarnings("unchecked")
    private Set<String> contractOperations() throws Exception {
        try (InputStream stream = getClass().getResourceAsStream("/openapi.yaml")) {
            Map<String, Object> root = new Yaml().load(stream);
            assertThat(((Map<String, Object>) root.get("info")).get("version")).isEqualTo("1.3.0");
            Set<String> operations = new TreeSet<>();
            ((Map<String, Map<String, Object>>) root.get("paths")).forEach((path, methods) -> methods.forEach((method, definition) -> {
                if (Set.of("get", "post", "put", "patch", "delete").contains(method)) {
                    operations.add(method.toUpperCase() + " " + normalize(BASE + path));
                }
            }));
            return operations;
        }
    }

    private Set<String> registered() {
        Set<String> operations = new HashSet<>();
        for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                for (RequestMethod method : info.getMethodsCondition().getMethods()) operations.add(method.name() + " " + normalize(pattern));
            }
        }
        return operations;
    }

    @Test
    void everyContractOperationIsRegistered() throws Exception {
        Set<String> contract = contractOperations();
        assertThat(contract).hasSize(48);
        assertThat(registered()).containsAll(contract);
    }

    @Test
    void noUndocumentedApiOperationsAreRegistered() throws Exception {
        Set<String> contract = contractOperations();
        Set<String> extras = new TreeSet<>(registered());
        extras.removeIf(op -> !op.contains(BASE));
        extras.removeAll(contract);
        assertThat(extras).isEmpty();
    }
}
