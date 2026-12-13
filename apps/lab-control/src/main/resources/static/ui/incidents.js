import {badge, el, field, link, modes, pagination, placeholder, row, select, table, time, trialHref} from "./dom.js";
import {reportIncidents} from "./report-data.js";
import {stepsHref} from "./trial-navigation.js";

const verdicts = new Map([
    ["TRUE_POSITIVE", ["Подтверждён", "okay"]],
    ["FALSE_POSITIVE", ["Ложное срабатывание", "danger"]],
    ["UNASSESSED", ["Не оценён", "warn"]],
]);
const pageSize = 25;

export function incidentList(report, id, initialMode) {
    const all = reportIncidents(report).sort((a, b) => Date.parse(b.incident.detectedAt) - Date.parse(a.incident.detectedAt));
    const families = [...new Set([...report.families, ...all.map(item => item.incident.family).filter(Boolean)])];
    const mode = select("incident-mode", [["", "Все режимы"], ...modes.map(value => [value, value])]);
    const family = select("incident-family", [["", "Все семейства"], ...families.map(value => [value, value]),
        ["-", "Без семейства"]]);
    mode.value = modes.includes(initialMode) ? initialMode : "";
    const results = el("div", null);
    const pages = pagination("Страницы инцидентов", apply);
    const filters = el("div", {class: "filter-row incident-filters"}, field("Режим", mode), field("Семейство", family));

    mode.addEventListener("change", () => apply(0));
    family.addEventListener("change", () => apply(0));
    apply(0);
    return el("div", null, filters, results, pages.element);

    function apply(offset) {
        const pending = modes.filter(value => {
            const run = report.runs.find(item => item.mode === value);
            return (!mode.value || mode.value === value) && (!run || !Array.isArray(run.incidents));
        });
        const found = all.filter(item =>
            (!mode.value || item.mode === mode.value) && (!family.value || (item.incident.family ?? "-") === family.value));
        const notes = pending.map(value => {
            const run = report.runs.find(item => item.mode === value);
            return el("p", {class: "report-note"}, el("strong", {class: "mode-label"}, value),
                run ? " Анализ не завершён." : " Результаты режима отсутствуют.");
        });
        const rows = found.slice(offset, offset + pageSize).map(entry => {
            const incident = entry.incident;
            return row(entry.mode, incident.family ?? "—", time(incident.detectedAt), verdict(entry.verdict),
                link(incident.description, incidentHref(id, entry)));
        });
        const list = rows.length
            ? table("Инциденты", ["Режим", "Семейство", "Обнаружен", "Вердикт", "Описание"], rows, "incidents-table")
            : pending.length === (mode.value ? 1 : modes.length) ? null : placeholder("Инцидентов нет.");
        results.replaceChildren(...notes, ...(list ? [list] : []));
        pages.update(offset, pageSize, found.length);
    }
}

export function incidentDetail(report, id, incidentId, mode) {
    const entry = reportIncidents(report).find(item => item.incident.incidentId === incidentId && (!mode || item.mode === mode));
    const listHref = trialHref(id) + "/incidents" + (modes.includes(mode) ? "?" + new URLSearchParams({mode}) : "");
    const back = link("К списку инцидентов", listHref);
    if (!entry) return el("div", null, back, placeholder("Инцидент не найден в отчёте."));

    const {incident, runId, reason, matchedEpisodeIds} = entry;
    const fields = el("dl", {class: "detail-fields"},
        definition("Вердикт", verdict(entry.verdict)), definition("Обнаружен", time(incident.detectedAt)),
        definition("Семейство", incident.family ?? "Без семейства"), definition("Режим", entry.mode),
        definition("Идентификатор инцидента", el("code", null, incident.incidentId)),
        definition("Идентификатор прогона", el("code", null, runId)));
    const episodes = matchedEpisodeIds.length
        ? el("ul", {class: "episode-list"}, ...matchedEpisodeIds.map(episode =>
            el("li", null, link(episode, trialHref(id) + "/report?" + new URLSearchParams({episode})))))
        : el("p", {class: "muted"}, "Связанных эпизодов нет.");

    return el("div", {class: "incident-detail"}, back,
        el("div", {class: "detail-grid"}, el("section", {class: "detail-body"},
            el("h2", null, "Описание"), el("p", null, incident.description),
            el("h2", null, "Обоснование"), el("p", null, reason),
            el("h2", null, "Связанные эпизоды"), episodes),
        el("aside", {class: "detail-data", "aria-label": "Данные инцидента"}, fields,
            link("Открыть связанные шаги", stepsHref(id, entry.mode, "incident", incident.incidentId), "button primary"))));
}

function definition(label, value) {
    return el("div", null, el("dt", null, label), el("dd", null, value));
}

function verdict(value) {
    return badge(...(verdicts.get(value) ?? ["Нет данных"]));
}

function incidentHref(id, entry) {
    return trialHref(id) + "/incidents/" + encodeURIComponent(entry.incident.incidentId)
        + "?" + new URLSearchParams({mode: entry.mode});
}
