import {button, el, finalStates, link, loader, modeClass, modes, modeTag, plural, problem, stateTag, time, trialHref, trialName} from "./dom.js";
import {term} from "./glossary.js";
import {journal} from "./journal.js";
import {lessonNames} from "./learning-data.js";
import {trialNavigation} from "./trial-navigation.js";

export function showTrial(view, id, query) {
    const {api, root, signal} = view;
    const header = el("header", {class: "trial-head"});
    const progress = el("section", {class: "progress", "aria-label": "Ход прогона"});
    const warning = el("div", null, loader("Загружаем прогон..."));
    const cancellation = el("div");
    const stream = journal(view, id, query);
    const cancel = button("Остановить прогон", cancelTrial);
    const data = el("div", {class: "stack wide", hidden: true}, header, trialNavigation(view, id, "trial"), cancellation, progress, stream.element);
    root.append(el("p", {class: "crumbs"}, link("Прогоны", "/")), warning, data);

    const lanes = new Map(modes.map(mode => {
        const bar = el("i");
        const count = el("span", {class: "numbers"});
        const state = el("span", {class: "lane-state"});
        return [mode, {bar, count, state, element: el("div", {class: "lane " + modeClass[mode]}, modeTag(mode),
            el("div", {class: "lane-track", "aria-hidden": "true"}, bar), count, state)}];
    }));
    const banner = el("div", {class: "run-banner", role: "status"});
    const facts = el("dl", {class: "facts inline"});
    progress.append(banner, ...[...lanes.values()].map(item => item.element), facts);

    let trial;
    let refreshTimer;
    let cancelling = false;
    let cancelAtState = null;
    let refreshing = false;
    signal.addEventListener("abort", () => clearTimeout(refreshTimer), {once: true});
    return refresh();

    async function refresh() {
        if (refreshing || signal.aborted) return;
        refreshing = true;
        clearTimeout(refreshTimer);
        try {
            const first = !trial;
            const [next] = await Promise.all([api.trial(id, signal), first ? stream.refresh() : null]);
            if (signal.aborted) return;
            const changed = first || JSON.stringify(trial) !== JSON.stringify(next);
            trial = next;
            if (changed) renderTrial();
            if (first && location.hash === "#journal-title") {
                void view.shown.then(() => {
                    const title = stream.element.querySelector("h2");
                    title.focus({preventScroll: true});
                    title.scrollIntoView();
                });
            }
            warning.replaceChildren();
            if (!first) void stream.refresh();
        } catch (error) {
            if (signal.aborted) return;
            if (!warning.querySelector(".problem")) warning.replaceChildren(problem(error, refresh));
            if (trial) void stream.refresh();
        } finally {
            refreshing = false;
            if (!signal.aborted && trial && !finalStates.has(trial.state)) refreshTimer = setTimeout(refresh, 2000);
        }
    }

    function renderTrial() {
        data.hidden = false;
        const name = trialName(trial);
        const ended = finalStates.has(trial.state);
        const restoreFocus = cancel === document.activeElement;
        document.title = name + " | API Security Lab";
        if (cancelAtState !== trial.state) cancelAtState = null;
        cancel.hidden = ended;
        cancel.disabled = cancelling || cancelAtState !== null;
        cancel.textContent = cancel.disabled ? "Останавливаем..." : "Остановить прогон";

        header.replaceChildren(el("h1", null, name),
            el("div", {class: "button-row"}, stateTag(trial.state), cancel,
                link("Повторить", "/new?from=" + encodeURIComponent(id), "button")));
        if (restoreFocus && !cancel.hidden && !cancel.disabled) cancel.focus({preventScroll: true});

        const message = narration(trial);
        if (banner.dataset.message !== message) {
            banner.dataset.message = message;
            banner.replaceChildren(el("p", null, message),
                ended ? link("Разобрать результаты", trialHref(id) + "/report", "button primary") : "");
        }
        for (const [mode, lane] of lanes) {
            const run = trial.runs?.find(item => item.mode === mode);
            const planned = run?.plannedSteps ?? 0;
            const finished = run?.finishedSteps ?? 0;
            lane.bar.style.transform = "scaleX(" + (planned ? Math.min(1, finished / planned) : 0) + ")";
            lane.count.textContent = run ? finished + (planned ? " из " + planned : "") : "";
            lane.state.replaceChildren(!run ? "Нет данных" : ended && run.state === "PENDING" ? "Не начинался" : stateTag(run.state));
        }
        facts.replaceChildren(
            fact("Запросов", trial.finishedSteps + (trial.plannedSteps ? " из " + trial.plannedSteps : "")),
            fact(term("seed"), el("code", null, trial.seed)),
            fact(term("base"), trial.businessTimeBase ? time(trial.businessTimeBase) : "время запуска"),
            fact("Запущен", time(trial.createdAt)),
            fact(term("cleanup"), trial.cleanupSafe ? "подтверждена" : ended ? "не подтверждена" : "после прогона"),
            fact("Атаки", trial.families.map(key => lessonNames.get(key) ?? key).join(", ")));
    }

    async function cancelTrial() {
        if (!trial || cancel.disabled || cancel.hidden) return;
        const state = trial.state;
        cancelling = true;
        cancel.disabled = true;
        cancel.textContent = "Останавливаем...";
        cancellation.replaceChildren();
        try {
            await api.cancel(id, signal);
            if (signal.aborted) return;
            if (trial.state === state) cancelAtState = state;
        } catch (error) {
            if (signal.aborted) return;
            cancellation.replaceChildren(problem(error));
        } finally {
            cancelling = false;
            if (!signal.aborted) {
                cancel.disabled = cancelAtState !== null;
                if (!cancelAtState) cancel.textContent = "Остановить прогон";
            }
        }
    }
}

export function narration(trial) {
    const active = trial.runs?.find(run => !finalStates.has(run.state) && run.state !== "PENDING");
    const place = active?.mode === "PROTECTED" ? "магазин с защитой" : "магазин без защиты";
    if (trial.error) return trial.error;
    if (trial.state === "PREPARING") return "Готовим данные: покупателей, заказы и купоны.";
    if (trial.state === "RUNNING") return "Проверяем " + place + ". Те же запросы получат оба магазина.";
    if (trial.state === "FINALIZING") return "Ждём последние журналы и вывод Detector.";
    if (trial.state === "COMPLETED") return "Готово: " + plural(trial.finishedSteps, "запрос", "запроса", "запросов") + " в двух магазинах.";
    if (trial.state === "CANCELLED") return "Прогон остановлен. Сохранено то, что успело выполниться.";
    if (trial.state === "FAILED") return "Прогон не выполнен.";
    return "Прогон закончился, но части данных не хватает для вывода.";
}

function fact(label, value) {
    return el("div", null, el("dt", null, label), el("dd", null, value));
}
