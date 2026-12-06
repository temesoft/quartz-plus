package org.quartzplus.database;

import java.util.List;

class H2ClusteredDatabaseTest extends ClusteredDatabaseTestBase {

    @Override
    protected List<String> databaseArguments() {
        return List.of("--spring.datasource.url=jdbc:h2:mem:clusteredDatabaseTest");
    }
}
