import {badge, button, el, finalStates, link, modes, placeholder, problem, stateBadge, time, trialName} from "./dom.js";
import {journal} from "./journal.js";
import {trialNavigation} from "./trial-navigation.js";

export function showTrial(view, id, query) {
    const {api, root, signal} = view;
    const header = el("header", {class: "trial-header"});
    const progress = el("section", {class: "run-grid", "aria-label": "Прогоны"});
    const warning = el("div");
    const cancellation = el("div");
    const stream = journal(view, id, query);
    const cancel = button("Отменить проверку", cancelTrial, "button danger-button");
    const data = el("div", {hidden: ""}, header, trialNavigation(view, id, "trial"), cancellation, progress, stream.element);

    root.append(el("div", {class: "breadcrumb"}, link("История", "/")), warning, data);
    warning.append(placeholder("Загружаем проверку…", true));
    let trial;
    let refreshTimer;
    let cancelling = false;
    let cancelAtState = null;
    let refreshing = false;
    signal.addEventListener("abort", () => clearTimeout(refreshTimer), {once: true});
    void refresh();

    async function refresh() {
        if (refreshing || signal.aborted) return;
        refreshing = true;
        clearTimeout(refreshTimer);
        try {
            const next = await api.trial(id, signal);
            if (signal.aborted) return;
            const first = !trial;
            const changed = first || JSON.stringify(trial) !== JSON.stringify(next);
            trial = next;
            if (changed) renderTrial();
            if (first && location.hash === "#journal-title") {
                const title = stream.element.querySelector("h2");
                title.focus({preventScroll: true});
                title.scrollIntoView();
            }
            warning.replaceChildren();
            void stream.refresh();
        } catch (error) {
            if (signal.aborted) return;
            if (!warning.firstChild || warning.firstChild.classList.contains("state")) {
                warning.replaceChildren(problem(error, refresh));
            }
            if (trial) void stream.refresh();
        } finally {
            refreshing = false;
            if (!signal.aborted && trial && !finalStates.has(trial.state)) {
                refreshTimer = setTimeout(refresh, 2000);
            }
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
        cancel.textContent = cancelling || cancelAtState ? "Отмена запрошена" : "Отменить проверку";

        header.replaceChildren(
            el("div", {class: "headline-row"}, el("h1", {class: "page-title"}, name), cancel),
            el("div", {class: "trial-meta"}, stateBadge(trial.state), time(trial.createdAt),
                el("span", null, "Seed ", el("code", null, trial.seed)), el("span", null, trial.families.join(", ")),
                el("span", null, "Версия данных ", trial.businessTimeBase ? time(trial.businessTimeBase) : "время создания"),
                link("Повторить", "/new?from=" + encodeURIComponent(id))),
            el("div", {class: "total-progress"}, progressValue(trial, "Общий прогресс"),
                badge(trial.cleanupSafe ? "Очистка подтверждена" : "Очистка не подтверждена",
                    trial.cleanupSafe ? "okay" : "neutral")),
        );
        if (trial.error) header.append(problem(new Error(trial.error)));
        if (restoreFocus && !cancel.hidden && !cancel.disabled) cancel.focus({preventScroll: true});
        progress.replaceChildren(...modes.map(mode => {
            const run = trial.runs?.find(item => item.mode === mode);
            return el("article", {class: "run-panel " + mode.toLowerCase()},
                el("div", {class: "run-title"}, el("h2", null, mode), run ? (ended && run.state === "PENDING" ? badge("Прогон не начат") : stateBadge(run.state)) : null),
                run ? progressValue(run, "Прогресс " + mode) : el("p", {class: "muted"}, "Нет данных о прогрессе режима."));
        }));
    }

    async function cancelTrial() {
        if (!trial || cancel.disabled || cancel.hidden) return;
        const state = trial.state;
        cancelling = true;
        cancel.disabled = true;
        cancel.textContent = "Отмена запрошена";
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
                if (!cancelAtState) cancel.textContent = "Отменить проверку";
            }
        }
    }
}

function progressValue(state, label) {
    const {finishedSteps, plannedSteps} = state;
    return el("div", {class: "progress-value"},
        el("span", {class: "progress-label"}, label),
        el("span", {class: "progress-count numbers"}, finishedSteps,
            el("span", {class: "muted"}, plannedSteps > 0 ? " / " + plannedSteps + " шагов" : " шагов")),
        plannedSteps > 0 ? el("progress", {value: Math.min(finishedSteps, plannedSteps),
            max: plannedSteps, "aria-label": label}) : null);
}
