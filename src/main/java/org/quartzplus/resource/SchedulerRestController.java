package org.quartzplus.resource;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.swagger.v3.oas.annotations.Operation;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerKey;
import org.quartz.impl.matchers.GroupMatcher;
import org.quartzplus.Job;
import org.quartzplus.annotation.CronTriggerSpec;
import org.quartzplus.annotation.JobSpec;
import org.quartzplus.annotation.OnErrorSpec;
import org.quartzplus.annotation.SimpleTriggerSpec;
import org.quartzplus.annotation.TriggerSpec;
import org.quartzplus.annotation.TriggerState;
import org.quartzplus.configuration.Constants;
import org.quartzplus.configuration.QuartzPlusCommonConfiguration;
import org.quartzplus.configuration.QuartzPlusProperties;
import org.quartzplus.domain.JobExecutionLog;
import org.quartzplus.domain.QuartzExecutionNode;
import org.quartzplus.domain.SchedulerInfo;
import org.quartzplus.domain.TriggerDefinition;
import org.quartzplus.exception.JobServiceException;
import org.quartzplus.exception.JobTriggerIncorrectState;
import org.quartzplus.exception.JobTriggerNotFoundException;
import org.quartzplus.service.JobExecutionLogService;
import org.quartzplus.service.JobsCollection;
import org.quartzplus.service.QuartzExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.quartzplus.configuration.Constants.PARAMETER_NAME_GROUP_NAME;
import static org.quartzplus.configuration.Constants.PARAMETER_NAME_TRIGGER_NAME;
import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;
import static org.springframework.http.HttpStatus.OK;
import static org.springframework.web.bind.annotation.RequestMethod.DELETE;
import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.POST;
import static org.springframework.web.bind.annotation.RequestMethod.PUT;

/**
 * This spring controller provides REST api endpoints for job/trigger management
 */
@RestController
@RequestMapping("${quartz-plus.api-uri:/" + SchedulerRestController.SERVICE_URI + "}")
public class SchedulerRestController {

    private static final Logger LOGGER = LoggerFactory.getLogger(SchedulerRestController.class);

    public static final String SERVICE_URI = "scheduler";

    private static final String SERVICE_INFO_URI = ""; // root level
    private static final String GROUPS_URI = "/groups";
    private static final String TRIGGERS_URI = "/triggers";
    private static final String TRIGGER_URI = "/trigger";
    private static final String PAUSE_URI = "/trigger/pause";
    private static final String RESUME_URI = "/trigger/resume";
    private static final String RESET_URI = "/trigger/reset";
    private static final String JOBS_URI = "/jobs";
    private static final String JOBS_EXEC_URI = "/trigger/execute";
    private static final String LOGS_URI = "/log";
    private static final String NODES_URI = "/nodes";
    private static final String CREATE_URI = "/create";
    private static final String METRICS_URI = "/metrics";
    private static final String CONFIG_URI = "/config";
    private static final String LOGS_TIMELINE_URI = "/log/timeline";
    private static final String STATS_URI = "/stats";
    private static final String TRIGGER_FIRE_TIMES_URI = "/trigger/fire-times";
    private static final String MESSAGE = "message";
    private static final int MAX_TIMELINE_RUNS = 1000;
    private static final Duration MAX_STATS_RANGE = Duration.ofDays(31);
    private static final int MAX_STATS_BUCKETS = 200;
    private static final int MAX_FIRE_TIMES = 50;
    private static final int MAX_FIRE_TIMES_CHECKED = 10_000;
    private static final String EMPTY_JSON = "{}";
    private static final String METRIC_PREFIX_WITH_DOT = Job.METRIC_PREFIX + ".";

    private final Environment environment;
    private final Scheduler scheduler;
    private final JobExecutionLogService jobExecutionLogService;
    private final List<Class<? extends Job>> jobClassList;
    private final QuartzExecutorService quartzExecutorService;
    private final MeterRegistry meterRegistry;
    private final String quartzPlusVersion;
    private final String webUri;
    private final String apiUri;
    private final boolean createEnabled;

