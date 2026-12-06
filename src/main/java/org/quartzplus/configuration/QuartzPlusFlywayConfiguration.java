package org.quartzplus.configuration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.CoreErrorCode;
import org.flywaydb.core.api.configuration.ClassicConfiguration;
import org.flywaydb.core.api.output.ValidateOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.Set;

/**
 * Configuration class responsible for managing database schema migrations for QuartzPlus using Flyway.
 * <p>
 * This configuration automatically detects the database type (H2 or MySQL) from the {@link DataSource}
 * JDBC URL and applies the corresponding migration scripts. It supports custom table prefixes for both
 * standard Quartz tables and the execution log tables.
 * <p>
 * Migrations can be toggled via the {@code quartzplus.db-migration} property. By default, migrations
 * are enabled.
 * <p>
 * Scripts {@code V1_2} and {@code V1_3} were edited after release (they no longer drop the tables they create and no
 * longer use deprecated MySQL syntax); the tables they create are unchanged. A database migrated with the earlier
 * scripts has their old checksums in its history table, so when those two checksums are the only validation problem,
 * the history table is repaired before migrating, instead of failing the start-up.
 */
@Configuration
@ConditionalOnProperty(name = QuartzPlusProperties.PREFIX + ".db-migration", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(QuartzPlusProperties.class)
public class QuartzPlusFlywayConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(QuartzPlusFlywayConfiguration.class);
    private static final Set<String> EDITED_MIGRATION_VERSIONS = Set.of("1.2", "1.3");

    private final QuartzPlusProperties quartzPlusProperties;

    public QuartzPlusFlywayConfiguration(final QuartzPlusProperties quartzPlusProperties) {
        this.quartzPlusProperties = quartzPlusProperties;
    }

    /**
     * Configures and executes Flyway migrations to set up the Quartz and QuartzPlus database schemas.
     * <p>
     * This bean initializes a {@link Flyway} instance using {@link ClassicConfiguration} and
     * immediately triggers {@link Flyway#migrate()}. It utilizes properties defined in
     * {@code QuartzPlusProperties} for script locations and the migration history table name.
     *
     * @param dataSource              The {@link DataSource} where the Quartz tables will be created.
     * @param quartzTablePrefix       The prefix for standard Quartz engine tables (e.g., QRTZ_JOB_DETAILS).
     *                                Defaults to {@code QRTZ_} if the placeholder is not provided.
     * @param executionLogTablePrefix The prefix for QuartzPlus-specific execution log tables.
     *                                Defaults to {@code QRTZ_} if the placeholder is not provided.
     * @return A fully initialized {@link Flyway} instance after successful migration.
     * @see QuartzPlusProperties#getDbMigrationLocation()
     * @see QuartzPlusProperties#getDbMigrationTable()
     */
    @Bean
    Flyway quartzFlyway(final DataSource dataSource,
                        @Value("${spring.flyway.placeholders.quartzTablePrefix:QRTZ_}") final String quartzTablePrefix,
                        @Value("${spring.flyway.placeholders.executionLogTablePrefix:QRTZ_}") final String executionLogTablePrefix) {
        final var config = new ClassicConfiguration();
        config.setLocationsAsStrings(quartzPlusProperties.getDbMigrationLocation());
        config.setDataSource(dataSource);
        config.setBaselineOnMigrate(true);
        config.setTable(quartzPlusProperties.getDbMigrationTable());
        config.getPlaceholders().put("quartzTablePrefix", quartzTablePrefix);
        config.getPlaceholders().put("executionLogTablePrefix", executionLogTablePrefix);
        final var flywayJobs = new Flyway(config);
        repairChecksumsOfEditedMigrations(flywayJobs);
        flywayJobs.migrate();
        return flywayJobs;
    }

    /**
     * Repairs the schema history when its only validation problems are checksum mismatches of the migrations that
     * were edited after release; any other problem is left for {@link Flyway#migrate()} to report. Migrations not
     * applied yet are not a problem here: {@code migrate} applies them.
     *
     * @param flyway the configured Flyway instance
     */
    static void repairChecksumsOfEditedMigrations(final Flyway flyway) {
        final var result = flyway.validateWithResult();
        if (result.validationSuccessful || result.invalidMigrations == null) {
            return;
        }
        final var problems = result.invalidMigrations.stream()
                .filter(output -> !hasErrorCode(output, CoreErrorCode.RESOLVED_VERSIONED_MIGRATION_NOT_APPLIED))
                .toList();
        final var onlyEditedChecksums = !problems.isEmpty() && problems.stream()
                .allMatch(output -> hasErrorCode(output, CoreErrorCode.CHECKSUM_MISMATCH)
                        && EDITED_MIGRATION_VERSIONS.contains(output.version));
        if (onlyEditedChecksums) {
            LOGGER.info("Updating checksums of quartz-plus migrations {} in {} (scripts updated in quartz-plus 1.0.6)",
                    problems.stream().map(output -> output.version).sorted().toList(),
                    flyway.getConfiguration().getTable());
            flyway.repair();
        }
    }

    private static boolean hasErrorCode(final ValidateOutput output, final CoreErrorCode errorCode) {
        return output.errorDetails != null && output.errorDetails.errorCode == errorCode;
    }
}
