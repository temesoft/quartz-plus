package org.quartzplus.database;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.List;

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlClusteredDatabaseTest extends ClusteredDatabaseTestBase {

    @Container
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:17");

    @Override
    protected List<String> databaseArguments() {
        return List.of(
                "--spring.datasource.url=" + DATABASE.getJdbcUrl(),
                "--spring.datasource.username=" + DATABASE.getUsername(),
                "--spring.datasource.password=" + DATABASE.getPassword(),
                "--spring.datasource.driverClassName=" + DATABASE.getDriverClassName(),
                "--spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
                "--quartz-plus.db-migration-location=classpath:org/quartzplus/postgresql",
                "--spring.quartz.properties.org.quartz.jobStore.driverDelegateClass=org.quartz.impl.jdbcjobstore.PostgreSQLDelegate");
    }
}
