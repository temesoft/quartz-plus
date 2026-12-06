package org.quartzplus.database;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers(disabledWithoutDocker = true)
class MySql97ClusteredDatabaseTest extends MySqlClusteredDatabaseTestBase {

    @Container
    private static final MySQLContainer DATABASE = new MySQLContainer("mysql:9.7");

    @Override
    protected MySQLContainer database() {
        return DATABASE;
    }
}
