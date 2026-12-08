import {html, useState} from '../lib.js';
import {api} from '../api.js';
import {baseOptions, ChartView} from '../charts.js';
import {useApi} from '../data.js';
import {formatDateTime, formatDuration, formatNumber, fromNow} from '../format.js';
import {navigate, triggerHref} from '../router.js';
import {Card, Empty, Icon, PageHeader, Pending} from '../ui.js';

// how far the graph reaches back and ahead of now
const WINDOWS = [
    ['1h', '1 h', 3600 * 1000],
    ['6h', '6 h', 6 * 3600 * 1000],
    ['24h', '24 h', 24 * 3600 * 1000]
];
// the API's limit: a busier window shows only its latest runs
const RUN_LIMIT = 1000;
// the one-off triggers Quartz creates for "Run now" are named MT_... in the default group
const isRunNow = (group, name) => group === 'DEFAULT' && name.startsWith('MT_');
// row labels are cut to this many characters, fewer on a narrow chart
const LABEL_LENGTH = 34;
const LABEL_PIXELS_PER_CHARACTER = 18;

const pad = (value) => String(value).padStart(2, '0');
const clock = (ms) => {
    const d = new Date(ms);
    return pad(d.getHours()) + ':' + pad(d.getMinutes());
};
const shorten = (text, length) => text.length > length ? text.substring(0, length - 1) + '…' : text;
const triggerKey = (group, name) => group + '\u0000' + name;

// one row per trigger, in the API's order; runs of a trigger that is no longer scheduled, or of "Run now", get rows
// of their own after them. Rows with nothing in the window are left out, unless the trigger is paused or in ERROR.
function buildRows({runs, schedule}) {
    const rows = new Map();
    schedule.filter((entry) => !isRunNow(entry.triggerGroup, entry.triggerName)).forEach((entry) => rows.set(triggerKey(entry.triggerGroup, entry.triggerName), {
        entry,
        runs: [],
        lines: [entry.jobGroup + '.' + entry.jobName,
            entry.triggerName + (entry.state === 'NORMAL' ? '' : ' · ' + entry.state.toLowerCase())],
        dimmed: entry.state !== 'NORMAL' && entry.state !== 'BLOCKED'
    }));
    const others = new Map();
    runs.forEach((run) => {
        const row = rows.get(triggerKey(run.groupName, run.triggerName));
        if (row) {
            row.runs.push(run);
            return;
        }
        const manual = isRunNow(run.groupName, run.triggerName);
        const key = manual ? 'manual\u0000' + run.jobName : 'gone\u0000' + triggerKey(run.groupName, run.triggerName);
        if (!others.has(key)) {
            others.set(key, {
                runs: [],
                lines: [run.jobName, manual ? 'Run now' : run.triggerName + ' · no longer scheduled'],
                dimmed: !manual
            });
        }
        others.get(key).runs.push(run);
    });
    const shown = [...rows.entries()].filter(([, row]) => row.runs.length || row.entry.fireTimes.length
        || row.entry.state === 'PAUSED' || row.entry.state === 'ERROR');
    const extra = [...others.entries()].sort(([a], [b]) => a.localeCompare(b));
    return {rows: [...shown, ...extra].map(([key, row]) => ({key, ...row})), idle: rows.size - shown.length};
}

// diagonal stripes, for a trigger that fires too often to draw each fire
function stripes(color) {
    const canvas = document.createElement('canvas');
    canvas.width = 6;
    canvas.height = 6;
    const ctx = canvas.getContext('2d');
    ctx.strokeStyle = color;
    ctx.lineWidth = 1.5;
    ctx.beginPath();
    [[-1, 1, 1, -1], [0, 6, 6, 0], [5, 7, 7, 5]].forEach(([x1, y1, x2, y2]) => {
        ctx.moveTo(x1, y1);
        ctx.lineTo(x2, y2);
    });
    ctx.stroke();
    return ctx.createPattern(canvas, 'repeat');
}

