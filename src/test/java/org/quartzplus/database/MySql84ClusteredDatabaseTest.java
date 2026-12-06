package org.quartzplus.database;

import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers(disabledWithoutDocker = true)
class MySql84ClusteredDatabaseTest extends MySqlClusteredDatabaseTestBase {

    @Container
    private static final MySQLContainer DATABASE = new MySQLContainer("mysql:8.4");

    @Override
    protected MySQLContainer database() {
        return DATABASE;
    }
}
