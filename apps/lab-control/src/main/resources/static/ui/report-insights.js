import {el, placeholder, modes} from "./dom.js";
import {lessonNames} from "./learning-data.js";
import {effectTransitions, pairCases, runMetrics} from "./report-data.js";

const lines = [
    ["vulnerableOnly", "Только в VULNERABLE", "baseline"],
    ["both", "В обоих режимах", "both"],
    ["protectedOnly", "Только в PROTECTED", "protected-only"],
    ["absent", "Ни в одном режиме", "absent"],
];

export function reportInsights(runs, families, episode, onSelect) {
    const pairs = pairCases(runs).filter(pair =>
        !episode || [...pair.values()].some(item => item.episodeId === episode));
    const available = episode
        ? [...new Set(pairs.flatMap(pair => [...pair.values()].map(item => item.family)))]
        : families;
    const fields = available.map(family => {
        const input = el("input", {type: "checkbox", value: family, checked: ""});
        return [input, el("label", {class: "insight-option"}, input, lessonNames.get(family) ?? family)];
    });
    const selector = fields.length > 1
        ? el("fieldset", {class: "insight-select"}, el("legend", null, "Семейства для сравнения"),
            el("div", {class: "insight-options"}, ...fields.map(([, label]) => label)))
        : null;
    const summary = el("p", {class: "insight-summary", role: "status"});
    const body = el("div", {class: "insight-results"});
    const section = el("section", {class: "insights", "aria-labelledby": "insights-title"},
        el("h2", {id: "insights-title"}, "Эффект в двух режимах"), selector, summary, body);

    selector?.addEventListener("change", update);
    update();
    return section;

    function update() {
        const selected = new Set(fields.filter(([input]) => input.checked).map(([input]) => input.value));
        onSelect?.(selected);
        if (!selected.size) {
            summary.textContent = "";
            body.replaceChildren(placeholder(fields.length ? "Выберите хотя бы одно семейство." : "В отчёте пока нет кейсов для разбора."));
            return;
        }

        const results = effectTransitions(pairs.filter(pair =>
            [...pair.values()].some(item => selected.has(item.family))));
        const {groups, comparable, incomplete, passedWithoutEffect, detectedWithoutEffect} = results;
        const baseline = baselineFinding(runs, selected, episode);
        summary.textContent = "Сопоставлено кейсов безопасности " + comparable + ". Неполных кейсов " + incomplete + ".";
        if (!comparable) {
            const message = incomplete
                ? "Для сравнения нужен установленный эффект одного и того же кейса в обоих режимах."
                : "В выбранных семействах нет кейсов безопасности.";
            body.replaceChildren(placeholder(message), ...(baseline ? [baseline] : []));
            return;
        }

        const chart = el("ul", {class: "transition-chart", "aria-label": "Где наблюдался эффект"},
            ...lines.map(([key, label, tone]) => {
                const ids = groups[key];
                return el("li", {class: "transition-row " + tone},
                    el("div", {class: "transition-label"}, el("span", null, label),
                        el("span", {class: "numbers"}, ids.length + " / " + comparable)),
                    el("meter", {min: 0, max: comparable, value: ids.length, "aria-label": label}),
                    ids.length ? el("p", {class: "transition-evidence"},
                        "Кейсы ", ids.slice(0, 3).join(", "), ids.length > 3 ? " и ещё " + (ids.length - 3) : "") : null);
            }));

        const notes = el("div", {class: "insight-notes"},
            el("h3", null, "Что видно в защищённом режиме"),
            el("dl", null,
                el("div", null, el("dt", null, "Gateway пропустил запрос, эффекта нет"),
                    el("dd", null, passedWithoutEffect)),
                el("div", null, el("dt", null, "Detector обнаружил эпизод, эффекта нет"),
                    el("dd", null, detectedWithoutEffect))),
            el("p", null, "Это количество кейсов с подтверждённым отсутствием эффекта и указанным сигналом. Один кейс может учитываться в обеих строках."));

        body.replaceChildren(chart, notes, ...(baseline ? [baseline] : []));
    }
}

function baselineFinding(runs, families, episode) {
    const rows = modes.map(mode => {
        const run = runs.find(candidate => candidate.mode === mode);
        const cases = run?.cases.filter(item =>
            item.label === "BENIGN" && families.has(item.family) && (!episode || item.episodeId === episode)) ?? [];
        const rate = cases.length ? runMetrics({...run, cases}).fpr : null;
        return {mode, rate, hasCases: cases.length > 0};
    });

    if (!rows.some(item => item.hasCases)) return null;
    return el("div", {class: "insight-notes insight-baseline"},
        el("h3", null, "Ложные срабатывания на обычном трафике"),
        el("dl", null, ...rows.map(({mode, rate}) => el("div", null, el("dt", null, mode),
            el("dd", null, rate?.total ? rate.count + " / " + rate.total : "Нет оценённых эпизодов")))),
        el("p", null, "Доля считается по обычным эпизодам с установленным выводом Detector. Неполные наблюдения исключены."));
}