// a line at "now", with the part ahead of it shaded
function nowLine(now, colors) {
    return {
        id: 'nowLine',
        beforeDatasetsDraw(chart) {
            const {ctx, chartArea, scales} = chart;
            const x = scales.x.getPixelForValue(now);
            ctx.save();
            ctx.globalAlpha = 0.06;
            ctx.fillStyle = colors.info;
            ctx.fillRect(x, chartArea.top, chartArea.right - x, chartArea.bottom - chartArea.top);
            ctx.restore();
        },
        afterDatasetsDraw(chart) {
            const {ctx, chartArea, scales} = chart;
            const x = scales.x.getPixelForValue(now);
            ctx.save();
            ctx.strokeStyle = colors.warn;
            ctx.lineWidth = 2;
            ctx.beginPath();
            ctx.moveTo(x, chartArea.top);
            ctx.lineTo(x, chartArea.bottom);
            ctx.stroke();
            ctx.fillStyle = colors.warn;
            ctx.font = '600 11px ' + colors.font;
            ctx.textAlign = 'center';
            ctx.fillText('now', x, chartArea.top - 4);
            ctx.restore();
        }
    };
}

function scheduleChart(span) {
    return ({rows, from, to, now}, colors) => {
        const options = baseOptions(colors);
        options.indexAxis = 'y';
        options.layout = {padding: {top: 14}};
        options.scales.x = {
            ...options.scales.x,
            type: 'linear',
            min: from,
            max: to,
            grid: {color: colors.border},
            ticks: {...options.scales.x.ticks, callback: (value) => clock(value)},
            // ticks on whole steps of the browser's clock (every 20 min, 2 h or 8 h) rather than at from + n steps
            afterBuildTicks: (scale) => {
                const step = span[2] / 3;
                const offset = new Date(from).getTimezoneOffset() * 60 * 1000;
                const ticks = [];
                for (let value = Math.ceil((from - offset) / step) * step + offset; value <= to; value += step) {
                    ticks.push({value});
                }
                scale.ticks = ticks;
            }
        };
        options.scales.y = {
            type: 'category',
            labels: rows.map((row) => row.key),
            grid: {display: false},
            border: {color: colors.border},
            ticks: {
                autoSkip: false,
                callback(value, index) {
                    const length = Math.max(16, Math.min(LABEL_LENGTH, Math.floor(this.chart.width / LABEL_PIXELS_PER_CHARACTER)));
                    return rows[index].lines.map((line) => shorten(line, length));
                },
                color: (context) => rows[context.index] && rows[context.index].dimmed ? colors.muted : colors.text,
                font: {family: colors.font}
            }
        };
        options.plugins.tooltip.callbacks = {
            title: (items) => rows.find((row) => row.key === items[0].raw.y).lines.join(' · '),
            label: (item) => {
                const {run, planned, many} = item.raw;
                if (run) {
                    return (run.success ? 'Success' : 'Failure') + ' · ' + formatDuration(run.duration)
                        + ' · finished ' + formatDateTime(run.createTime);
                }
                if (many) {
                    return 'More than ' + formatNumber(many.fireTimes.length) + ' planned fires, the first '
                        + formatDateTime(many.fireTimes[0]);
                }
                return 'Planned ' + formatDateTime(planned) + ' (' + fromNow(planned, now) + ')';
            }
        };
        options.onClick = (event, elements, chart) => {
            if (elements.length) {
                const {datasetIndex, index} = elements[0];
                const point = chart.data.datasets[datasetIndex].data[index];
                navigate(point.run ? '#/log/' + encodeURIComponent(point.run.id)
                    : triggerHref(point.entry.triggerGroup, point.entry.triggerName));
            }
        };
        options.onHover = (event, elements) => {
            event.native.target.style.cursor = elements.length ? 'pointer' : 'default';
        };

        const runBars = (success) => rows.flatMap((row) => row.runs.filter((run) => !!run.success === success).map((run) => {
            const end = new Date(run.createTime).getTime();
            return {x: [end - (run.duration || 0), end], y: row.key, run};
        }));
        const scheduled = rows.filter((row) => row.entry);
        const planned = scheduled.filter((row) => !row.entry.more).flatMap((row) => row.entry.fireTimes.map((time) => {
            const at = new Date(time).getTime();
            return {x: [at, at], y: row.key, planned: time, entry: row.entry};
        }));
        const bands = scheduled.filter((row) => row.entry.more).map((row) => {
            const final = row.entry.finalFireTime ? new Date(row.entry.finalFireTime).getTime() : to;
            return {x: [new Date(row.entry.fireTimes[0]).getTime(), Math.min(final, to)], y: row.key, many: row.entry, entry: row.entry};
        });
        const dataset = (label, data, style) => ({
            label,
            data,
            borderRadius: 2,
            borderSkipped: false,
            minBarLength: 4,
            barPercentage: 0.6,
            categoryPercentage: 0.9,
            grouped: false,
            ...style
        });
        return {
            type: 'bar',
            data: {
                datasets: [
                    dataset('Success', runBars(true), {backgroundColor: colors.accent}),
                    dataset('Failure', runBars(false), {backgroundColor: colors.fail}),
                    dataset('Planned', planned, {backgroundColor: 'transparent', borderColor: colors.info, borderWidth: 1.5, minBarLength: 7}),
                    dataset('Planned, too many to draw each', bands, {backgroundColor: stripes(colors.info), borderColor: colors.info, borderWidth: 1})
                ].filter((set) => set.data.length)
            },
            options,
            plugins: [nowLine(now, colors)]
        };
    };
}

