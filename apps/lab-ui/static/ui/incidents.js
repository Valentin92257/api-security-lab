import {clock, el, field, fullTime, link, modeClass, modeNames, modes, modeTag, pagination, placeholder, plural, select, trialHref} from "./dom.js";
import {icon} from "./icons.js";
import {lessonNames} from "./learning-data.js";
import {reportIncidents, verdictCounts, verdictKeys} from "./report-data.js";
import {withTip} from "./tip.js";
import {stepsHref} from "./trial-navigation.js";

const verdicts = new Map([
    ["TRUE_POSITIVE", ["Настоящая атака", "bell", "Среди запросов есть хотя бы одна атака из плана прогона. Удалась ли она, смотрите в кейсе."]],
    ["FALSE_POSITIVE", ["Ложная тревога", "person", "Все запросы сделали обычные покупатели. Правило Detector сработало зря."]],
    ["UNASSESSED", ["Не удалось проверить", "question", "Часть запросов не нашлась в результатах прогона, поэтому вывода нет."]],
]);
const pageSize = 25;
const familyName = key => key ? lessonNames.get(key) ?? key : "Вид атаки не указан";
const verdictOf = entry => verdicts.get(entry.verdict) ?? ["Нет данных", "question", ""];

export function incidentBoard(view, report, id, detail, query) {
    const all = reportIncidents(report).sort((a, b) => Date.parse(a.incident.detectedAt) - Date.parse(b.incident.detectedAt));
    const pending = modes.filter(mode => !Array.isArray(report.runs.find(run => run.mode === mode)?.incidents));
    const notes = pending.map(mode => el("li", null, modeTag(mode), report.runs.some(run => run.mode === mode)
        ? " Detector не закончил анализ." : " до этого магазина прогон не дошёл."));
    const caution = notes.length ? el("div", {class: "caution"}, el("ul", null, ...notes)) : null;
    if (!all.length) {
        return el("div", {class: "stack wide"}, caution, pending.length === modes.length ? null
            : el("div", {class: "blank"}, el("h2", null, "Detector не поднял ни одной тревоги"),
                el("p", null, "Если в прогоне были атаки, проверьте в разборе, какие из них он пропустил."),
                link("Открыть разбор", trialHref(id) + "/report", "button primary")));
    }

    const requestedMode = query.get("mode");
    const same = (entry, incidentId, mode) => entry.incident.incidentId === incidentId && (!mode || entry.mode === mode);
    let selected = detail ? all.find(entry => same(entry, detail, requestedMode)) ?? null : null;
    const missing = detail && !selected;
    let page = 0;

    const families = [...new Set(all.map(entry => entry.incident.family ?? "-"))];
    const mode = select("incident-mode", [["", "Оба магазина"], ...modes.map(key => [key, modeNames[key]])]);
    const family = select("incident-family", [["", "Все виды атак"], ...families.map(key => [key, familyName(key === "-" ? null : key)])]);
    const verdict = select("incident-verdict", [["", "Любой вывод"], ...verdictKeys.map(key => [key, verdicts.get(key)[0]])]);
    if (!detail && modes.includes(requestedMode)) mode.value = requestedMode;
    const list = el("ul", {class: "queue"});
    const pages = pagination("Страницы тревог", offset => {
        page = offset;
        render();
    });
    const inspector = el("section", {class: "inspector", tabindex: "-1", "aria-label": "Тревога"});
    const dots = new Map();
    const counts = verdictCounts(all);

    for (const input of [mode, family, verdict]) input.addEventListener("change", () => {
        page = 0;
        render();
    });
    if (selected) page = Math.floor(filtered().indexOf(selected) / pageSize) * pageSize;
    const timeline = lanes();
    render();
    if (missing) inspector.replaceChildren(placeholder("Такой тревоги нет в отчёте. Выберите другую из списка."));
    else {
        selected ??= filtered()[0] ?? all[0];
        render();
        inspect();
    }

    return el("div", {class: "stack wide"}, caution,
        el("section", {class: "stack", "aria-labelledby": "alarm-title"},
            el("h2", {id: "alarm-title", class: "conclusion"}, plural(all.length, "тревога", "тревоги", "тревог")
                + ", из них ложных " + counts.FALSE_POSITIVE),
            el("p", {class: "lead"}, counts.UNASSESSED
                ? "Ещё " + counts.UNASSESSED + " проверить не удалось. Тревога говорит о подозрительной серии, а не об удавшейся атаке."
                : "Тревога говорит о подозрительной серии запросов, а не об удавшейся атаке."),
            timeline),
        el("div", {class: "filter-row"}, field("Магазин", mode), field("Вид атаки", family), field("Вывод", verdict)),
        el("div", {class: "review"}, el("div", {class: "review-side"}, list, pages.element), inspector));

    function filtered() {
        return all.filter(entry => (!mode.value || entry.mode === mode.value)
            && (!family.value || (entry.incident.family ?? "-") === family.value)
            && (!verdict.value || entry.verdict === verdict.value));
    }

    function render() {
        const found = filtered();
        list.replaceChildren(...(found.length ? found.slice(page, page + pageSize).map(entry => el("li", null, el("button", {
            type: "button", class: "queue-item" + (entry.verdict === "TRUE_POSITIVE" ? "" : " attention"),
            "aria-current": entry === selected ? "true" : null, onclick: () => choose(entry),
        }, el("span", {class: "queue-sign"}, icon(verdictOf(entry)[1])),
        el("span", {class: "queue-text"}, el("strong", null, familyName(entry.incident.family)),
            el("span", null, verdictOf(entry)[0])),
        el("span", {class: "queue-mode " + modeClass[entry.mode]}, el("span", {class: "swatch", title: modeNames[entry.mode]}),
            clock(entry.incident.detectedAt))))) : [el("li", null, placeholder("Таких тревог нет."))]));
        pages.update(page, pageSize, found.length);
        for (const [entry, dot] of dots) dot.setAttribute("aria-current", String(entry === selected));
    }

    function choose(entry) {
        selected = entry;
        const position = filtered().indexOf(entry);
        if (position >= 0) page = Math.floor(position / pageSize) * pageSize;
        const focused = list.contains(document.activeElement);
        render();
        if (focused) list.querySelector('[aria-current="true"]')?.focus({preventScroll: true});
        inspect();
        history.replaceState(history.state, "", trialHref(id) + "/incidents/" + encodeURIComponent(entry.incident.incidentId)
            + "?" + new URLSearchParams({mode: entry.mode}));
    }

    function inspect() {
        const {incident, runId, reason, matchedEpisodeIds} = selected;
        const [label, sign, meaning] = verdictOf(selected);
        inspector.replaceChildren(
            el("header", {class: "inspector-head"}, el("div", null, el("h3", null, label), el("p", {class: "muted"}, meaning)), modeTag(selected.mode)),
            el("ol", {class: "chain"},
                el("li", null, icon(sign), el("div", null, el("h4", null, "Что заметил Detector"), el("p", null, incident.description),
                    el("p", {class: "muted"}, fullTime(incident.detectedAt)))),
                el("li", null, icon("person"), el("div", null, el("h4", null, "С чем это связано"), el("p", null, reason),
                    matchedEpisodeIds?.length ? el("ul", {class: "link-list"}, ...matchedEpisodeIds.map(episode =>
                        el("li", null, link("Эпизод " + episode, trialHref(id) + "/report?" + new URLSearchParams({episode})))))
                        : el("p", {class: "muted"}, "Ни один эпизод прогона не подошёл."))),
                el("li", null, icon("gate"), el("div", null, el("h4", null, plural(incident.requestIds.length, "запрос", "запроса", "запросов")),
                    link("Посмотреть в журнале", stepsHref(id, selected.mode, "incident", incident.incidentId))))),
            el("details", {class: "fold"}, el("summary", null, "Идентификаторы"), el("dl", {class: "facts"},
                fact("Тревога", incident.incidentId), fact("Прогон", runId))));
    }

    function lanes() {
        const times = all.map(entry => Date.parse(entry.incident.detectedAt));
        const start = Math.min(...times);
        const span = Math.max(...times) - start;
        return el("div", {class: "timeline", role: "group", "aria-label": "Когда сработал Detector"}, ...modes.map(key => {
            const entries = all.filter(entry => entry.mode === key);
            return el("div", {class: "timeline-lane " + modeClass[key]}, modeTag(key), el("div", {class: "timeline-track"},
                ...entries.map((entry, index) => {
                    const moment = Date.parse(entry.incident.detectedAt);
                    const left = span ? (moment - start) / span * 100 : entries.length > 1 ? index / (entries.length - 1) * 100 : 50;
                    const dot = el("button", {type: "button", class: "timeline-dot" + (entry.verdict === "TRUE_POSITIVE" ? "" : " doubtful"),
                        style: "left:" + left.toFixed(2) + "%", "aria-label": verdictOf(entry)[0] + ", " + familyName(entry.incident.family),
                        onclick: () => choose(entry)});
                    dots.set(entry, dot);
                    return withTip(dot, () => [el("strong", null, verdictOf(entry)[0]), el("span", null, familyName(entry.incident.family)),
                        clock(entry.incident.detectedAt)]);
                })));
        }));
    }
}

function fact(label, value) {
    return el("div", null, el("dt", null, label), el("dd", null, el("code", null, value)));
}