    public SchedulerRestController(final Environment environment,
                                   final Scheduler scheduler,
                                   final JobExecutionLogService jobExecutionLogService,
                                   final List<Class<? extends Job>> jobClassListValue,
                                   final List<JobsCollection> jobsCollections,
                                   final QuartzExecutorService quartzExecutorService,
                                   final MeterRegistry meterRegistry,
                                   final QuartzPlusProperties quartzPlusProperties,
                                   @Value("${quartz-plus-git.build.version}") final String quartzPlusVersion) {
        this.environment = environment;
        this.scheduler = scheduler;
        this.jobExecutionLogService = jobExecutionLogService;
        this.jobClassList = new ArrayList<>();
        this.jobClassList.addAll(jobClassListValue);
        jobsCollections.forEach(jobsCollection -> jobClassList.addAll(jobsCollection.getJobClassList()));
        this.jobClassList.sort(Comparator.comparing(Class::getName));
        this.quartzExecutorService = quartzExecutorService;
        this.meterRegistry = meterRegistry;
        this.quartzPlusVersion = quartzPlusVersion;
        this.webUri = quartzPlusProperties.getWebAdmin().getUri();
        this.apiUri = quartzPlusProperties.getApiUri();
        this.createEnabled = quartzPlusProperties.getApi().isCreateEnabled();
        LOGGER.info("Initializing quartz-plus rest api: {}", quartzPlusProperties.getApiUri());
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @RequestMapping(value = {SERVICE_INFO_URI, "/"}, method = GET)
    @Operation(summary = "Returns running quartz scheduler metadata", method = "GET")
    public ResponseEntity<SchedulerInfo> getSchedulerMetaData() throws SchedulerException {
        return new ResponseEntity<>(
                new SchedulerInfo(
                        scheduler.getMetaData(),
                        jobClassList,
                        Instant.now(),
                        jobExecutionLogService.getTablePrefix(),
                        jobExecutionLogService.getClass().getName(),
                        quartzPlusVersion,
                        webUri,
                        apiUri
                ),
                OK);
    }

    @RequestMapping(value = GROUPS_URI, method = GET)
    @Operation(summary = "Returns an array of group names", method = "GET")
    public ResponseEntity<List<String>> getGroupNames() throws SchedulerException {
        return new ResponseEntity<>(scheduler.getTriggerGroupNames(), OK);
    }

    @RequestMapping(value = TRIGGER_URI, method = GET)
    @Operation(summary = "Returns a serialized trigger definition object", method = "GET")
    public ResponseEntity<TriggerDefinition> getTrigger(
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName
    ) throws SchedulerException, JobTriggerNotFoundException {
        final var key = new TriggerKey(triggerName, groupName);
        if (scheduler.checkExists(key)) {
            return new ResponseEntity<>(new TriggerDefinition(scheduler.getTrigger(key), scheduler.getTriggerState(key)), OK);
        } else {
            throw new JobTriggerNotFoundException();
        }
    }

    @RequestMapping(value = TRIGGER_URI, method = DELETE)
    @Operation(summary = "Removes specified trigger from the schedule", method = "DELETE")
    public ResponseEntity<Trigger> unScheduleTrigger(
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName
    ) throws SchedulerException, JobTriggerNotFoundException {
        final var key = new TriggerKey(triggerName, groupName);
        if (scheduler.checkExists(key)) {
            final var trigger = scheduler.getTrigger(key);
            scheduler.unscheduleJob(key);
            return new ResponseEntity<>(trigger, HttpStatus.ACCEPTED);
        } else {
            throw new JobTriggerNotFoundException();
        }
    }

    @RequestMapping(value = JOBS_EXEC_URI, method = POST, consumes = "application/json")
    @Operation(summary = "Triggers specified job for immediate execution", method = "POST")
    public ResponseEntity<JobDetail> executeNow(
            @RequestParam(PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(PARAMETER_NAME_TRIGGER_NAME) final String triggerName,
            @RequestParam(Constants.PARAMETER_NAME_JOB_NAME) final String jobName,
            @RequestBody(required = false) final Map<String, Object> jsonDataMap
    ) throws SchedulerException, JobTriggerNotFoundException {
        final var jobDetail = scheduler.getJobDetail(new JobKey(jobName, groupName));
        final var trigger = scheduler.getTrigger(new TriggerKey(triggerName, groupName));
        if (jobDetail != null && trigger != null) {
            if (jsonDataMap != null && !jsonDataMap.isEmpty()) {
                jobDetail.getJobDataMap().putAll(jsonDataMap);
            }
            scheduler.triggerJob(new JobKey(jobName, groupName), jobDetail.getJobDataMap());
            return new ResponseEntity<>(jobDetail, HttpStatus.ACCEPTED);
        } else {
            throw new JobTriggerNotFoundException();
        }
    }

    @RequestMapping(value = PAUSE_URI, method = POST)
    @Operation(summary = "Pauses specified job", method = "POST")
    public ResponseEntity<Trigger> pauseJob(
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName
    ) throws SchedulerException, JobTriggerNotFoundException, JobTriggerIncorrectState {
        final var key = new TriggerKey(triggerName, groupName);
        if (scheduler.checkExists(key)) {
            if (scheduler.getTriggerState(key) != Trigger.TriggerState.PAUSED) {
                scheduler.pauseTrigger(key);
                return new ResponseEntity<Trigger>(scheduler.getTrigger(key), HttpStatus.ACCEPTED);
            } else {
                throw new JobTriggerIncorrectState();
            }
        } else {
            throw new JobTriggerNotFoundException();
        }
    }

    @RequestMapping(value = RESET_URI, method = POST)
    @Operation(summary = "Puts back a trigger that is in ERROR state, so it fires again", method = "POST")
    public ResponseEntity<Trigger> resetJob(
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName
    ) throws SchedulerException, JobTriggerNotFoundException, JobTriggerIncorrectState {
        final var key = new TriggerKey(triggerName, groupName);
        if (scheduler.checkExists(key)) {
            if (scheduler.getTriggerState(key) == Trigger.TriggerState.ERROR) {
                scheduler.resetTriggerFromErrorState(key);
                LOGGER.info("Trigger [{}] was reset from ERROR state through the API", key);
                return new ResponseEntity<Trigger>(scheduler.getTrigger(key), HttpStatus.ACCEPTED);
            } else {
                throw new JobTriggerIncorrectState();
            }
        } else {
            throw new JobTriggerNotFoundException();
        }
    }

    @RequestMapping(value = RESUME_URI, method = POST)
    @Operation(summary = "Resumes specified paused job", method = "POST")
    public ResponseEntity<Trigger> resumeJob(
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName
    ) throws SchedulerException, JobTriggerNotFoundException, JobTriggerIncorrectState {
        final var key = new TriggerKey(triggerName, groupName);
        if (scheduler.checkExists(key)) {
            if (scheduler.getTriggerState(key) == Trigger.TriggerState.PAUSED) {
                scheduler.resumeTrigger(key);
                return new ResponseEntity<Trigger>(scheduler.getTrigger(key), HttpStatus.ACCEPTED);
            } else {
                throw new JobTriggerIncorrectState();
            }
        } else {
            throw new JobTriggerNotFoundException();
        }
    }

    @GetMapping(JOBS_URI)
    @Operation(summary = "Returns a list of job details, and descriptions for specified group name, or all groups if none were specified",
            method = "GET")
    public ResponseEntity<List<JobDetail>> getGroupJobs(
            @RequestParam(value = Constants.PARAMETER_NAME_GROUP_NAME, required = false) final String groupName,
            @RequestParam(value = Constants.PARAMETER_NAME_JOB_NAME, required = false) final String jobName,
            @RequestParam(value = Constants.PARAMETER_NAME_INSTANCE_CLASS, required = false) final String instanceClass
    ) throws SchedulerException {
        final var result = Lists.<JobDetail>newArrayList();
        if (isNotBlank(instanceClass)) {
            // matched by name against the classes already known, never loaded: loading would run its static initialisers
            for (final var jobKey : scheduler.getJobKeys(GroupMatcher.anyJobGroup())) {
                final var jobDetail = scheduler.getJobDetail(jobKey);
                if (jobDetail != null && jobDetail.getJobClass().getName().equals(instanceClass)) {
                    result.add(jobDetail);
                }
            }
            if (result.isEmpty() && jobClassList.stream().noneMatch(jobClass -> jobClass.getName().equals(instanceClass))) {
                return new ResponseEntity<>(result, BAD_REQUEST);
            }
        } else if (isNotBlank(groupName) && isNotBlank(jobName)) {
            result.add(scheduler.getJobDetail(new JobKey(jobName, groupName)));
        } else {
            for (final var name : scheduler.getJobGroupNames()) {
                final var addGroup = !isNotBlank(groupName) || groupName.equals(name);
                if (addGroup) {
                    final var jobKeySet = scheduler.getJobKeys(GroupMatcher.jobGroupEquals(name));
                    for (final var jobKey : jobKeySet) {
                        result.add(scheduler.getJobDetail(jobKey));
                    }
                }
            }
            result.sort((jd, jd2) -> {
                int result1 = jd.getKey().getGroup().compareToIgnoreCase(jd2.getKey().getGroup());
                if (result1 == 0) {
                    result1 = jd.getKey().getName().compareToIgnoreCase(jd2.getKey().getName());
                }
                return result1;
            });
        }
        return new ResponseEntity<>(result, OK);
    }


    @RequestMapping(value = TRIGGERS_URI, method = GET)
    @Operation(summary = "Returns a list of trigger objects", method = "GET")
    public ResponseEntity<TriggerDefinition[]> getTriggers(
            @RequestParam(value = Constants.PARAMETER_NAME_GROUP_NAME, required = false) final String groupName,
            @RequestParam(value = Constants.PARAMETER_NAME_JOB_NAME, required = false) final String jobName
    ) throws SchedulerException {
        final Set<TriggerKey> triggerKeys;
        if (groupName != null && jobName != null) {
            final var triggerList = scheduler.getTriggersOfJob(new JobKey(jobName, groupName));
            triggerKeys = Sets.newHashSet();
            for (final var trigger : triggerList) {
                triggerKeys.add(trigger.getKey());
            }
        } else if (groupName != null) {
            triggerKeys = scheduler.getTriggerKeys(GroupMatcher.triggerGroupEquals(groupName));
        } else {
            triggerKeys = scheduler.getTriggerKeys(GroupMatcher.anyTriggerGroup());
        }
        final var triggerList = Lists.<TriggerDefinition>newArrayList();
        for (final var triggerKey : triggerKeys) {
            triggerList.add(new TriggerDefinition(scheduler.getTrigger(triggerKey), scheduler.getTriggerState(triggerKey)));
        }
        triggerList.sort((triggerDefinition, triggerDefinition2) -> {
            if (triggerDefinition == null || triggerDefinition2 == null) return 0;
            if (triggerDefinition.getTrigger() == null || triggerDefinition2.getTrigger() == null) return 0;
            int result = triggerDefinition.getTrigger().getKey().getGroup()
                    .compareToIgnoreCase(triggerDefinition2.getTrigger().getKey().getGroup());
            if (result == 0) {
                result = triggerDefinition.getTrigger().getKey().getName()
                        .compareToIgnoreCase(triggerDefinition2.getTrigger().getKey().getName());
            }
            return result;
        });
        return new ResponseEntity<>(triggerList.toArray(new TriggerDefinition[0]), OK);
    }

    @RequestMapping(value = LOGS_URI, method = GET)
    @Operation(description = "Returns an ordered, paginated list of latest JobExecutionLog entries, optionally only "
            + "successful or failed runs (success) and runs that finished in [from, to)", method = "GET")
    public ResponseEntity<?> getHistoryList(
            @RequestParam(value = Constants.PARAMETER_NAME_PAGE_SIZE, defaultValue = "10") final Integer pageSize,
            @RequestParam(value = Constants.PARAMETER_NAME_CURRENT_PAGE, defaultValue = "0") final Integer currentPage,
            @RequestParam(value = Constants.PARAMETER_NAME_GROUP_NAME, required = false) final String groupName,
            @RequestParam(value = Constants.PARAMETER_NAME_JOB_NAME, required = false) final String jobName,
            @RequestParam(value = Constants.PARAMETER_NAME_TRIGGER_NAME, required = false) final String triggerName,
            @RequestParam(value = Constants.PARAMETER_NAME_INSTANCE_CLASS, required = false) final String instanceClass,
            @RequestParam(value = Constants.PARAMETER_NAME_ID, required = false) final String jobExecutionLogId,
            @RequestParam(value = Constants.PARAMETER_NAME_SUCCESS, required = false) final Boolean success,
            @RequestParam(value = Constants.PARAMETER_NAME_FROM, required = false) final Instant from,
            @RequestParam(value = Constants.PARAMETER_NAME_TO, required = false) final Instant to
    ) {
        if (pageSize < 1 || currentPage < 0) {
            return badRequest("pageSize must be at least 1 and currentPage at least 0");
        }
        if (isNotBlank(jobExecutionLogId)) {
            final var jobExecutionLog = jobExecutionLogService.getJobExecutionLog(jobExecutionLogId);
            if (jobExecutionLog.isPresent()) {
                return new ResponseEntity<>(jobExecutionLog.get(), OK);
            } else {
                return new ResponseEntity<List<JobExecutionLog>>(BAD_REQUEST);
            }
        } else {
            return new ResponseEntity<>(
                    jobExecutionLogService.getJobExecutionLogList(
                            pageSize,
                            currentPage,
                            blankToNull(groupName),
                            blankToNull(jobName),
                            blankToNull(triggerName),
                            blankToNull(instanceClass),
                            success,
                            from,
                            to
                    ), OK);
        }
    }

    @GetMapping(LOGS_TIMELINE_URI)
    @Operation(summary = "Returns the latest runs that finished in [from, to) (default: the last hour), newest first, "
            + "without their job data and output", method = "GET")
    public ResponseEntity<?> getExecutionTimeline(
            @RequestParam(value = Constants.PARAMETER_NAME_FROM, required = false) final Instant from,
            @RequestParam(value = Constants.PARAMETER_NAME_TO, required = false) final Instant to,
            @RequestParam(value = Constants.PARAMETER_NAME_GROUP_NAME, required = false) final String groupName,
            @RequestParam(value = Constants.PARAMETER_NAME_JOB_NAME, required = false) final String jobName,
            @RequestParam(value = Constants.PARAMETER_NAME_LIMIT, defaultValue = "500") final int limit
    ) {
        final var end = to == null ? Instant.now() : to;
        final var start = from == null ? end.minus(Duration.ofHours(1)) : from;
        if (!start.isBefore(end)) {
            return badRequest("from must be before to");
        }
        if (limit < 1 || limit > MAX_TIMELINE_RUNS) {
            return badRequest("limit must be between 1 and " + MAX_TIMELINE_RUNS);
        }
        final var runs = jobExecutionLogService
                .getJobExecutionLogList(limit, 0, blankToNull(groupName), blankToNull(jobName), null, null, null, start, end)
                .getContent()
                .stream()
                .map(log -> new JobExecutionLog(log.getId(), log.getGroupName(), log.getTriggerName(), log.getJobName(),
                        log.getPriority(), log.getSuccess(), log.getErrorMessage(), log.getFireInstanceId(),
                        log.getInstanceClass(), log.getDuration(), null, null, log.getCreateTime()))
                .toList();
        return new ResponseEntity<>(runs, OK);
    }

    @GetMapping(STATS_URI)
    @Operation(summary = "Returns the runs that finished in [from, to) (default: the last 24 hours), added up per "
            + "bucket of bucketSeconds (default: one hour); optionally only one group or job", method = "GET")
    public ResponseEntity<?> getExecutionStats(
            @RequestParam(value = Constants.PARAMETER_NAME_FROM, required = false) final Instant from,
            @RequestParam(value = Constants.PARAMETER_NAME_TO, required = false) final Instant to,
            @RequestParam(value = Constants.PARAMETER_NAME_BUCKET_SECONDS, defaultValue = "3600") final long bucketSeconds,
            @RequestParam(value = Constants.PARAMETER_NAME_GROUP_NAME, required = false) final String groupName,
            @RequestParam(value = Constants.PARAMETER_NAME_JOB_NAME, required = false) final String jobName
    ) {
        // statistics are counted in whole milliseconds, like the stored run times
        final var end = (to == null ? Instant.now() : to).truncatedTo(ChronoUnit.MILLIS);
        final var start = from == null ? end.minus(Duration.ofDays(1)) : from.truncatedTo(ChronoUnit.MILLIS);
        if (!start.isBefore(end)) {
            return badRequest("from must be at least one millisecond before to");
        }
        final var range = Duration.between(start, end);
        if (range.compareTo(MAX_STATS_RANGE) > 0) {
            return badRequest("The range may be at most " + MAX_STATS_RANGE.toDays() + " days");
        }
        if (bucketSeconds < 1 || bucketSeconds > MAX_STATS_RANGE.toSeconds()) {
            return badRequest("bucketSeconds must be between 1 and " + MAX_STATS_RANGE.toSeconds());
        }
        if ((range.toMillis() + bucketSeconds * 1000 - 1) / (bucketSeconds * 1000) > MAX_STATS_BUCKETS) {
            return badRequest("At most " + MAX_STATS_BUCKETS + " buckets: choose a larger bucketSeconds");
        }
        return new ResponseEntity<>(jobExecutionLogService.getJobExecutionStats(
                start,
                end,
                Duration.ofSeconds(bucketSeconds),
                blankToNull(groupName),
                blankToNull(jobName)
        ), OK);
    }

    @GetMapping(TRIGGER_FIRE_TIMES_URI)
    @Operation(summary = "Returns the next fire times of a trigger, skipping times its calendar excludes", method = "GET")
    public ResponseEntity<?> getNextFireTimes(
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName,
            @RequestParam(value = Constants.PARAMETER_NAME_COUNT, defaultValue = "5") final int count
    ) throws SchedulerException, JobTriggerNotFoundException {
        if (count < 1 || count > MAX_FIRE_TIMES) {
            return badRequest("count must be between 1 and " + MAX_FIRE_TIMES);
        }
        final var key = new TriggerKey(triggerName, groupName);
        final var trigger = scheduler.getTrigger(key);
        if (trigger == null) {
            throw new JobTriggerNotFoundException();
        }
        final var calendar = trigger.getCalendarName() == null ? null : scheduler.getCalendar(trigger.getCalendarName());
        final var result = new ArrayList<Instant>();
        var next = trigger.getNextFireTime();
        // a calendar may exclude many fire times in a row; the bound keeps an all-excluding calendar from looping
        for (var checked = 0; next != null && result.size() < count && checked < MAX_FIRE_TIMES_CHECKED; checked++) {
            if (calendar == null || calendar.isTimeIncluded(next.getTime())) {
                result.add(next.toInstant());
            }
            next = trigger.getFireTimeAfter(next);
        }
        return new ResponseEntity<>(result, OK);
    }

    /**
     * Answers {@code 501} when the host's {@link JobExecutionLogService} cannot filter or aggregate as asked.
     */
    @ExceptionHandler(UnsupportedOperationException.class)
    public ResponseEntity<Map<String, String>> handleUnsupported(final UnsupportedOperationException e) {
        return new ResponseEntity<>(Map.of(MESSAGE, String.valueOf(e.getMessage())), HttpStatus.NOT_IMPLEMENTED);
    }

    private static ResponseEntity<Map<String, String>> badRequest(final String message) {
        return new ResponseEntity<>(Map.of(MESSAGE, message), BAD_REQUEST);
    }

    // an empty filter parameter means no filter, as in the built-in in-memory execution log
    private static String blankToNull(final String value) {
        return isNotBlank(value) ? value : null;
    }

    @RequestMapping(value = NODES_URI, method = GET)
    @Operation(summary = "Returns a list of scheduler execution nodes", method = "GET")
    public ResponseEntity<List<QuartzExecutionNode>> getAvailableNodes() {
        return new ResponseEntity<>(jobExecutionLogService.getQuartzExecutionNodeList(), OK);
    }

    @RequestMapping(value = METRICS_URI, method = GET)
    @Operation(summary = "Returns quartz scheduler metrics", method = "GET")
    public ResponseEntity<Map<String, ?>> getMetrics() throws SchedulerException {
        final var meters = meterRegistry.getMeters();
        final var jobList = Lists.<String>newArrayList();
        for (final var meter : meters) {
            final var meterKey = meter.getId().getName();
            if (meterKey.startsWith(METRIC_PREFIX_WITH_DOT)) {
                final var groupAndName = meterKey
                        .replace(Job.METRIC_PREFIX + ".", "")
                        .replace(".success", "")
                        .replace(".duration", "")
                        .replace(".failure", "");
                if (!jobList.contains(groupAndName)) {
                    jobList.add(groupAndName);
                }
            }
        }
        final Map<String, ?> map = Map.of(
                "instanceId", scheduler.getSchedulerInstanceId(),
                "clustered", scheduler.getMetaData().isJobStoreClustered(),
                "jobList", jobList,
                "meters", onlyExecutionRelatedMetrics(meterRegistry.getMeters(), false),
                "timers", onlyExecutionRelatedMetrics(meterRegistry.getMeters(), true)
        );
        return new ResponseEntity<>(map, OK);
    }

    @RequestMapping(value = CONFIG_URI, method = GET)
    @Operation(summary = "Returns all configuration properties used", method = "GET")
    public ResponseEntity<Map<String, Object>> getConfig() {
        final var sourceProps = QuartzPlusCommonConfiguration.getConfigProperties(environment);
        final var result = Maps.<String, Object>newTreeMap();
        for (final var key : sourceProps.keySet()) {
            if (key.contains("password") || key.contains("user") || key.contains("secret")) {
                result.put(key, "********");
            } else {
                result.put(key, sourceProps.get(key));
            }
        }
        return new ResponseEntity<>(result, OK);
    }

    private Map<String, ?> onlyExecutionRelatedMetrics(final List<Meter> meterList, final boolean timersOnly) {
        return meterList.stream()
                .filter(meter -> {
                    if (timersOnly) {
                        return meter instanceof Timer;
                    } else {
                        return true;
                    }
                })
                .filter(meter -> meter.getId().getName().startsWith(METRIC_PREFIX_WITH_DOT))
                .collect(Collectors.toMap(meter -> meter.getId().getName(), meter -> {
                    if (timersOnly) {
                        return new double[]{
                                ((Timer) meter).mean(TimeUnit.MILLISECONDS),
                                ((Timer) meter).max(TimeUnit.MILLISECONDS)
                        };
                    } else {
                        return meter.measure().iterator().next().getValue();
                    }
                }));
    }

    @RequestMapping(value = CREATE_URI, method = PUT)
    @Operation(summary = "Creates a new job/ trigger with specified parameters", method = "PUT")
    public ResponseEntity<String> createJob(
            @RequestParam(value = Constants.PARAMETER_NAME_INSTANCE_CLASS) final String jobClass,
            @RequestParam(value = PARAMETER_NAME_GROUP_NAME) final String groupName,
            @RequestParam(value = Constants.PARAMETER_NAME_JOB_NAME) final String jobName,
            @RequestParam(value = PARAMETER_NAME_TRIGGER_NAME) final String triggerName,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_JOB_DESCRIPTION, defaultValue = "") final String jobDescription,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_START_PAUSED, defaultValue = "false") final boolean startPaused,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_CALENDAR, defaultValue = "org.quartzplus.calendar.NoRestrictionsCalendar") final String calendar,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_JSON_DATA, defaultValue = "{}") final String jsonData,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_CRON_EXP) final String cronExpression,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_TIME_ZONE, defaultValue = "UTC") final String timeZone,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_REPEAT_COUNT) final Integer repeatCount,
            @RequestParam(required = false, value = Constants.PARAMETER_NAME_REPEAT_INTERVAL) final Long repeatInterval
    ) throws SchedulerException, IllegalAccessException, JobServiceException, InstantiationException, IOException {
        if (!createEnabled) {
            return new ResponseEntity<>(NOT_FOUND);
        }
        try {
            // loaded without initialising, so a class that is not a job never runs its static initialisers
            final var loadedClass = Class.forName(jobClass, false, SchedulerRestController.class.getClassLoader());
            if (!Job.class.isAssignableFrom(loadedClass)) {
                return new ResponseEntity<>("Class " + jobClass + " should extend class " + Job.class.getName(), BAD_REQUEST);
            }
            final var clazz = loadedClass.asSubclass(Job.class);
            final var triggerParameterOverridesBuilder = ImmutableMap.<String, Object>builder();
            if (isNotBlank(cronExpression)) {
                triggerParameterOverridesBuilder.put(Constants.PARAMETER_NAME_CRON_EXP, cronExpression);
            }
            if (isNotBlank(timeZone)) {
                triggerParameterOverridesBuilder.put(Constants.PARAMETER_NAME_TIME_ZONE, TimeZone.getTimeZone(timeZone));
            }
            if (repeatCount != null) {
                triggerParameterOverridesBuilder.put(Constants.PARAMETER_NAME_REPEAT_COUNT, repeatCount);
            }
            if (repeatInterval != null) {
                triggerParameterOverridesBuilder.put(Constants.PARAMETER_NAME_REPEAT_INTERVAL, repeatInterval);
            }
            @SuppressWarnings("ImmutableAnnotationChecker") // no format
            final var jobSpec = new JobSpec() {
                @Override
                public String jobName() {
                    return jobName;
                }

                @Override
                public String groupName() {
                    return groupName;
                }

                @Override
                public String triggerName() {
                    return triggerName;
                }

                @Override
                public String jobDescription() {
                    return jobDescription;
                }

                @Override
                public int hashCode() {
                    return super.hashCode();
                }

                @Override
                public boolean equals(final Object obj) {
                    return super.equals(obj);
                }

                @Override
                public TriggerState triggerState() {
                    return new TriggerState() {
                        @Override
                        public State enabled() {
                            return State.ENABLED;
                        }

                        @Override
                        public String enabledExp() {
                            return null;
                        }

                        @Override
                        public StartType startType() {
                            return startPaused ? StartType.PAUSED : StartType.UNPAUSED;
                        }

                        @Override
                        public String startTypeExp() {
                            return null;
                        }

                        @Override
                        public Class<? extends Annotation> annotationType() {
                            return TriggerState.class;
                        }

                        @Override
                        public int hashCode() {
                            return super.hashCode();
                        }

                        @Override
                        public boolean equals(final Object obj) {
                            return super.equals(obj);
                        }
                    };
                }

                @Override
                @SuppressWarnings("ImmutableAnnotationChecker")
                public TriggerSpec trigger() {
                    return new TriggerSpec() {
                        @Override
                        public SimpleTriggerSpec simpleTrigger() {
                            if (repeatCount != null && repeatInterval != null) {
                                return new SimpleTriggerSpec() {
                                    @Override
                                    public int repeatCount() {
                                        return repeatCount;
                                    }

                                    @Override
                                    public String repeatCountExp() {
                                        return "";
                                    }

                                    @Override
                                    public long repeatInterval() {
                                        return repeatInterval;
                                    }

                                    @Override
                                    public String repeatIntervalExp() {
                                        return "";
                                    }

                                    @Override
                                    public Class<? extends Annotation> annotationType() {
                                        return SimpleTriggerSpec.class;
                                    }

                                    @Override
                                    public int hashCode() {
                                        return super.hashCode();
                                    }

                                    @Override
                                    public boolean equals(final Object obj) {
                                        return super.equals(obj);
                                    }
                                };
                            }
                            return null;
                        }

                        @Override
                        public CronTriggerSpec cronTrigger() {
                            if (isNotBlank(cronExpression)) {
                                return new CronTriggerSpec() {
                                    @Override
                                    public String cronExpression() {
                                        return cronExpression;
                                    }

                                    @Override
                                    public String cronExpressionExp() {
                                        return "";
                                    }

                                    @Override
                                    public String timeZone() {
                                        return timeZone;
                                    }

                                    @Override
                                    public String timeZoneExp() {
                                        return "";
                                    }

                                    @Override
                                    public Class<? extends Annotation> annotationType() {
                                        return CronTriggerSpec.class;
                                    }

                                    @Override
                                    public int hashCode() {
                                        return super.hashCode();
                                    }

                                    @Override
                                    public boolean equals(final Object obj) {
                                        return super.equals(obj);
                                    }
                                };
                            }
                            return null;
                        }

                        @Override
                        public Class<? extends Annotation> annotationType() {
                            return null;
                        }

                        @Override
                        public int hashCode() {
                            return super.hashCode();
                        }

                        @Override
                        public boolean equals(final Object obj) {
                            return super.equals(obj);
                        }
                    };
                }

                @Override
                public OnErrorSpec onError() {
                    return new OnErrorSpec() {
                        @Override
                        public int onErrorRepeatCount() {
                            return 0;
                        }

                        @Override
                        public String onErrorRepeatCountExp() {
                            return "";
                        }

                        @Override
                        public int onErrorRepeatDelay() {
                            return 0;
                        }

                        @Override
                        public String onErrorRepeatDelayExp() {
                            return "";
                        }

                        @Override
                        public Class<? extends Annotation> annotationType() {
                            return OnErrorSpec.class;
                        }

                        @Override
                        public int hashCode() {
                            return super.hashCode();
                        }

                        @Override
                        public boolean equals(final Object obj) {
                            return super.equals(obj);
                        }
                    };
                }

                @Override
                public String calendarClass() {
                    return calendar;
                }

                @Override
                public Class<? extends Annotation> annotationType() {
                    return JobSpec.class;
                }
            };
            final var builder = ImmutableMap.<String, Object>builder();
            if (isNotBlank(jsonData) && !EMPTY_JSON.equals(jsonData)) {
                builder.putAll(OBJECT_MAPPER.readValue(jsonData, Map.class));
            }

            final var result = quartzExecutorService.registerJobClass(
                    scheduler,
                    clazz,
                    jobSpec,
                    builder.build(),
                    triggerParameterOverridesBuilder.build()
            );
            if (result.isRegistered()) {
                return new ResponseEntity<>(result.getMessage(), HttpStatus.CREATED);
            } else if (result.isAlreadyExist()) {
                return new ResponseEntity<>(result.getMessage(), HttpStatus.ALREADY_REPORTED);
            } else if (result.isDisabled()) {
                return new ResponseEntity<>(result.getMessage(), HttpStatus.NOT_MODIFIED);
            } else {
                // this should not happen, but just in case...BAD_REQUEST
                return new ResponseEntity<>(result.getMessage(), BAD_REQUEST);
            }
        } catch (final NoSuchMethodException | ClassNotFoundException | InvocationTargetException cnf) {
            return new ResponseEntity<>("Class invocation error: " + cnf.getMessage(), BAD_REQUEST);
        }
    }
}
