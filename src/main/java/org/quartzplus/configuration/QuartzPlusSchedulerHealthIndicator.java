package org.quartzplus.configuration;

import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartzplus.service.TriggerStateService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * A Spring Boot {@link HealthIndicator} that monitors the status of the Quartz Scheduler.
 * <p>
 * This component provides real-time health data to the Spring Boot Actuator health endpoint,
 * checking if the scheduler is started, in standby, or shut down. It also exposes
 * operational metadata such as the Quartz version and clustering status.
 * <p>
 * It also reports the number of triggers in Quartz's {@code ERROR} state ({@code errorTriggers}) and, when there are
 * any, the first {@value #MAX_ERROR_TRIGGER_NAMES} of them ({@code errorTriggerNames}). A trigger in {@code ERROR}
 * does not change the status: a stuck trigger should not take the application out of a load balancer.
 *
 * @see HealthIndicator
 * @see org.quartz.Scheduler
 */
public class QuartzPlusSchedulerHealthIndicator implements HealthIndicator {

    /**
     * The most trigger names listed in the {@code errorTriggerNames} detail.
     */
    public static final int MAX_ERROR_TRIGGER_NAMES = 10;

    private static final Logger LOGGER = LoggerFactory.getLogger(QuartzPlusSchedulerHealthIndicator.class);

    private final Scheduler quartzScheduler;
    private final TriggerStateService triggerStateService;

    /**
     * Constructs the health indicator with the provided Quartz {@link Scheduler}.
     *
     * @param quartzScheduler     the scheduler instance to monitor.
     * @param triggerStateService the source of the number of triggers in {@code ERROR}.
     */
    public QuartzPlusSchedulerHealthIndicator(final Scheduler quartzScheduler,
                                              final TriggerStateService triggerStateService) {
        this.quartzScheduler = quartzScheduler;
        this.triggerStateService = triggerStateService;
    }

    /**
     * Evaluates the health of the Quartz Scheduler.
     * <p>
     * The status is reported as:
     * <ul>
     *     <li><b>UP</b>: If the scheduler is initialized and started. Includes metadata
     *     details like version and clustering.</li>
     *     <li><b>DOWN</b>: If the scheduler is null, not started, or if an exception
     *     occurs during the check.</li>
     * </ul>
     *
     * @return a {@link Health} object containing status and detail information.
     */
    @Override
    public Health health() {
        final var builder = new Health.Builder();
        try {
            if (quartzScheduler != null) {
                if (quartzScheduler.isStarted()) {
                    builder.up()
                            .withDetail("version", quartzScheduler.getMetaData().getVersion())
                            .withDetail("clustered", quartzScheduler.getMetaData().isJobStoreClustered())
                            .withDetail("shutdown", quartzScheduler.isShutdown())
                            .withDetail("standby", quartzScheduler.isInStandbyMode());
                    addErrorTriggers(builder);
                    return builder.build();
                } else {
                    return builder.down()
                            .withDetail("reason", "Quartz scheduler is not started")
                            .build();
                }
            }
            return builder.down().withDetail("reason", "Quartz scheduler is null").build();
        } catch (Exception ex) {
            // Spring Boot 4 prefers reporting the exception in the health detail
            return builder.down(ex).build();
        }
    }

    private void addErrorTriggers(final Health.Builder builder) {
        try {
            final var errorTriggers = triggerStateService.getTriggerStates().errorTriggers();
            builder.withDetail("errorTriggers", errorTriggers.size());
            if (!errorTriggers.isEmpty()) {
                builder.withDetail("errorTriggerNames", errorTriggers.stream()
                        .limit(MAX_ERROR_TRIGGER_NAMES)
                        .map(TriggerKey::toString)
                        .toList());
            }
        } catch (final Exception e) {
            LOGGER.debug("Unable to read the number of triggers in {} state", Trigger.TriggerState.ERROR, e);
        }
    }
}
