package org.quartzplus.service;

import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * {@link TriggerStateService} that reads trigger states through the Quartz {@link Scheduler} API, so it works with
 * any job store, and keeps the summary for a fixed time.
 *
 * @since 1.0.6
 */
public class TriggerStateServiceImpl implements TriggerStateService {

    private final Scheduler scheduler;
    private final Duration cacheTime;
    private TriggerStateSummary summary;

    /**
     * Creates the service.
     *
     * @param scheduler the scheduler whose triggers are counted
     * @param cacheTime how long a summary is used before it is read again
     */
    public TriggerStateServiceImpl(final Scheduler scheduler, final Duration cacheTime) {
        this.scheduler = scheduler;
        this.cacheTime = cacheTime;
    }

    @Override
    public synchronized TriggerStateSummary getTriggerStates() throws SchedulerException {
        if (summary == null || !summary.readAt().plus(cacheTime).isAfter(Instant.now())) {
            summary = read();
        }
        return summary;
    }

    private TriggerStateSummary read() throws SchedulerException {
        final var counts = new EnumMap<Trigger.TriggerState, Integer>(Trigger.TriggerState.class);
        final var errorTriggers = new ArrayList<TriggerKey>();
        for (final var group : scheduler.getTriggerGroupNames()) {
            for (final var key : scheduler.getTriggerKeys(GroupMatcher.triggerGroupEquals(group))) {
                final var state = scheduler.getTriggerState(key);
                counts.merge(state, 1, Integer::sum);
                if (state == Trigger.TriggerState.ERROR) {
                    errorTriggers.add(key);
                }
            }
        }
        errorTriggers.sort(Comparator.comparing(TriggerKey::getGroup).thenComparing(TriggerKey::getName));
        return new TriggerStateSummary(Map.copyOf(counts), List.copyOf(errorTriggers), Instant.now());
    }
}
