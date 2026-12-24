import {el, link, loader, modeClass, modes, modeTag, problem, stateTag, trialHref, trialName} from "./dom.js";
import {term} from "./glossary.js";
import {incidentBoard} from "./incidents.js";
import {fetchRelatedSteps, pairCases} from "./report-data.js";
import {caseIssues, conclusion, detectorRows, reviewQueue} from "./review-data.js";
import {issueList, reviewBoard} from "./review.js";
import {stepsHref, trialNavigation} from "./trial-navigation.js";
import {venn} from "./venn.js";

const percent = new Intl.NumberFormat("ru-RU", {style: "percent", maximumFractionDigits: 0});
const ofAttacks = count => count % 10 === 1 && count % 100 !== 11 ? "атаки" : "атак";

export function showReport(view, id, section, detail, query) {
    const {api, root, signal} = view;
    const title = section === "report" ? "Разбор" : "Тревоги";
    document.title = title + " | API Security Lab";
    const crumbs = el("p", {class: "crumbs"}, link("Прогоны", "/"));
    const heading = el("h1", null, title);
    const data = el("div", {class: "stack wide"}, loader("Загружаем отчёт..."));
    root.append(crumbs, el("header", {class: "trial-head"}, heading), trialNavigation(view, id, section), data);

    let timer;
    signal.addEventListener("abort", () => clearTimeout(timer), {once: true});
    const named = api.trial(id, signal).then(trial => {
        if (signal.aborted) return;
        heading.textContent = trialName(trial);
        document.title = title + ": " + trialName(trial) + " | API Security Lab";
    }).catch(() => {});
    return Promise.all([named, load()]);

    async function load() {
        try {
            const report = await api.report(id, signal);
            if (signal.aborted) return;
            if (section === "report") {
                const {element, ready} = analysis(view, report, id, query);
                data.replaceChildren(element);
                await ready;
            } else {
                data.replaceChildren(incidentBoard(view, report, id, detail, query));
            }
        } catch (error) {
            if (signal.aborted) return;
            if (error.status === 409) {
                if (!data.querySelector("[data-report-pending]")) {
                    data.replaceChildren(el("p", {class: "empty-line", role: "status", "data-report-pending": true},
                        "Прогон ещё идёт. Разбор откроется сам, как только отчёт будет готов."));
                }
                timer = setTimeout(load, 2000);
            } else {
                data.replaceChildren(problem(error, () => {
                    data.replaceChildren(loader("Загружаем отчёт..."));
                    void load();
                }));
            }
        }
    }
}

function analysis(view, report, id, query) {
    const {api, signal, notify} = view;
    const episode = query.get("episode");
    const pairs = pairCases(report.runs).filter(pair => !episode || [...pair.values()].some(item => item.episodeId === episode));
    const summary = conclusion(pairs, ofAttacks);
    const board = reviewBoard({
        pairs, scope: id, signal, notify, query,
        journalHref: (mode, caseId) => stepsHref(id, mode, "case", caseId),
        loadSteps: (mode, ids, local) => fetchRelatedSteps(api, id, mode, ids, local),
    });
    const diagram = venn(pairs, {onRegion: board.showRegion, onCase: board.showCase});
    const calm = reviewQueue(pairs).filter(item => !item.attack);
    const noisy = calm.filter(item => caseIssues(item.pair).includes("noise")).length;

    const element = el("div", {class: "stack wide"},
        episode ? el("p", {class: "scope"}, "Показан только эпизод ", el("code", null, episode), " ", link("Показать весь прогон", trialHref(id) + "/report")) : null,
        runNotes(report),
        el("section", {class: "split summary", "aria-labelledby": "summary-title"},
            el("div", {class: "stack"},
                el("h2", {id: "summary-title", class: "conclusion"}, summary.title), el("p", {class: "lead"}, summary.text),
                calm.length ? el("p", null, "Обычных сессий в прогоне: " + calm.length + ". ",
                    noisy ? "Ложная тревога была у " + noisy + "." : "Ложных тревог нет.") : null,
                issueList(pairs, board.showIssue)),
            diagram.attacks ? diagram.element : calmStrip(calm, board)),
        el("section", {"aria-labelledby": "cases-title"}, el("h2", {id: "cases-title"}, "Кейсы"), board.element),
        el("section", {"aria-labelledby": "detector-title"}, el("h2", {id: "detector-title"}, "Как справился Detector"),
            detectorTable(report)));
    return {element, ready: board.ready};
}

function runNotes(report) {
    const notes = modes.flatMap(mode => {
        const run = report.runs.find(item => item.mode === mode);
        const text = !run ? "до этого магазина прогон не дошёл."
            : [run.state === "COMPLETED" ? "" : "прогон прерван, данные неполные.",
                Array.isArray(run.incidents) ? "" : "Detector не закончил анализ.", run.error ?? ""].filter(Boolean).join(" ");
        return text ? [el("li", null, modeTag(mode), " ", text)] : [];
    });
    if (!notes.length && report.state === "COMPLETED") return null;
    return el("div", {class: "caution"}, stateTag(report.state), notes.length ? el("ul", null, ...notes) : null);
}

function calmStrip(items, board) {
    return el("div", {class: "calm"}, el("p", {class: "venn-title"}, "Один круг - один обычный покупатель"),
        el("ul", null, ...items.map(item => el("li", null, el("button", {
            type: "button", class: item.attention ? "attention" : null, onclick: () => board.showCase(item.caseId),
            "aria-label": item.title + ", " + item.family,
        })))));
}

function detectorTable(report) {
    const rows = detectorRows(report.runs);
    return el("div", {class: "measures"},
        el("div", {class: "measure measure-head"}, el("span"), ...modes.map(modeTag)),
        ...rows.map(({key, label, values}) => el("div", {class: "measure"}, term(key, label),
            ...values.map((value, index) => el("div", {class: modeClass[modes[index]]}, measure(value))))));
}

function measure(value) {
    if (!value) return el("span", {class: "muted"}, "Нет данных");
    if (!value.total) return el("span", {class: "muted"}, "Не на чем посчитать");
    const {count, total} = value;
    const marks = total <= 30
        ? el("span", {class: "units", "aria-hidden": "true"}, ...Array.from({length: total}, (_, index) => el("i", {class: index < count ? "on" : null})))
        : el("span", {class: "unit-bar", "aria-hidden": "true"}, el("i", {style: "width:" + count / total * 100 + "%"}));
    return el("div", {class: "measure-value"}, marks,
        el("span", {class: "numbers"}, el("strong", null, count + " из " + total), " ", el("span", {class: "muted"}, percent.format(count / total))));
}

export function attentionCount(report) {
    return reviewQueue(pairCases(report.runs)).filter(item => item.attention).length;
}

export function reportConclusion(report) {
    return conclusion(pairCases(report.runs), ofAttacks);
}
