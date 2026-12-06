package org.quartzplus.internal;

import org.quartz.Scheduler;
import org.quartzplus.service.QuartzExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Periodically puts back the triggers of this node's jobs that Quartz has set to its {@code ERROR} state, through
 * {@link QuartzExecutorService#resetRegisteredTriggersInError()}.
 * <p>
 * In a cluster, a node that does not have a job's class yet (for example the old node during a rolling deploy) can
 * acquire a firing of that job and set its trigger to {@code ERROR}, also after the new node has registered the job.
 * The check runs on its own daemon thread rather than as a Quartz job, so it does not depend on the scheduler it
 * repairs. It starts and stops with the application context.
 *
 * @since 1.0.6
 */
public class TriggerErrorRecoveryTask implements SmartLifecycle {

    private static final Logger LOGGER = LoggerFactory.getLogger(TriggerErrorRecoveryTask.class);

    private final QuartzExecutorService quartzExecutorService;
    private final Scheduler scheduler;
    private final Duration interval;
    private ScheduledExecutorService executor;

    /**
     * Creates the task; it starts checking once the application context starts.
     *
     * @param quartzExecutorService the service that knows this node's jobs and resets their triggers
     * @param scheduler             the scheduler; nothing is checked while it is not started, in standby or shut down
     * @param interval              the time between two checks
     */
    public TriggerErrorRecoveryTask(final QuartzExecutorService quartzExecutorService,
                                    final Scheduler scheduler,
                                    final Duration interval) {
        this.quartzExecutorService = quartzExecutorService;
        this.scheduler = scheduler;
        this.interval = interval;
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            final var thread = new Thread(runnable, "quartz-plus-error-recovery");
            thread.setDaemon(true);
            return thread;
        });
        final var millis = interval.toMillis();
        executor.scheduleWithFixedDelay(this::check, millis, millis, TimeUnit.MILLISECONDS);
        LOGGER.debug("Checking for triggers in ERROR state every {}", interval);
    }

    @Override
    public synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }

    private void check() {
        try {
            if (scheduler.isStarted() && !scheduler.isInStandbyMode() && !scheduler.isShutdown()) {
                quartzExecutorService.resetRegisteredTriggersInError();
            }
        } catch (final Exception e) {
            LOGGER.warn("Unable to check for triggers in ERROR state: {}", e.getMessage(), e);
        }
    }
}
