# Changes

### Version 1.0.7 (2026-12-07)
- Web admin Instance metrics page (and `GET {api-uri}/metrics`) failed with "Duplicate key jobs.triggers" since 1.0.6: only the meters a job registers for its runs (untagged counters `jobs.<group>.<job>.success|failure`, untagged timer `jobs.<group>.<job>.duration`) are listed now; the `jobs.triggers` gauge and a host's own `jobs.*` meters are left out
- Group and job names on the Instance metrics page are cut from the meter name at its ends only (a job named `sync.success.mail` was listed as `sync.mail`); new `JobMetricTypeEnum.getMetricSuffix()`
- New API call `GET {api-uri}/schedule?from=..&to=..`: the planned fire times of every trigger in the range (default: the next hour, at most 31 days), skipping times its calendar excludes, at most 100 per trigger (`more` says there are more), with the trigger's state and final fire time; none for a paused, `ERROR` or complete trigger
- Web admin: new Schedule page, one row per trigger, with the runs of the last 1, 6 or 24 hours, a line at now and the fires planned for as many hours ahead (a striped band for a trigger with more than 100); paused and `ERROR` triggers are greyed, "Run now" runs get a row per job; a click opens the run's log or the trigger. The Dashboard "Next to fire" card links to it

### Version 1.0.6 (2026-11-28)
- **Actuator endpoint id changed from `quartz-plus` to `quartzplus`**: the path is now `/actuator/quartzplus` and the exposure name `quartzplus` (Spring Boot warned that `quartz-plus` is not a valid endpoint id); to keep the old path, set `management.endpoints.web.path-mapping.quartzplus=quartz-plus`
- Flyway scripts no longer drop the tables they create: on an empty database they logged a warning per table, and on a schema that already had Quartz tables but no quartz-plus history they silently replaced them; such a start now fails with "table already exists"
- MySQL scripts create the tables in `utf8mb4` instead of the deprecated `utf8` alias, and without integer display widths (`INT(11)`, `BIGINT(13)`), so an empty MySQL 8.4 / 9.x database starts without Flyway `DB:` warnings
- Databases migrated by an earlier version have the old checksums of the changed `V1_2` / `V1_3` scripts: quartz-plus updates those two checksums at start-up; any other Flyway validation problem still stops the start-up
- Flyway no longer runs quartz-plus migrations in out-of-order mode, which logged a warning on every start
- Triggers of jobs registered on this node that Quartz has set to `ERROR` (e.g. an old node of a cluster that cannot load a new job's class during a rolling deploy) are reset at registration and every `quartz-plus.error-recovery.interval` (default 1 minute) on a separate thread, logged at WARN; switch off with `quartz-plus.error-recovery.enabled=false`. Triggers of other jobs are left in `ERROR`
- New gauge `jobs.triggers` with a `state` tag (normal, paused, blocked, error, complete), read when scraped and cached for 10 seconds
- Health indicator reports `errorTriggers` (and up to 10 `errorTriggerNames`) and stays UP; it is now registered by the auto-configuration, so it is present in every host, not only one that scans the `org.quartzplus` package
- New API call `POST {api-uri}/trigger/reset?groupName=..&triggerName=..` puts back a trigger in `ERROR` (`404` unknown trigger, `400` when not in `ERROR`)
- Web admin: a trigger in `ERROR` has a Reset button (trigger list and trigger details, with an explanation on the details page), and the Dashboard shows a warning with a link to those triggers
- Tests run against MySQL 8.4, MySQL 9.7 and PostgreSQL 17 with Testcontainers (skipped without Docker)
- Registering a job whose trigger is missing but whose job is still stored (left by a start that failed between storing the job and its trigger, for example on a database deadlock) deletes the leftover job and schedules it again, instead of failing with `ObjectAlreadyExistsException` on every start
- Web admin next fire times (Dashboard "Next to fire", trigger list, trigger details) read "now" once the time has passed and the page has not been refreshed yet, instead of "x seconds ago"
- Web admin auto refresh skips a tick while the previous load of a page is still running; before, an endpoint slower than the refresh interval had every answer dropped and the page stopped updating (or stayed on "Loading…")
- Web admin shows an error when the API answers with something other than JSON (e.g. a login page after the session expired) instead of breaking the page
- Web admin reports the same failing refresh once instead of with a new toast every few seconds; "refresh now" reports it again
- Web admin execution logs go to the last page when the page shown has run empty (e.g. after the cleanup job removed old runs)
- Web admin "Run now" and "Remove trigger" show a failure inside their dialog, where it can be read (a toast was covered by the dialog's backdrop); the run-now dialog no longer shows the error of an earlier attempt
- Web admin navigation on narrow screens is hidden from the keyboard and screen readers while it is closed
- Web admin loads the scheduler's metadata again with every refresh, so a failed first load is retried and the Dashboard's scheduler status stays current
- Web admin ignores a malformed `%` escape in the page address instead of failing to render
- Web admin trigger list sorts triggers without a previous or next fire time last in both directions
- Web admin durations and relative times are rounded before their unit is chosen ("1 min 0 s" instead of "60 s", "in 1 minute" instead of "in 60 seconds")
- API `GET {api-uri}/stats` counts in whole milliseconds: a `from` or `to` with sub-millisecond digits could make the in-memory execution log fail with `500` (array index out of bounds) or put runs in the wrong bucket, and a range shorter than a millisecond failed with `500` on a database; such a range is now refused with `400`
- API `GET {api-uri}/stats` refuses a `bucketSeconds` above 31 days with `400` (a huge value overflowed and failed with `500`)
- API `GET {api-uri}/log` refuses `pageSize` below 1 or `currentPage` below 0 with `400` (was `500`); a page far beyond the end is empty on a database too (the offset overflowed and could return the first page)
- API `GET {api-uri}/log` and `GET {api-uri}/log/timeline` ignore empty filter parameters (e.g. `groupName=`) with every execution log service; the database-backed log matched them literally and found nothing
- Execution logs with the same finish time are ordered by id as well, so paging neither repeats nor skips them
- In-memory execution log reads a single entry and removes old entries under the queue's lock, so a concurrent insert cannot break them
- Execution log table indexed on `createTime` on MySQL / MariaDB and H2 (new Flyway migration `V1_4__add_job_log_create_time_index.sql`; PostgreSQL has had the index since `V1_3`): statistics, time filters and paging of the execution logs no longer scan the whole table; README "Upgrading to 1.0.6" says what hosts that run the scripts themselves need to do
- Project version `1.0.6`

### Version 1.0.5 (2026-11-27)
- README shows a screenshot of the web admin Dashboard (`docs/images/`), light or dark to match the reader's GitHub theme
- Web admin UI rewritten: Preact 11 and htm as plain ES modules, no build step; AngularJS, jQuery, Bootstrap 3, Bootswatch, Moment.js, AngularJS-Toaster, Bootstrap Toggle and js-cookie are removed (about 940 KB of vendored files replaced by about 35 KB); same URL, same settings, same page addresses (`#/logs?...`, `#/trigger/<group>/<trigger>`), so links into the UI keep working
- Web admin has a new look: left navigation with icons (Lucide, shipped as one same-origin SVG sprite), cards and tables on one set of colour variables for the light and the dark theme
- Web admin theme switch with three modes in the top bar: device (the default; follows the operating system, also when it changes while the page is open), light and dark; a choice made in 1.0.4 is kept
- Web admin refresh control: interval (off, 5, 10, 30 or 60 seconds; a 1.0.4 "on" means 10 s), "refresh now", and how long ago the page was updated; no polling while the browser tab is hidden
- Web admin works on narrow screens: below 900 px the navigation opens from a menu button, tables scroll sideways
- Web admin times use a 24-hour clock (they were shown with a 12-hour clock and no AM/PM)
- Web admin trigger details: run-now dialog checks that the job data is a JSON object before sending it; removing a trigger asks in a dialog instead of the browser's `confirm()`; pause, resume and remove act on the trigger's own group (they used the job's group)
- Web admin passes names to the API URL-encoded, so groups, jobs and triggers with `&`, `#` or spaces work from the UI
- Web admin shows "Cluster nodes" in the navigation only for a clustered scheduler, from the first page opened (before, only after the Scheduler page had been opened)
- Web admin execution logs show the duration and, for failures, the message of each run; "run now" executions are marked instead of linking to a trigger that no longer exists
- Web admin pages that were opened with a filter (e.g. "Executions" of one job) name it and offer to show all
- Unused web admin timeline template and its CSS removed (no page loaded them)
- Build copies the whole web admin folder without resource filtering, since its scripts use `${...}` in template strings
- Web admin Dashboard, the new start page: triggers by state, runs, success rate and mean duration over the last hour, 24 hours or 7 days, a chart of successful and failed runs, the latest failures, the triggers that fire next and the cluster's nodes; the state bar links to the trigger list filtered by state
- Web admin trigger list: search, filter by state, sortable columns, and pause, resume and run now on each row
- Web admin trigger details: the cron expression in words (cronstrue), the next five fire times, and a chart of the job's mean and longest duration
- Web admin execution logs: filter by result and by time on the server (the text filter still searches the page shown), and a Timeline view of the last 15 minutes to 24 hours as bars per job; a click on a bar opens the run
- Web admin execution details: job data indented when it is JSON, copy and line-wrap buttons on the job data and the output
- Web admin charts drawn with Chart.js 4.6.2 and cron descriptions with cronstrue 3.51.0, both bundled in the jar
- API `GET {api-uri}/stats`: runs added up per time bucket (`from`, `to`, `bucketSeconds`, optional `groupName` and `jobName`), at most 31 days and 200 buckets
- API `GET {api-uri}/log` takes `success`, `from` and `to`; `GET {api-uri}/log/timeline` returns the latest runs of a time window without their job data and output
- API `GET {api-uri}/trigger/fire-times`: the next fire times of a trigger, skipping times its calendar excludes
- `JobExecutionLogService` gains `getJobExecutionLogList(..., success, from, to)` and `getJobExecutionStats(...)` as default methods, so a host's own implementation keeps compiling; until it overrides them, the new filters and the statistics are answered `501`
- In-memory execution log returns its entries newest first and one page at a time (it returned every entry, oldest first, whatever page was asked for)
- Project version `1.0.5`

### Version 1.0.4 (2026-10-25)
- Web admin remembers the refresh toggle in the browser's `localStorage` (previously a session cookie that only kept "refresh disabled" until the browser closed); switching it on refreshes the current page right away instead of at the next page change, and only one refresh loop runs at a time; an existing `__autoRefreshToggle` cookie is carried over once
- Web admin dark theme: a theme button in the top bar switches between light (Bootswatch "spacelab") and dark (Bootswatch "darkly" 3.4.1, vendored without its Google Fonts import), remembered in `localStorage`; without a stored choice the UI follows the system's light or dark setting; `theme.js` applies the theme before the page is painted, so a dark page does not flash light
- Project version `1.0.4-SNAPSHOT`

### Version 1.0.3
- README section "Securing the web admin and the API": both paths must be protected by the host, one prefix for both, an example Spring Security rule (the one the tests use), CSRF, the UI's headers and the create switch
- Web admin passes requests for the API on when `api-uri` lies below `web-admin.uri` (e.g. `/admin/scheduler` and `/admin/scheduler/api`); before, the UI's filter caught them and the API could not be reached in that layout
- Project version `1.0.3`
- Web admin front-end libraries are bundled in the jar under `webadmin/vendor/` and loaded with relative URLs, so the UI makes no request to another host; versions, npm sources and integrity hashes are listed in `webadmin/vendor/README.md`
- Front-end libraries upgraded within their lines: AngularJS, angular-route and angular-animate 1.8.3 (from 1.2.6/1.2.0), jQuery 3.7.1 (from 1.12.0), Bootstrap and the Bootswatch "spacelab" theme 3.4.1 (from 3.3.6), Moment.js 2.31.0, AngularJS-Toaster 3.0.0, Bootstrap Toggle 2.2.2; `jquery-cookie` replaced by `js-cookie` 3.0.8; `html5shiv`, `respond.js` and the unused `angular-css` dropped; the theme's Google Fonts import removed
- Web admin runs AngularJS in `ng-csp` mode and sends a restrictive `Content-Security-Policy` (`default-src 'self'`, inline styles and `data:` images allowed, no inline or eval'd scripts)
- Web admin fixes found while upgrading: error toasts no longer fail on a response that is not JSON, auto-refresh no longer reloads a page that was left (it requested a just-deleted trigger), and pause/resume/delete toasts name the trigger they acted on
- Build copies `webadmin/vendor/` without resource filtering, so fonts and scripts reach the jar unchanged
- API loads no class by a name the caller sent unless it is a job: `GET {api-uri}/jobs?instanceClass=` matches the name against the scheduler's job classes and registered job classes without loading it (unknown names `400`, previously a `NullPointerException` for a class without `@JobSpec`), and `PUT {api-uri}/create` loads the class without initialising it and refuses anything that does not extend `Job` with `400`
- New setting `quartz-plus.api.create-enabled` (default `true`): when `false`, `PUT {api-uri}/create` is answered `404`
- Execution log shows the job's own exception (class and message) instead of Spring's "Retry policy ... exhausted" wrapper; exceptions from earlier retry attempts are kept as suppressed exceptions in the stack trace (`onFailure` still receives the retry exception, as before)
- A job without retry settings runs once when it fails, as documented (`0` means no retries); in 1.0.2 it was retried once and so ran twice, because Spring Framework 7's `FixedBackOff` counts retries, not runs
- Web admin builds no HTML from data: the `shorten` filter returns plain text, the log details and cluster nodes pages show it with escaping bindings and the full text as a tooltip, nothing is marked trusted with `$sce`, and the execute-job dialog writes and reads names with `.text()`; an error message or node name containing HTML is shown literally instead of running as script
- Web admin works behind a host with Spring Security's CSRF protection: `index.html` is rendered per request with the `_csrf` and `_csrf_header` meta tags when the request carries a CSRF token, and the UI sends that token with every pause, resume, run-now and remove-trigger request; without Spring Security nothing changes
- Spring Security (`spring-security-web`) added as an optional dependency, only used when on the class path
- Web admin starts AngularJS only after the API address has loaded, so the first jobs request no longer goes to a wrong URL (with missing files now answered `404`, that request failed and left "execute now" without its handler)
- Web admin filter serves only files that exist under `webadmin/` in the jar: `..`, backslashes, encoded characters, missing files and unknown file types are answered `404` (previously an empty `200`), and the URI prefix is removed only at the start
- Web admin responses carry `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY` and `Content-Security-Policy: frame-ancestors 'none'`, `index.html` also `Cache-Control: no-store`; new setting `quartz-plus.web-admin.security-headers` (default `true`) turns the security headers off
- Web admin filter knows the content types of web fonts and SVG, ready for bundled front-end libraries
