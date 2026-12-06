package org.quartzplus.service;

import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerKey;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Service that counts the scheduler's triggers by state, for the trigger-state gauge and the health details.
 * <p>
 * Reading every trigger's state costs one job-store query per trigger group and one per trigger, so a summary is
 * shared by all readers and read again only once it is older than the service's cache time.
 *
 * @since 1.0.6
 */
public interface TriggerStateService {

    /**
     * Returns the number of triggers in each state, from a summary at most as old as the service's cache time.
     *
     * @return the current summary
     * @throws SchedulerException if the summary has to be read again and the scheduler cannot be read
     */
    TriggerStateSummary getTriggerStates() throws SchedulerException;

    /**
     * Number of triggers per state, and the triggers in {@code ERROR}.
     *
     * @param counts        number of triggers per state; a state no trigger is in is absent
     * @param errorTriggers keys of the triggers in {@code ERROR}, sorted by group and name
     * @param readAt        when the summary was read from the scheduler
     * @since 1.0.6
     */
    record TriggerStateSummary(Map<Trigger.TriggerState, Integer> counts,
                               List<TriggerKey> errorTriggers,
                               Instant readAt) {

        /**
         * Returns the number of triggers in the given state.
         *
         * @param state the trigger state
         * @return the number of triggers in that state, {@code 0} if none
         */
        public int count(final Trigger.TriggerState state) {
            return counts.getOrDefault(state, 0);
        }
    }
}
