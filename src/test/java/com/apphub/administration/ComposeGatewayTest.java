package com.apphub.administration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ComposeGatewayTest {
    @Test
    void actionsUseFixedProjectsAndNeverRemoveVolumes() throws Exception {
        List<List<String>> commands = new ArrayList<>();
        ComposeGateway compose = new ComposeGateway("/srv/app-hub", new ObjectMapper()) {
            @Override
            protected String command(String environment, List<String> action, int timeout) {
                commands.add(arguments(environment, action));
                return "[{\"Service\":\"app\",\"State\":\"running\",\"Health\":\"healthy\"},{\"Service\":\"mysql\",\"State\":\"running\",\"Health\":\"healthy\"}]";
            }
        };
        for (String action : List.of("start", "stop", "restart", "shutdown")) compose.run(OperationManager.APP_ID, "pre", action);
        compose.run(OperationManager.APP_ID, "pro", "shutdown");
        assertThat(commands).allSatisfy(command -> assertThat(command).startsWith("docker", "compose").doesNotContain("down", "--volumes", "-v"));
        assertThat(commands.getFirst()).contains("libreria-pre", ".env.pre", "compose.pre.yaml", "--no-build", "--wait");
        assertThat(commands.getLast()).contains("libreria-pro", ".env.pro").doesNotContain("compose.pre.yaml").endsWith("stop");
        assertThat(commands).anySatisfy(command -> assertThat(command).endsWith("stop", "app"));
        assertThat(commands).anySatisfy(command -> assertThat(command).endsWith("restart", "--no-deps", "app"));
        assertThatThrownBy(() -> compose.arguments("invalid", List.of("stop"))).isInstanceOf(ApiException.class);
    }

    @Test
    void statesHandleAbsentAndUnhealthyContainersAndJsonLines() throws Exception {
        String[] output = {""};
        ComposeGateway compose = new ComposeGateway("/srv/app-hub", new ObjectMapper()) {
            @Override
            protected String command(String environment, List<String> action, int timeout) { return output[0]; }
        };
        assertThat(compose.inspect(OperationManager.APP_ID, "pre").state()).isEqualTo("stopped");
        output[0] = "{\"Service\":\"mysql\",\"State\":\"running\",\"Health\":\"healthy\"}";
        assertThat(compose.inspect(OperationManager.APP_ID, "pre").state()).isEqualTo("degraded");
        output[0] += "\n{\"Service\":\"app\",\"State\":\"running\",\"Health\":\"unhealthy\"}";
        assertThat(compose.inspect(OperationManager.APP_ID, "pre").services().getFirst().state()).isEqualTo("unhealthy");
    }
}
