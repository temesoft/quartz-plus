package org.quartzplus.configuration;

import com.google.common.util.concurrent.Uninterruptibles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerKey;
import org.quartzplus.Application;
import org.quartzplus.Job;
import org.quartzplus.SimpleTriggerable;
import org.quartzplus.annotation.JobSpec;
import org.quartzplus.annotation.OnErrorSpec;
import org.quartzplus.domain.JobExecutionLog;
import org.quartzplus.service.InMemoryJobExecutionLogServiceImpl;
import org.quartzplus.service.JobExecutionLogService;
import org.quartzplus.service.JobsCollection;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.AutoConfigureDataJpa;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.apache.commons.lang3.RandomStringUtils.secure;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = Application.class,
        properties = "quartz-plus.job-execution-log.type=InMemory"
)
@AutoConfigureDataJpa
@TestConfiguration
@Import(InMemoryJobExecutionLogServiceImplTest.TestConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class InMemoryJobExecutionLogServiceImplTest {

    private static final String GROUP_NAME = "TestGroup";
    private static final String TEST_JOB_SIMPLE_NAME = "TestJobSimple";
    private static final String TEST_JOB_SIMPLE_TRIGGER = "TestJobSimpleTrigger";
    private static final String RETRY_TEST_JOB_NAME = "RetryTestJob";
    private static final String RETRY_TEST_JOB_TRIGGER = "RetryTestJobTrigger";

    @Autowired
    private ConfigurableApplicationContext appContext;

    @Test
    void testStoreFunctionality() throws InterruptedException, SchedulerException {
        assertThat(appContext.getBeansOfType(Scheduler.class)).isNotEmpty();
        final var scheduler = appContext.getBean(Scheduler.class);
        assertThat(scheduler.isStarted()).isTrue();
        assertThat(scheduler.isShutdown()).isFalse();

        final var groupNames = scheduler.getJobGroupNames();
        assertThat(groupNames).isNotEmpty();
        assertThat(groupNames).contains(GROUP_NAME);

        final var trigger = scheduler.getTrigger(TriggerKey.triggerKey(TEST_JOB_SIMPLE_TRIGGER, GROUP_NAME));
        assertThat(trigger).isNotNull();

        TestJob.countDownLatch = new CountDownLatch(2);
        assertThat(TestJob.countDownLatch.await(5, TimeUnit.SECONDS)).isTrue();
        final var jobExecutionLogService = appContext.getBean(JobExecutionLogService.class);
        assertThat(jobExecutionLogService).isInstanceOf(InMemoryJobExecutionLogServiceImpl.class);

        Uninterruptibles.sleepUninterruptibly(Duration.ofSeconds(5));

        final var jobExecutionLogs = jobExecutionLogService
                .getJobExecutionLogList(100,
                        0,
                        GROUP_NAME,
                        null,
                        TEST_JOB_SIMPLE_TRIGGER,
                        null);
        assertThat(jobExecutionLogs).isNotEmpty();
        jobExecutionLogs.forEach(log -> {
            assertThat(log.getSuccess()).isFalse();
            assertThat(log.getErrorMessage())
                    .startsWith("Error executing job \"" + GROUP_NAME + "." + TEST_JOB_SIMPLE_NAME + "\": ")
                    .contains("java.lang.RuntimeException: Test exception message #")
                    .doesNotContain("Retry policy");
            assertThat(log.getStackTrace()).doesNotContain("Suppressed:");
        });
        assertThat(jobExecutionLogService.clearJobExecutionLog(Instant.now()))
                .isGreaterThanOrEqualTo((int) jobExecutionLogs.getTotalElements());
    }

    @Test
    void testFailedRetriesLogLastExceptionWithEarlierAttemptsInStackTrace() {
        final var jobExecutionLogService = appContext.getBean(JobExecutionLogService.class);
        final var deadline = Instant.now().plusSeconds(10);
        var jobExecutionLogs = jobExecutionLogService.getJobExecutionLogList(10, 0, GROUP_NAME, null, RETRY_TEST_JOB_TRIGGER, null);
        while (jobExecutionLogs.isEmpty() && Instant.now().isBefore(deadline)) {
            Uninterruptibles.sleepUninterruptibly(Duration.ofMillis(100));
            jobExecutionLogs = jobExecutionLogService.getJobExecutionLogList(10, 0, GROUP_NAME, null, RETRY_TEST_JOB_TRIGGER, null);
        }
        assertThat(jobExecutionLogs).isNotEmpty();
        final var log = jobExecutionLogs.getContent().get(0);
        assertThat(log.getSuccess()).isFalse();
        assertThat(log.getErrorMessage())
                .isEqualTo("Error executing job \"" + GROUP_NAME + "." + RETRY_TEST_JOB_NAME
                        + "\": java.lang.IllegalStateException: Retry test attempt #4");
        assertThat(log.getStackTrace())
                .contains("Caused by: java.lang.IllegalStateException: Retry test attempt #4")
                .contains("Suppressed: java.lang.IllegalStateException: Retry test attempt #1")
                .contains("Suppressed: java.lang.IllegalStateException: Retry test attempt #2")
                .contains("Suppressed: java.lang.IllegalStateException: Retry test attempt #3")
                .doesNotContain("RetryException");
    }

    @Test
    void testMultiThread() {
        final var jobExecutionLogService = appContext.getBean(JobExecutionLogService.class);
        final var numberOfThreads = 1_000;
        final var listOfStartedThreads = IntStream.range(0, numberOfThreads)
                .parallel()
                .mapToObj(id -> new Worker(jobExecutionLogService))
                .toList().stream().map((Function<Worker, Thread>) worker -> {
                    worker.start();
                    return worker;
                }).toList();

        IntStream.range(0, numberOfThreads).parallel().forEach(value -> {
            try {
                listOfStartedThreads.get(value).join();
            } catch (InterruptedException e) {
                fail("Error while waiting for thread to finish: " + e.getMessage());
            }
        });

        final var updatedJobExecutionLogs = jobExecutionLogService
                .getJobExecutionLogList(10, 0, null, null, null, null);
        assertThat(updatedJobExecutionLogs.getTotalElements()).isGreaterThanOrEqualTo(numberOfThreads);
    }

    @Test
    void testListIsNewestFirstPagedAndFilteredByResultAndTime() {
        final var service = appContext.getBean(JobExecutionLogService.class);
        final var group = "InMemoryPagingGroup";
        final var now = Instant.now();
        for (var minutesAgo = 1; minutesAgo <= 5; minutesAgo++) {
            service.insertJobExecutionLog(log(group, minutesAgo % 2 == 0, minutesAgo, now.minus(Duration.ofMinutes(minutesAgo))));
        }

        final var secondPage = service.getJobExecutionLogList(2, 1, group, null, null, null);
        assertThat(secondPage.getTotalElements()).isEqualTo(5);
        assertThat(secondPage.getContent()).extracting(JobExecutionLog::getDuration).containsExactly(3L, 4L);

        final var lastPage = service.getJobExecutionLogList(2, 2, group, null, null, null);
        assertThat(lastPage.getContent()).extracting(JobExecutionLog::getDuration).containsExactly(5L);

        final var failures = service.getJobExecutionLogList(10, 0, group, null, null, null, false, null, null);
        assertThat(failures.getContent()).extracting(JobExecutionLog::getDuration).containsExactly(1L, 3L, 5L);

        final var window = service.getJobExecutionLogList(10, 0, group, null, null, null, null,
                now.minus(Duration.ofMinutes(4)), now.minus(Duration.ofMinutes(2)));
        assertThat(window.getContent()).extracting(JobExecutionLog::getDuration).containsExactly(3L, 4L);
    }

    @Test
    void testStatsAddRunsUpPerBucket() {
        final var service = appContext.getBean(JobExecutionLogService.class);
        final var group = "InMemoryStatsGroup";
        final var from = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MINUTES);
        service.insertJobExecutionLog(log(group, true, 100, from.plus(Duration.ofMinutes(1))));
        service.insertJobExecutionLog(log(group, false, 300, from.plus(Duration.ofMinutes(2))));
        service.insertJobExecutionLog(log(group, true, 50, from.plus(Duration.ofMinutes(12))));

        final var stats = service.getJobExecutionStats(from, from.plus(Duration.ofMinutes(20)), Duration.ofMinutes(10), group, null);

        assertThat(stats).hasSize(2);
        assertThat(stats.get(0).getSuccessCount()).isEqualTo(1);
        assertThat(stats.get(0).getFailureCount()).isEqualTo(1);
        assertThat(stats.get(0).getAverageDuration()).isEqualTo(200);
        assertThat(stats.get(0).getMaxDuration()).isEqualTo(300);
        assertThat(stats.get(1).getSuccessCount()).isEqualTo(1);
        assertThat(stats.get(1).getStart()).isEqualTo(from.plus(Duration.ofMinutes(10)));
    }

    @Test
    void testStatsWithSubMillisecondEndCountWholeMillisecondsBeforeIt() {
        final var service = appContext.getBean(JobExecutionLogService.class);
        final var group = "InMemorySubMillisecondGroup";
        final var to = Instant.now().truncatedTo(ChronoUnit.MILLIS).plusNanos(500_000);
        service.insertJobExecutionLog(log(group, false, 10, to.minusNanos(300_000)));
        service.insertJobExecutionLog(log(group, true, 10, to.minusNanos(1_300_000)));

        final var stats = service.getJobExecutionStats(to.minus(Duration.ofDays(1)), to, Duration.ofHours(1), group, null);

        assertThat(stats).hasSize(24);
        assertThat(stats.get(23).getSuccessCount()).isEqualTo(1);
        assertThat(stats.get(23).getFailureCount()).isZero();
    }

    @Test
    void testRunsWithTheSameTimeArePagedWithoutRepeats() {
        final var service = appContext.getBean(JobExecutionLogService.class);
        final var group = "InMemorySameTimeGroup";
        final var finished = Instant.now().minus(Duration.ofMinutes(1));
        IntStream.range(0, 3).forEach(i -> service.insertJobExecutionLog(log(group, true, i, finished)));

        final var ids = IntStream.range(0, 3)
                .mapToObj(page -> service.getJobExecutionLogList(1, page, group, null, null, null).getContent().get(0).getId())
                .toList();

        assertThat(ids).doesNotHaveDuplicates();
    }

    @Test
    void testClearRemovesOnlyRunsBeforeTheCutoff() {
        final var service = appContext.getBean(JobExecutionLogService.class);
        final var group = "InMemoryClearGroup";
        final var old = log(group, true, 1, Instant.now().minus(Duration.ofHours(3)));
        final var recent = log(group, true, 2, Instant.now().minus(Duration.ofMinutes(1)));
        service.insertJobExecutionLog(old);
        service.insertJobExecutionLog(recent);

        assertThat(service.clearJobExecutionLog(Instant.now().minus(Duration.ofHours(2)))).isGreaterThanOrEqualTo(1);

        assertThat(service.getJobExecutionLog(old.getId())).isEmpty();
        assertThat(service.getJobExecutionLog(recent.getId())).isPresent();
        assertThat(service.getJobExecutionLogList(10, 0, group, null, null, null).getContent())
                .extracting(JobExecutionLog::getId).containsExactly(recent.getId());
    }

    private static JobExecutionLog log(final String group, final boolean success, final long duration, final Instant finished) {
        return new JobExecutionLog(null, group, "Trigger", "Job", 5, success, success ? "Ok" : "Failed",
                "instance", "org.example.Job", duration, "", "{}", finished);
    }

    private static class Worker extends Thread {

        private final JobExecutionLogService jobExecutionLogService;

        public Worker(final JobExecutionLogService jobExecutionLogService) {
            this.jobExecutionLogService = jobExecutionLogService;
        }

        @Override
        public void run() {
            jobExecutionLogService.insertJobExecutionLog(
                    new JobExecutionLog(
                            secure().nextAlphanumeric(20),
                            secure().nextAlphanumeric(20),
                            secure().nextAlphanumeric(20),
                            "{}",
                            3,
                            true,
                            "errorMessage",
                            "executionInstanceId",
                            secure().nextAlphanumeric(20),
                            123456L,
                            secure().nextAlphanumeric(20),
                            secure().nextAlphanumeric(20),
                            Instant.now())
            );
        }
    }

    @AfterEach
    void clearEntries() {
        final var jobExecutionLogService = appContext.getBean(JobExecutionLogService.class);
        jobExecutionLogService.clearJobExecutionLog(Instant.now());
    }

    @JobSpec(jobName = TEST_JOB_SIMPLE_NAME, groupName = GROUP_NAME, triggerName = TEST_JOB_SIMPLE_TRIGGER)
    public static class TestJob extends Job implements SimpleTriggerable {

        private static final AtomicLong COUNTER = new AtomicLong(0);

        private static CountDownLatch countDownLatch = new CountDownLatch(1);

        @Override
        public void executeJob(final JobExecutionContext jobExecutionContext) {
            TestJob.countDownLatch.countDown();
            throw new RuntimeException("Test exception message #" + COUNTER.incrementAndGet());
        }

        @Override
        public int getRepeatCount() {
            return -1;
        }

        @Override
        public long getRepeatInterval() {
            return 100;
        }
    }

    @JobSpec(
            jobName = RETRY_TEST_JOB_NAME,
            groupName = GROUP_NAME,
            triggerName = RETRY_TEST_JOB_TRIGGER,
            onError = @OnErrorSpec(onErrorRepeatCount = 3)
    )
    public static class RetryTestJob extends Job implements SimpleTriggerable {

        private final AtomicInteger attempts = new AtomicInteger(0);

        @Override
        public void executeJob(final JobExecutionContext jobExecutionContext) {
            throw new IllegalStateException("Retry test attempt #" + attempts.incrementAndGet());
        }

        @Override
        public int getRepeatCount() {
            return -1;
        }

        @Override
        public long getRepeatInterval() {
            return 1000;
        }
    }

    @Configuration
    @Import(value = {
            QuartzPlusAutoConfiguration.class
    })
    static class TestConfig {

        @Bean
        JobsCollection jobsCollection() {
            return () -> List.of(TestJob.class, RetryTestJob.class);
        }
    }
}
