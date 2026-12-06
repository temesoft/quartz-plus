package org.quartzplus.configuration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuartzPlusFlywayConfigurationTest {

    private static final String HISTORY_TABLE = "flyway_quartz_schema_history";
    private static final String TABLE_PREFIX = "QRTZ_";

    private JdbcDataSource dataSource;
    private JdbcTemplate jdbcTemplate;
    private QuartzPlusFlywayConfiguration configuration;

    @BeforeEach
    void setUp() {
        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:flyway-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("SA");
        jdbcTemplate = new JdbcTemplate(dataSource);
        final var properties = new QuartzPlusProperties();
        properties.setDbMigrationLocation("classpath:org/quartzplus/h2");
        configuration = new QuartzPlusFlywayConfiguration(properties);
    }

    @Test
    void testQuartzFlyway_OldChecksumsOfEditedScripts_AreRepairedAndStartUpSucceeds() {
        configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX);
        setChecksum("1.2", 1);
        setChecksum("1.3", 2);

        final var flyway = configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX);

        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(checksum("1.2")).isNotEqualTo(1);
        assertThat(checksum("1.3")).isNotEqualTo(2);
    }

    @Test
    void testQuartzFlyway_OldChecksumsAndPendingMigration_AreRepairedAndMigrated() {
        configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX);
        setChecksum("1.3", 2);
        jdbcTemplate.update("DELETE FROM \"" + HISTORY_TABLE + "\" WHERE \"version\" = '1.4'");
        jdbcTemplate.execute("DROP INDEX IDX_QRTZ_JOB_EXEC_LOG_TIME");

        final var flyway = configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX);

        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(checksum("1.4")).isNotNull();
    }

    @Test
    void testQuartzFlyway_ChangedChecksumOfAnotherScript_FailsStartUp() {
        configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX);
        setChecksum("1.2", 1);
        setChecksum("1.4", 3);

        assertThatThrownBy(() -> configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX))
                .isInstanceOf(FlywayException.class);
        assertThat(checksum("1.2")).isEqualTo(1);
        assertThat(checksum("1.4")).isEqualTo(3);
    }

    @Test
    void testQuartzFlyway_QuartzTableAlreadyExists_FailsWithoutDroppingIt() {
        jdbcTemplate.execute("CREATE TABLE QRTZ_CALENDARS (SCHED_NAME VARCHAR(120) NOT NULL, CALENDAR_NAME VARCHAR(200) NOT NULL, "
                + "CALENDAR BLOB NOT NULL, PRIMARY KEY (SCHED_NAME, CALENDAR_NAME))");
        jdbcTemplate.update("INSERT INTO QRTZ_CALENDARS VALUES ('Existing', 'ExistingCalendar', X'00')");

        assertThatThrownBy(() -> configuration.quartzFlyway(dataSource, TABLE_PREFIX, TABLE_PREFIX))
                .isInstanceOf(FlywayException.class);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM QRTZ_CALENDARS", Integer.class)).isEqualTo(1);
    }

    @Test
    void testRepairChecksumsOfEditedMigrations_EmptyDatabase_LeavesItForMigrate() {
        final var flyway = new Flyway(Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:org/quartzplus/h2")
                .table(HISTORY_TABLE)
                .placeholders(Map.of("quartzTablePrefix", TABLE_PREFIX, "executionLogTablePrefix", TABLE_PREFIX)));

        QuartzPlusFlywayConfiguration.repairChecksumsOfEditedMigrations(flyway);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = '" + HISTORY_TABLE + "'", Integer.class))
                .isZero();
    }

    private void setChecksum(final String version, final int checksum) {
        jdbcTemplate.update("UPDATE \"" + HISTORY_TABLE + "\" SET \"checksum\" = ? WHERE \"version\" = ?", checksum, version);
    }

    private Integer checksum(final String version) {
        return jdbcTemplate.queryForObject("SELECT \"checksum\" FROM \"" + HISTORY_TABLE + "\" WHERE \"version\" = ?",
                Integer.class, version);
    }
}
