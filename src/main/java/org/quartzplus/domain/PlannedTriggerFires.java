package org.quartzplus.domain;

import org.apache.commons.lang3.builder.ToStringBuilder;

import java.time.Instant;
import java.util.List;

/**
 * The fire times a trigger is planned to have in a time window, as the scheduler's schedule lists them: the trigger,
 * its job and state, and its first fire times in the window, skipping times its calendar excludes.
 *
 * @since 1.0.7
 */
public class PlannedTriggerFires {

    private final String triggerGroup;
    private final String triggerName;
    private final String jobGroup;
    private final String jobName;
    private final String state;
    private final List<Instant> fireTimes;
    private final boolean more;
    private final Instant finalFireTime;

    /**
     * Constructs the planned fires of one trigger.
     *
     * @param triggerGroup  the group of the trigger.
     * @param triggerName   the name of the trigger.
     * @param jobGroup      the group of the trigger's job.
     * @param jobName       the name of the trigger's job.
     * @param state         the trigger's state, such as {@code NORMAL} or {@code PAUSED}.
     * @param fireTimes     the first fire times in the window, in order; empty for a trigger that will not fire as it is.
     * @param more          {@code true} when the trigger fires more often in the window than {@code fireTimes} lists.
     * @param finalFireTime the last time the trigger will ever fire, or {@code null} when it fires without end.
     */
    public PlannedTriggerFires(final String triggerGroup,
                               final String triggerName,
                               final String jobGroup,
                               final String jobName,
                               final String state,
                               final List<Instant> fireTimes,
                               final boolean more,
                               final Instant finalFireTime) {
        this.triggerGroup = triggerGroup;
        this.triggerName = triggerName;
        this.jobGroup = jobGroup;
        this.jobName = jobName;
        this.state = state;
        this.fireTimes = List.copyOf(fireTimes);
        this.more = more;
        this.finalFireTime = finalFireTime;
    }

    public String getTriggerGroup() {
        return triggerGroup;
    }

    public String getTriggerName() {
        return triggerName;
    }

    public String getJobGroup() {
        return jobGroup;
    }

    public String getJobName() {
        return jobName;
    }

    public String getState() {
        return state;
    }

    public List<Instant> getFireTimes() {
        return fireTimes;
    }

    public boolean isMore() {
        return more;
    }

    public Instant getFinalFireTime() {
        return finalFireTime;
    }

    @Override
    public String toString() {
        return new ToStringBuilder(this)
                .append("triggerGroup", triggerGroup)
                .append("triggerName", triggerName)
                .append("jobGroup", jobGroup)
                .append("jobName", jobName)
                .append("state", state)
                .append("fireTimes", fireTimes)
                .append("more", more)
                .append("finalFireTime", finalFireTime)
                .toString();
    }
}