/**
 * The runs that finished in the last hours and the fires planned for as many hours ahead, one row per trigger, with
 * a line at now. A click on a run opens its log; on a planned fire, its trigger.
 */
export function SchedulePage() {
    const [windowKey, setWindowKey] = useState('6h');
    const span = WINDOWS.find(([key]) => key === windowKey);
    const {data, error, reload} = useApi(() => {
        const now = Date.now();
        const from = now - span[2];
        const to = now + span[2];
        return Promise.all([
            api.get('/log/timeline', {from: new Date(from).toISOString(), to: new Date(now).toISOString(), limit: RUN_LIMIT}),
            api.get('/schedule', {from: new Date(now).toISOString(), to: new Date(to).toISOString()})
        ]).then(([runs, schedule]) => ({...buildRows({runs, schedule}), runCount: runs.length, from, to, now}));
    }, [windowKey], {refresh: true});

    const header = html`<${PageHeader} icon="calendar-clock" title="Schedule"
        subtitle="Runs that finished before now and fires planned after it, one row per trigger"/>`;
    return html`${header}
    <${Card}>
        <div class="card-tools">
            <span class="muted small">${data && (data.runCount >= RUN_LIMIT
                ? 'The latest ' + formatNumber(RUN_LIMIT) + ' runs of the last ' + span[1]
                : formatNumber(data.runCount) + (data.runCount === 1 ? ' run' : ' runs') + ' in the last ' + span[1])
                + ' · times in the browser\'s time zone'}</span>
            <div class="seg seg-text" role="group" aria-label="Time window">
                ${WINDOWS.map(([key, label]) => html`<button type="button" key=${key} class=${windowKey === key ? 'on' : ''}
                    aria-pressed=${windowKey === key} title=${label + ' back and ' + label + ' ahead'}
                    onClick=${() => setWindowKey(key)}>${label}</button>`)}
            </div>
        </div>
        ${!data ? html`<${Pending} error=${error} onRetry=${reload}/>`
            : data.rows.length === 0 ? html`<${Empty}>Nothing ran or is planned ${span[1]} back or ahead<//>`
            : html`<${ChartView} make=${scheduleChart(span)} data=${data} height=${Math.max(170, data.rows.length * 40 + 80)}
                label=${'Runs of the last ' + span[1] + ' and fires planned for the next ' + span[1] + ', one row per trigger'}/>`}
        ${data && data.idle > 0 && html`<div class="card-links">
            <span class="muted small">${formatNumber(data.idle)} ${data.idle === 1 ? 'trigger has' : 'triggers have'} nothing in this window</span>
            <a href="#/triggers"><${Icon} name="clock"/>All triggers</a>
        </div>`}
    <//>`;
}
