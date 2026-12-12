package com.apphub.administration.configuration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** SQLite embebida en ADMIN_DATA_DIR con WAL; el esquema lo versiona Flyway (db/migration). */
@Configuration
public class PersistenceConfiguration {
    @Bean(destroyMethod = "close")
    DataSource dataSource(@Value("${admin.data-dir}") String dataDir) throws IOException {
        Path directory = Path.of(dataDir).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("admin.db") + "?journal_mode=WAL&busy_timeout=10000&foreign_keys=true&synchronous=NORMAL");
        config.setMaximumPoolSize(4);
        config.setPoolName("sqlite");
        return new HikariDataSource(config);
    }

    @Bean
    JdbcClient jdbcClient(DataSource dataSource) { return JdbcClient.create(dataSource); }
}
