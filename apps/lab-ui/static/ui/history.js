import {button, el, link, loader, pagination, placeholder, plural, problem, stateTag, time, trialHref, trialName} from "./dom.js";
import {familyIcons, icon} from "./icons.js";
import {courseList, courseState} from "./learn.js";
import {lessonNames} from "./learning-data.js";
import {pairCases} from "./report-data.js";
import {attentionCount, reportConclusion} from "./report.js";
import {issueList} from "./review.js";
import {venn} from "./venn.js";

const limit = 20;

export function showHistory({api, root, signal, notify, navigate}) {
    document.title = "Прогоны | API Security Lab";
    const spotlight = el("section", {class: "split summary", "aria-label": "Последний прогон", hidden: true});
    const data = el("div");
    const count = el("span", {class: "muted numbers"});
    const reload = button("Обновить", () => load(currentOffset, true), "quiet");
    let currentOffset = 0;
    let total = 0;
    let loading = false;
    const pages = pagination("Страницы прогонов", load);
    pages.update(0, limit, 0);

    const state = courseState();
    const done = state.reduce((sum, item) => sum + item.done, 0);
    const parts = state.reduce((sum, item) => sum + item.total, 0);
    const course = el("section", {"aria-labelledby": "course-title"},
        el("div", {class: "section-head"}, el("h2", {id: "course-title"}, "Практикум"),
            el("span", {class: "muted"}, done ? "Сделано " + done + " из " + parts + " заданий" : "Пять атак, которые можно провести прямо здесь")),
        courseList());
    const runs = el("section", {"aria-labelledby": "runs-title"},
        el("div", {class: "section-head"}, el("h2", {id: "runs-title"}, "Все прогоны"), count, reload), data, pages.element);
    const waiting = loader("Загружаем прогоны...");
    root.append(el("h1", {class: "sr-only"}, "Прогоны"), waiting);
    return load(0).then(() => waiting.replaceWith(spotlight, runs, course));

    async function load(offset, manual = false) {
        if (loading || signal.aborted) return;
        loading = true;
        reload.setAttribute("aria-disabled", "true");
        data.setAttribute("aria-busy", "true");
        pages.update(offset, limit, total, true);
        try {
            const page = await api.trials(limit, offset, signal);
            const summary = offset === 0 ? await highlight(page.items) : null;
            if (signal.aborted) return;
            if (summary) {
                spotlight.classList.toggle("single", summary.length === 1);
                spotlight.replaceChildren(...summary);
                spotlight.hidden = !summary.length;
            }
            currentOffset = offset;
            total = page.total;
            count.textContent = total ? plural(total, "прогон", "прогона", "прогонов") : "";
            runs.hidden = total === 0;
            data.replaceChildren(page.items.length ? el("ul", {class: "runs"}, ...page.items.map(runRow))
                : placeholder("На этой странице прогонов нет."));
            if (manual) notify("Список обновлён");
        } catch (error) {
            if (!signal.aborted) data.replaceChildren(problem(error, () => load(offset, manual)));
        } finally {
            loading = false;
            if (!signal.aborted) {
                reload.removeAttribute("aria-disabled");
                data.removeAttribute("aria-busy");
                pages.update(offset, limit, total);
            }
        }
    }

    async function highlight(trials) {
        if (!trials.length) return welcome();
        const trial = trials.find(item => item.state === "COMPLETED");
        if (!trial) return [];
        try {
            const report = await api.report(trial.trialId, signal);
            const summary = reportConclusion(report);
            const attention = attentionCount(report);
            const href = trialHref(trial.trialId) + "/report";
            const diagram = venn(pairCases(report.runs), {
                onCase: caseId => navigate(href + "?" + new URLSearchParams({case: caseId})),
            });
            return [el("div", {class: "stack"},
                el("p", {class: "muted"}, "Последний завершённый прогон: ", trialName(trial), ", ", time(trial.createdAt)),
                el("h2", {class: "conclusion"}, summary.title), el("p", {class: "lead"}, summary.text),
                issueList(pairCases(report.runs), key => navigate(href + "?" + new URLSearchParams({issue: key}))),
                el("div", {class: "button-row"},
                    link(attention ? "Разобрать " + plural(attention, "кейс", "кейса", "кейсов") : "Открыть разбор", href, "button primary"),
                    link("Повторить прогон", "/new?from=" + encodeURIComponent(trial.trialId), "button"))),
            ...(diagram.attacks ? [diagram.element] : [])];
        } catch {
            return [];
        }
    }

    function welcome() {
        return [el("div", {class: "stack"},
            el("h2", {class: "conclusion"}, "Прогонов пока нет"),
            el("p", {class: "lead"}, "Прогон отправляет одни и те же запросы в два магазина и показывает, что изменила защита. Если вы здесь впервые, начните с практикума ниже."),
            el("div", {class: "button-row"}, link("Запустить первый прогон", "/new", "button primary"),
                link("Тренировочный разбор", "/learn?run=example", "button")))];
    }
}

function runRow(trial) {
    const share = trial.plannedSteps ? Math.min(1, trial.finishedSteps / trial.plannedSteps) : 0;
    return el("li", {class: "run"},
        el("div", {class: "run-name"}, link(trialName(trial), trialHref(trial.trialId) + (trial.state === "COMPLETED" ? "/report" : "")),
            el("span", {class: "muted"}, time(trial.createdAt), ", seed ", el("code", null, trial.seed))),
        el("ul", {class: "run-families", "aria-label": "Атаки"}, ...trial.families.map(family =>
            el("li", {title: lessonNames.get(family) ?? family}, icon(familyIcons[family]), el("span", {class: "sr-only"}, lessonNames.get(family) ?? family)))),
        el("div", {class: "run-state"}, stateTag(trial.state),
            trial.error ? el("span", {class: "muted"}, trial.error)
                : el("span", {class: "muted numbers"}, share < 1 ? trial.finishedSteps + " из " + trial.plannedSteps
                    : plural(trial.finishedSteps, "запрос", "запроса", "запросов"))),
        link("Повторить", "/new?from=" + encodeURIComponent(trial.trialId), "quiet"));
}
