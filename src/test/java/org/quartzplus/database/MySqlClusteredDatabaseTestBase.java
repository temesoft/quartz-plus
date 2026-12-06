package org.quartzplus.database;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.mysql.MySQLContainer;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

abstract class MySqlClusteredDatabaseTestBase extends ClusteredDatabaseTestBase {

    protected abstract MySQLContainer database();

    @Override
    protected List<String> databaseArguments() {
        return List.of(
                "--spring.datasource.url=" + database().getJdbcUrl(),
                "--spring.datasource.username=" + database().getUsername(),
                "--spring.datasource.password=" + database().getPassword(),
                "--spring.datasource.driverClassName=" + database().getDriverClassName(),
                "--spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
                "--quartz-plus.db-migration-location=classpath:org/quartzplus/mysql");
    }

    @Test
    void testMigration_CreatesTablesInUtf8mb4() {
        final var jdbcTemplate = getAppContext().getBean(JdbcTemplate.class);
        final var collations = jdbcTemplate.queryForList(
                "SELECT TABLE_COLLATION FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME LIKE 'QRTZ\\_%'",
                String.class);
        assertThat(collations).hasSize(12).allMatch(collation -> collation.startsWith("utf8mb4"));
    }
}
