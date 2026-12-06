package org.quartzplus.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

/**
 * Configuration properties for QuartzPlus.
 * <p>
 * This class maps properties with the {@code quartz-plus} prefix (e.g., from {@code application.yml}
 * or {@code application.properties}) to strongly-typed Java objects. It controls database
 * migrations, logging strategies, and web administration settings.
 */
@ConfigurationProperties(prefix = QuartzPlusProperties.PREFIX)
public class QuartzPlusProperties {

    /**
     * The prefix used for all QuartzPlus related configuration properties.
     */
    public static final String PREFIX = "quartz-plus";

    private boolean dbMigration = true;
    private String dbMigrationLocation = "classpath:org/quartzplus/mysql";
    private String dbMigrationTable = "flyway_quartz_schema_history";
    private List<String> calendars;
    private JobExecutionLogProperties jobExecutionLog = new JobExecutionLogProperties();
    private String apiUri = "/scheduler";
    private WebAdmin webAdmin = new WebAdmin();
    private Api api = new Api();
    private ErrorRecovery errorRecovery = new ErrorRecovery();

    /**
     * Settings for putting back triggers that Quartz has set to its {@code ERROR} state.
     */
    public static class ErrorRecovery {
        private boolean enabled = true;
        private Duration interval = Duration.ofMinutes(1);

        /**
         * Whether triggers of jobs registered on this node are reset when they are found in {@code ERROR}: at
         * registration and then every {@link #getInterval() interval}.
         *
         * @return {@code true} if triggers in {@code ERROR} are reset
         */
        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(final boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * How often this node looks for triggers of its own jobs in {@code ERROR}.
         *
         * @return the time between two checks
         */
        public Duration getInterval() {
            return interval;
        }

        public void setInterval(final Duration interval) {
            this.interval = interval;
        }
    }

    /**
     * Settings for the QuartzPlus REST API.
     */
    public static class Api {
        private boolean createEnabled = true;

        /**
         * Whether the {@code PUT {api-uri}/create} endpoint, which creates jobs at run time from a job class name,
         * is available. When {@code false} it is answered {@code 404}, for hosts that never create jobs at run time.
         *
         * @return {@code true} if jobs can be created through the API
         */
        public boolean isCreateEnabled() {
            return createEnabled;
        }

        public void setCreateEnabled(final boolean createEnabled) {
            this.createEnabled = createEnabled;
        }
    }

    /**
     * Settings for the QuartzPlus Web Administration interface.
     */
    public static class WebAdmin {
        private boolean enabled = true;
        private String uri = "/scheduler/admin";
        private boolean securityHeaders = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(final boolean enabled) {
            this.enabled = enabled;
        }

        public String getUri() {
            return uri;
        }

        public void setUri(final String uri) {
            this.uri = uri;
        }

        /**
         * Whether the web administration UI adds its own security headers ({@code X-Content-Type-Options},
         * {@code X-Frame-Options}, {@code Content-Security-Policy}) to its responses. A host that sets these
         * headers itself can turn this off to avoid sending them twice.
         *
         * @return {@code true} if the UI adds its security headers
         */
        public boolean isSecurityHeaders() {
            return securityHeaders;
        }

        public void setSecurityHeaders(final boolean securityHeaders) {
            this.securityHeaders = securityHeaders;
        }
    }

    /**
     * Settings for job execution logging behavior.
     */
    public static class JobExecutionLogProperties {
        private JobExecutionLogType type = JobExecutionLogType.DataSource;
        private int inMemoryMaxSize = 1000;

        public JobExecutionLogType getType() {
            return type;
        }

        public void setType(final JobExecutionLogType type) {
            this.type = type;
        }

        public int getInMemoryMaxSize() {
            return inMemoryMaxSize;
        }

        public void setInMemoryMaxSize(final int inMemoryMaxSize) {
            this.inMemoryMaxSize = inMemoryMaxSize;
        }
    }

    /**
     * Enumeration of supported log storage types.
     */
    public enum JobExecutionLogType {
        /**
         * Logs are stored in a volatile internal list.
         */
        InMemory,
        /**
         * Logs are persisted to a database via JDBC.
         */
        DataSource
    }

    public boolean isDbMigration() {
        return dbMigration;
    }

    public void setDbMigration(final boolean dbMigration) {
        this.dbMigration = dbMigration;
    }

    public String getDbMigrationLocation() {
        return dbMigrationLocation;
    }

    public void setDbMigrationLocation(final String dbMigrationLocation) {
        this.dbMigrationLocation = dbMigrationLocation;
    }

    public String getDbMigrationTable() {
        return dbMigrationTable;
    }

    public void setDbMigrationTable(final String dbMigrationTable) {
        this.dbMigrationTable = dbMigrationTable;
    }

    public List<String> getCalendars() {
        return calendars;
    }

    public void setCalendars(final List<String> calendars) {
        this.calendars = calendars;
    }

    public JobExecutionLogProperties getJobExecutionLog() {
        return jobExecutionLog;
    }

    public void setJobExecutionLog(final JobExecutionLogProperties jobExecutionLog) {
        this.jobExecutionLog = jobExecutionLog;
    }

    public String getApiUri() {
        return apiUri;
    }

    public void setApiUri(final String apiUri) {
        this.apiUri = apiUri;
    }

    public Api getApi() {
        return api;
    }

    public void setApi(final Api api) {
        this.api = api;
    }

    public WebAdmin getWebAdmin() {
        return webAdmin;
    }

    public void setWebAdmin(final WebAdmin webAdmin) {
        this.webAdmin = webAdmin;
    }

    public ErrorRecovery getErrorRecovery() {
        return errorRecovery;
    }

    public void setErrorRecovery(final ErrorRecovery errorRecovery) {
        this.errorRecovery = errorRecovery;
    }
}
