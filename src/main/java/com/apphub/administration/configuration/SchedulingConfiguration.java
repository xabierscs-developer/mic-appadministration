package com.apphub.administration.configuration;

import com.apphub.administration.application.port.in.EnvironmentUseCase;
import com.apphub.administration.application.service.DeploymentStatusMonitor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "admin.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfiguration {
    private final DeploymentStatusMonitor monitor;
    private final EnvironmentUseCase environments;

    SchedulingConfiguration(DeploymentStatusMonitor monitor, EnvironmentUseCase environments) {
        this.monitor = monitor;
        this.environments = environments;
    }

    @Scheduled(initialDelayString = "${admin.monitor.initial-delay:20s}", fixedDelayString = "${admin.monitor.interval:15s}")
    void observe() { monitor.refresh(); }

    @Scheduled(initialDelayString = "${admin.pre-ttl.initial-delay:30s}", fixedDelayString = "${admin.pre-ttl.interval:30s}")
    void expirePre() { environments.expireDue(); }
}
