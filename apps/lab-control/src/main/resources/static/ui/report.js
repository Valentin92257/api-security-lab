import {el, hint, link, modes, placeholder, problem, row, stateBadge, table, trialHref, trialName} from "./dom.js";
import {detectorBadge, effectBadge, gatewayBadge} from "./case-badges.js";
import {attackEffect, pairCases, runMetrics} from "./report-data.js";
import {reportInsights} from "./report-insights.js";
import {incidentDetail, incidentList} from "./incidents.js";
import {stepsHref, trialNavigation} from "./trial-navigation.js";

const percent = new Intl.NumberFormat("ru-RU", {style: "percent", maximumFractionDigits: 1});
const metricNames = [
    ["ASR", "Доля кейсов с эффектом", "asr",
        "Доля атакующих кейсов, в которых атака дала эффект. Считается по кейсам с подтверждённым эффектом.",
        "В VULNERABLE доля обычно высокая, в PROTECTED - низкая: так виден эффект защиты."],
    ["Precision", "Точность обнаружения", "precision",
        "Из всех инцидентов, которые поднял детектор, какая доля пришлась на настоящие атаки.",
        "Низкая точность - детектор шумит на обычных запросах."],
    ["Recall", "Полнота обнаружения", "recall",
        "Какую долю атак детектор заметил. Считается по эпизодам атак.",
        "Низкая полнота - часть атак прошла незамеченной."],
    ["FPR", "Доля ложных срабатываний", "fpr",
        "Как часто детектор срабатывал на обычных запросах. Считается по эпизодам без атаки.",
        "Чем меньше, тем лучше."],
];
const incompleteRows = [
    ["Неполные кейсы", "incompleteCases",
        "Кейсы, по которым нет подтверждённого эффекта или вердикта детектора.",
        "Такие кейсы не попадают в ASR."],
    ["Неполные эпизоды", "incompleteEpisodes",
        "Эпизоды без оценки детектора.",
        "Такие эпизоды не попадают в Precision, Recall и FPR."],
];

export function showReport(view, id, section, detail, query) {
    const {api, root, signal} = view;
    const title = section === "report" ? "Сравнение режимов" : detail ? "Инцидент" : "Инциденты";
    document.title = title + " | API Security Lab";
    const breadcrumb = el("div", {class: "breadcrumb"}, link("История", "/"), " / ", link(id, trialHref(id)));
    const data = el("div", null);
    root.append(breadcrumb, el("h1", {class: "page-title"}, title),
        trialNavigation(view, id, section), data);

    let timer;
    signal.addEventListener("abort", () => clearTimeout(timer), {once: true});
    api.trial(id, signal).then(trial => {
        if (!signal.aborted) breadcrumb.replaceChildren(link("История", "/"), " / ", link(trialName(trial), trialHref(id)));
    }).catch(() => {});

    data.append(placeholder("Загружаем отчёт…", true));
    void load();

    async function load() {
        try {
            const report = await api.report(id, signal);
            if (signal.aborted) return;
            if (section === "report") data.replaceChildren(comparison(report, id, query));
            else if (detail) data.replaceChildren(incidentDetail(report, id, detail, query.get("mode")));
            else data.replaceChildren(incidentList(report, id, query.get("mode")));
        } catch (error) {
            if (signal.aborted) return;
            if (error.status === 409) {
                if (!data.querySelector("[data-report-pending]")) {
                    data.replaceChildren(el("p", {class: "state", role: "status", "data-report-pending": ""}, "Отчёт ещё формируется."));
                }
                timer = setTimeout(load, 2000);
            } else {
                data.replaceChildren(problem(error, () => {
                    data.replaceChildren(placeholder("Загружаем отчёт…", true));
                    void load();
                }));
            }
        }
    }
}

