package org.quartzplus.database;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.google.common.util.concurrent.Uninterruptibles;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.quartz.JobBuilder;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.quartz.impl.StdSchedulerFactory;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.simpl.CascadingClassLoadHelper;
import org.quartzplus.Application;
import org.quartzplus.Job;
import org.quartzplus.SimpleTriggerable;
import org.quartzplus.annotation.JobSpec;
import org.quartzplus.annotation.SimpleTriggerSpec;
import org.quartzplus.annotation.TriggerSpec;
import org.quartzplus.configuration.QuartzPlusCommonConfiguration;
import org.quartzplus.configuration.QuartzPlusSchedulerHealthIndicator;
import org.quartzplus.service.QuartzExecutorService;
import org.quartzplus.service.QuartzExecutorServiceImpl;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Starts the test application on one database and checks, on that database, that the start-up logs no Flyway or
 * endpoint-id warning, and that triggers set to ERROR by another node of the cluster (one that cannot load the job
 * classes, as an old node during a rolling deploy) are put back only for jobs registered on this node.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class ClusteredDatabaseTestBase {

    private static final String GROUP_NAME = "DatabaseTestGroup";
    private static final String REGISTERED_JOB_NAME = "RegisteredRollingDeployJob";
    private static final String REGISTERED_TRIGGER_NAME = "RegisteredRollingDeployJobTrigger";
    private static final String UNREGISTERED_JOB_NAME = "UnregisteredRollingDeployJob";
    private static final String UNREGISTERED_TRIGGER_NAME = "UnregisteredRollingDeployJobTrigger";
    private static final TriggerKey REGISTERED_TRIGGER = new TriggerKey(REGISTERED_TRIGGER_NAME, GROUP_NAME);
    private static final TriggerKey UNREGISTERED_TRIGGER = new TriggerKey(UNREGISTERED_TRIGGER_NAME, GROUP_NAME);
    private static final String UNVERIFIED_DATABASE_VERSION_WARNING = "newer than the version Flyway has been verified with";
    private static final Set<String> CLASSES_UNKNOWN_TO_OLD_NODE = Set.of(
            RegisteredRollingDeployJob.class.getName(),
            UnregisteredRollingDeployJob.class.getName());

    private final List<ILoggingEvent> warnings = new CopyOnWriteArrayList<>();
    private final AppenderBase<ILoggingEvent> warningAppender = new AppenderBase<>() {
        @Override
        protected void append(final ILoggingEvent event) {
            if (event.getLevel().isGreaterOrEqual(Level.WARN)) {
                warnings.add(event);
            }
        }
    };
    private List<ILoggingEvent> startUpWarnings;
    private ConfigurableApplicationContext appContext;
    private Scheduler scheduler;

    /**
     * Command line arguments that point the application at the database under test.
     *
     * @return arguments in the form {@code --name=value}
     */
    protected abstract List<String> databaseArguments();

    protected ConfigurableApplicationContext getAppContext() {
        return appContext;
    }

    @BeforeAll
    void startApplication() {
        final var app = new SpringApplication(Application.class);
        app.setBannerMode(Banner.Mode.OFF);
        app.addListeners((ApplicationListener<ApplicationEnvironmentPreparedEvent>) event -> captureWarnings());
        final var arguments = new ArrayList<>(databaseArguments());
        arguments.add("--server.port=0");
        arguments.add("--quartz-plus.error-recovery.interval=1s");
        arguments.add("--spring.quartz.properties.org.quartz.scheduler.idleWaitTime=1000");
        arguments.add("--logging.level.org.flywaydb=WARN");
        arguments.add("--logging.level.org.springframework.boot.actuate.endpoint=WARN");
        arguments.add("--logging.level.org.quartzplus.service.QuartzExecutorServiceImpl=WARN");
        appContext = app.run(arguments.toArray(String[]::new));
        startUpWarnings = List.copyOf(warnings);
        scheduler = appContext.getBean(Scheduler.class);
    }

    @AfterAll
    void stopApplication() {
        if (appContext != null) {
            appContext.close();
        }
        rootLogger().detachAppender(warningAppender);
    }

    @Test
    void testStartUp_LogsNoFlywayWarningAndNoEndpointIdWarning() {
        assertThat(startUpWarnings)
                .filteredOn(event -> event.getLoggerName().startsWith("org.flywaydb"))
                .extracting(ILoggingEvent::getFormattedMessage)
                .filteredOn(message -> !message.contains(UNVERIFIED_DATABASE_VERSION_WARNING))
                .isEmpty();
        assertThat(startUpWarnings)
                .extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(message -> message.contains("Endpoint ID"));
    }

    @Test
    void testTriggersSetToErrorByOldNode_RegisteredJobFiresAgainAndUnregisteredJobStaysInError() throws Exception {
        final var quartzExecutorService = appContext.getBean(QuartzExecutorService.class);
        quartzExecutorService.registerJobClass(scheduler, RegisteredRollingDeployJob.class,
                RegisteredRollingDeployJob.class.getAnnotation(JobSpec.class));
        scheduler.scheduleJob(
                JobBuilder.newJob(UnregisteredRollingDeployJob.class).withIdentity(UNREGISTERED_JOB_NAME, GROUP_NAME).build(),
                TriggerBuilder.newTrigger().withIdentity(UNREGISTERED_TRIGGER)
                        .withSchedule(SimpleScheduleBuilder.repeatSecondlyForever())
                        .build());
        scheduler.standby();

        final var oldNode = startOldNode();
        try {
            await().atMost(Duration.ofSeconds(30))
                    .until(() -> scheduler.getTriggerState(REGISTERED_TRIGGER) == Trigger.TriggerState.ERROR
                            && scheduler.getTriggerState(UNREGISTERED_TRIGGER) == Trigger.TriggerState.ERROR);
        } finally {
            oldNode.shutdown(true);
        }

        final var meterRegistry = appContext.getBean(MeterRegistry.class);
        final var healthIndicator = appContext.getBean(QuartzPlusSchedulerHealthIndicator.class);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(meterRegistry.get(QuartzPlusCommonConfiguration.TRIGGER_STATE_GAUGE).tag("state", "error").gauge().value())
                    .isEqualTo(2.0);
            final var health = healthIndicator.health(true);
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails())
                    .containsEntry("errorTriggers", 2)
                    .containsEntry("errorTriggerNames", List.of(REGISTERED_TRIGGER.toString(), UNREGISTERED_TRIGGER.toString()));
        });

        final var runsBeforeRecovery = RegisteredRollingDeployJob.RUNS.get();
        scheduler.start();
        await().atMost(Duration.ofSeconds(15)).until(() -> RegisteredRollingDeployJob.RUNS.get() > runsBeforeRecovery);
        assertThat(scheduler.getTriggerState(REGISTERED_TRIGGER)).isNotEqualTo(Trigger.TriggerState.ERROR);
        assertThat(warnings)
                .filteredOn(event -> event.getLoggerName().equals(QuartzExecutorServiceImpl.class.getName()))
                .extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains(REGISTERED_TRIGGER.toString()) && message.contains("ERROR"));

        Uninterruptibles.sleepUninterruptibly(Duration.ofSeconds(3));
        assertThat(scheduler.getTriggerState(UNREGISTERED_TRIGGER)).isEqualTo(Trigger.TriggerState.ERROR);
        assertThat(UnregisteredRollingDeployJob.RUNS.get()).isZero();

        scheduler.deleteJob(new JobKey(UNREGISTERED_JOB_NAME, GROUP_NAME));
        scheduler.deleteJob(new JobKey(REGISTERED_JOB_NAME, GROUP_NAME));
    }

    private Scheduler startOldNode() throws SchedulerException {
        final var dataSource = appContext.getBean(DataSourceProperties.class);
        final var environment = appContext.getEnvironment();
        final var properties = new Properties();
        properties.setProperty(StdSchedulerFactory.PROP_SCHED_INSTANCE_NAME,
                environment.getRequiredProperty("spring.quartz.properties.org.quartz.scheduler.instanceName"));
        properties.setProperty(StdSchedulerFactory.PROP_SCHED_INSTANCE_ID, "old-node");
        properties.setProperty(StdSchedulerFactory.PROP_SCHED_CLASS_LOAD_HELPER_CLASS, OldNodeClassLoadHelper.class.getName());
        properties.setProperty("org.quartz.threadPool.threadCount", "1");
        properties.setProperty(StdSchedulerFactory.PROP_JOB_STORE_CLASS, JobStoreTX.class.getName());
        properties.setProperty("org.quartz.jobStore.driverDelegateClass",
                environment.getRequiredProperty("spring.quartz.properties.org.quartz.jobStore.driverDelegateClass"));
        properties.setProperty("org.quartz.jobStore.isClustered", "true");
        properties.setProperty("org.quartz.jobStore.dataSource", "db");
        properties.setProperty("org.quartz.dataSource.db.provider", "hikaricp");
        properties.setProperty("org.quartz.dataSource.db.driver", dataSource.determineDriverClassName());
        properties.setProperty("org.quartz.dataSource.db.URL", dataSource.determineUrl());
        properties.setProperty("org.quartz.dataSource.db.user", dataSource.determineUsername());
        properties.setProperty("org.quartz.dataSource.db.password", dataSource.determinePassword());
        properties.setProperty("org.quartz.dataSource.db.maxConnections", "3");
        final var oldNode = new StdSchedulerFactory(properties).getScheduler();
        oldNode.start();
        return oldNode;
    }

    private void captureWarnings() {
        warningAppender.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
        warningAppender.start();
        rootLogger().addAppender(warningAppender);
    }

    private static Logger rootLogger() {
        return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    }

    /**
     * Class loading of a node that runs an older version of the application: it does not have the test jobs.
     */
    public static class OldNodeClassLoadHelper extends CascadingClassLoadHelper {

        @Override
        public Class<?> loadClass(final String name) throws ClassNotFoundException {
            if (CLASSES_UNKNOWN_TO_OLD_NODE.contains(name)) {
                throw new ClassNotFoundException(name);
            }
            return super.loadClass(name);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Class<? extends T> loadClass(final String name, final Class<T> clazz) throws ClassNotFoundException {
            return (Class<? extends T>) loadClass(name);
        }
    }

    @JobSpec(
            jobName = REGISTERED_JOB_NAME,
            groupName = GROUP_NAME,
            triggerName = REGISTERED_TRIGGER_NAME,
            trigger = @TriggerSpec(
                    simpleTrigger = @SimpleTriggerSpec(
                            repeatCount = SimpleTriggerable.REPEAT_INDEFINITELY,
                            repeatInterval = 1000
                    )
            )
    )
    public static class RegisteredRollingDeployJob extends Job {

        static final AtomicInteger RUNS = new AtomicInteger();

        @Override
        public void executeJob(final JobExecutionContext jobExecutionContext) {
            RUNS.incrementAndGet();
        }
    }

    public static class UnregisteredRollingDeployJob implements org.quartz.Job {

        static final AtomicInteger RUNS = new AtomicInteger();

        @Override
        public void execute(final JobExecutionContext jobExecutionContext) {
            RUNS.incrementAndGet();
        }
    }
}