function comparison(report, id, query) {
    const runs = modes.map(mode => report.runs.find(run => run.mode === mode));
    const metrics = runs.map(run => run ? runMetrics(run) : null);
    const episode = query.get("episode");
    const pairs = pairCases(report.runs).filter(pair => !episode || [...pair.values()].some(item => item.episodeId === episode));

    return el("div", {class: "report-content"},
        report.state === "COMPLETED" ? null
            : el("div", {class: "report-note"}, stateBadge(report.state), " Доступна часть результатов."),
        el("div", {class: "report-overview"},
            el("section", {"aria-labelledby": "effect-title"}, el("h2", {id: "effect-title"}, "Эффект по семействам"),
                effectChart(report.families, runs)),
            el("section", {"aria-labelledby": "metrics-title"}, el("h2", {id: "metrics-title"}, "Сводка по режимам"),
                table("Сводка по режимам", ["Показатель", ...modes],
                    [...metricNames.map(([code, label, name, ...text]) => row(
                        el("span", {class: "metric-name"}, code, hint(label, ...text)), ...metrics.map(item => metricValue(item?.[name])))),
                    ...incompleteRows.map(([label, name, ...text]) => row(
                        el("span", {class: "metric-name"}, label, hint(label, ...text)), ...metrics.map(item => item?.[name] ?? "Нет данных")))],
                    "metrics-table"))),
        el("div", {class: "run-notes"}, ...modes.map((mode, i) => runNote(mode, runs[i]))),
        reportInsights(report.runs, report.families, episode),
        el("section", {class: "section", "aria-labelledby": "cases-title"}, el("h2", {id: "cases-title"}, "Кейсы"),
            episode ? el("p", {class: "scope-line"}, "Эпизод ", el("code", null, episode), " ", link("Все кейсы", trialHref(id) + "/report")) : null,
            pairs.length ? comparisonTable(pairs, id) : placeholder(episode ? "Кейсы этого эпизода отсутствуют." : "В отчёте пока нет кейсов.")));
}

function metricValue(value) {
    if (!value) return el("span", {class: "muted"}, "Нет данных");
    if (!value.total) return el("span", {class: "muted"}, "N/A");
    return el("span", {class: "numbers"}, percent.format(value.count / value.total),
        el("small", {class: "metric-fraction"}, value.count + " / " + value.total));
}

function effectChart(families, runs) {
    return el("div", {class: "effect-chart"}, ...families.map(family =>
        el("div", {class: "chart-group"}, el("h3", null, family), ...modes.map((mode, i) => {
            const ratio = runs[i] ? attackEffect(runs[i].cases.filter(item => item.family === family)) : null;
            return el("div", {class: "chart-row " + mode.toLowerCase()}, el("span", {class: "mode-label"}, mode),
                ratio?.total ? el("meter", {min: "0", max: "1", value: ratio.count / ratio.total,
                    "aria-label": mode + ", " + family}) : el("span", {class: "chart-empty", "aria-hidden": "true"}),
                metricValue(ratio));
        }))));
}

function runNote(mode, run) {
    const content = !run ? "Результаты режима отсутствуют."
        : [run.state === "COMPLETED" ? "" : "Данные прогона неполные.",
            Array.isArray(run.incidents) ? "" : "Анализ инцидентов не завершён.", run.error ?? ""].filter(Boolean).join(" ");
    return content ? el("p", {class: "run-note " + mode.toLowerCase()}, el("strong", {class: "mode-label"}, mode), " ", content) : null;
}

function comparisonTable(pairs, id) {
    const fields = ["Эффект", "Gateway", "Detector", "Причина и шаги"];
    const head = el("thead", null,
        el("tr", null, el("th", {scope: "col", rowspan: "2"}, "Кейс и эпизод"),
            ...modes.map(mode => el("th", {scope: "colgroup", colspan: fields.length, class: mode.toLowerCase()}, mode))),
        el("tr", null, ...modes.flatMap(() => fields.map(name => el("th", {scope: "col"}, name)))));
    const groups = [el("colgroup"), ...modes.map(() => el("colgroup", {span: fields.length}))];
    const body = pairs.map(pair => {
        const first = pair.get(modes[0]) ?? pair.get(modes[1]);
        const episodes = [...new Set([...pair.values()].map(item => item.episodeId))];
        const values = modes.flatMap(mode => {
            const item = pair.get(mode);
            if (!item) return [el("td", {colspan: fields.length, class: "muted"}, "Результат кейса отсутствует")];
            return [
                el("td", null, effectBadge(item.effect)),
                el("td", null, gatewayBadge(item.gatewayDecision)),
                el("td", null, detectorBadge(item.detection)),
                el("td", null, el("p", null, item.reason),
                    item.requestIds.length ? link("Открыть шаги", stepsHref(id, mode, "case", item.caseId)) : null),
            ];
        });
        return el("tr", null, el("th", {scope: "row"}, el("code", null, first.caseId),
            el("div", {class: "case-meta"}, first.family + " / " + (first.label === "ATTACK" ? "Атака" : "Обычный трафик")),
            el("div", {class: "case-meta"}, episodes.join(", "))), ...values);
    });

    return el("div", {class: "table-scroll", tabindex: "0", role: "region", "aria-label": "Таблица сравнения"},
        el("table", {class: "comparison-table", "aria-label": "Таблица сравнения"}, ...groups, head, el("tbody", null, ...body)));
}
