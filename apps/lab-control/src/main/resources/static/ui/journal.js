import {button, clock, el, field, fullTime, iconButton, link, loader, modeClass, modeNames, modes, modeTag, pagination, placeholder, plural, problem, segmented, select, trialHref, uuid} from "./dom.js";
import {icon} from "./icons.js";
import {fetchRelatedSteps, relatedRequestIds} from "./report-data.js";
import {explainStep, outcomeLabel, statusText, stepAction, stepClass, stepClasses, stepHeight, stepSummary} from "./steps-data.js";
import {withTip} from "./tip.js";

const playDelay = 420;

export function journal({api, notify, signal}, id, query) {
    const requestedMode = query.get("mode");
    const incident = query.get("incident");
    const caseId = query.get("case");
    const relation = incident ? {kind: "incident", id: incident} : caseId ? {kind: "case", id: caseId} : null;
    let selectedMode = modes.includes(requestedMode) ? requestedMode : "";
    const modePicker = segmented("Магазин", [["", "Оба"], ...modes.map(mode => [mode, modeNames[mode]])], selectedMode, value => {
        selectedMode = value;
        offset = 0;
        void load();
    });
    const requestId = el("input", {
        id: "steps-request-id", type: "text", maxlength: "36", autocomplete: "off",
        spellcheck: "false", "aria-describedby": "steps-filter-error",
    });
    const initialRequestId = query.get("requestId") ?? "";
    if (uuid.test(initialRequestId)) requestId.value = initialRequestId;
    const size = select("steps-size", [["100", "100"], ["20", "20"]]);
    const filterError = el("p", {id: "steps-filter-error", class: "field-error", role: "alert"});
    const filters = el("form", {class: "filter-row"}, relation ? null : modePicker.element,
        el("details", {class: "fold", open: Boolean(requestId.value)}, el("summary", null, "Точный поиск"),
            el("div", {class: "filter-row"}, field("Request ID", requestId, filterError),
                el("button", {class: "button", type: "submit"}, "Найти"), field("Шагов на странице", size))));
    const alert = el("div");
    const strip = el("div", {class: "strip", role: "group", "aria-label": "Запросы по порядку"});
    const legend = el("ul", {class: "strip-legend"});
    const summary = el("p", {class: "muted"});
    const player = iconButton("play", "Проиграть", togglePlay);
    const activity = el("div", {class: "strip-box", hidden: true}, el("div", {class: "strip-head"}, player, summary, legend), strip);
    const rows = el("div", {class: "steps-list"}, loader("Загружаем журнал..."));
    const detail = el("aside", {class: "step-detail", "aria-label": "Выбранный запрос"});
    const pages = pagination("Страницы журнала", newOffset => {
        offset = newOffset;
        void load();
    });
    const element = el("section", {"aria-labelledby": "journal-title"},
        el("h2", {id: "journal-title", tabindex: "-1"}, "Журнал запросов"),
        relation ? el("p", {class: "scope"}, relation.kind === "case" ? "Только запросы кейса " : "Только запросы тревоги ",
            el("code", null, relation.id), " ", link("Показать весь журнал", trialHref(id) + "#journal-title")) : null,
        filters, alert, activity, el("div", {class: "steps"}, el("div", null, rows, pages.element), detail));

    let offset = 0;
    let total = 0;
    let limit = 100;
    let selectedRequestId = requestId.value.toLowerCase();
    let relatedIds;
    let allRelated;
    let current;
    let loadedKey = null;
    let queued = false;
    let items = [];
    let picked = null;
    let playing = null;
    pages.update(offset, limit, total);
    signal.addEventListener("abort", stopPlay, {once: true});

    filters.addEventListener("submit", event => {
        event.preventDefault();
        const value = requestId.value.trim();
        const valid = !value || uuid.test(value);
        filterError.textContent = valid ? "" : "Укажите Request ID в формате UUID.";
        requestId.toggleAttribute("aria-invalid", !valid);
        if (!valid) {
            requestId.focus();
            return;
        }
        selectedRequestId = value.toLowerCase();
        offset = 0;
        void load();
    });
    size.addEventListener("change", () => {
        limit = Number(size.value);
        offset = 0;
        void load();
    });
    rows.addEventListener("keydown", walk);
    strip.addEventListener("keydown", walk);

    async function load(passive = false) {
        if (passive && current) {
            queued = true;
            return;
        }
        current?.abort();
        const local = new AbortController();
        current = local;
        const requestSignal = AbortSignal.any([signal, local.signal]);
        if (!passive) {
            stopPlay();
            alert.replaceChildren();
            pages.update(offset, limit, total, true);
        }
        rows.setAttribute("aria-busy", "true");

        try {
            const page = await loadPage(requestSignal);
            if (requestSignal.aborted) return;
            total = page.total;
            const key = JSON.stringify(page.items);
            if (key !== loadedKey) {
                items = page.items;
                loadedKey = key;
                render();
            }
            alert.replaceChildren();
        } catch (error) {
            if (requestSignal.aborted) return;
            if (loadedKey === null) rows.replaceChildren();
            alert.replaceChildren(problem(error, () => load(loadedKey !== null)));
        } finally {
            if (current === local) {
                current = null;
                rows.removeAttribute("aria-busy");
            }
            if (!requestSignal.aborted) pages.update(offset, limit, total);
            if (queued && !signal.aborted) {
                queued = false;
                void load(true);
            }
        }
    }

    async function loadPage(requestSignal) {
        const params = {limit, offset, mode: selectedMode, requestIds: selectedRequestId ? [selectedRequestId] : []};
        if (!relation) return api.steps(id, params, requestSignal);
        if (!selectedMode) throw new Error("В ссылке не указан магазин, поэтому связанные запросы не найти");

        if (!relatedIds) {
            const report = await api.report(id, requestSignal);
            requestSignal.throwIfAborted();
            relatedIds = relatedRequestIds(report, selectedMode, relation);
        }
        params.requestIds = selectedRequestId ? relatedIds.filter(value => value === selectedRequestId) : relatedIds;
        if (!params.requestIds.length) return {items: [], total: 0};
        if (params.requestIds.length <= 100) return api.steps(id, params, requestSignal);

        if (!allRelated) {
            const found = await fetchRelatedSteps(api, id, selectedMode, params.requestIds, requestSignal);
            requestSignal.throwIfAborted();
            allRelated = found;
        }
        return {items: allRelated.slice(params.offset, params.offset + params.limit), total: allRelated.length};
    }

    function render() {
        const focusInRows = rows.contains(document.activeElement);
        const focusInStrip = strip.contains(document.activeElement);
        activity.hidden = !items.length;
        if (!items.length) {
            picked = null;
            detail.replaceChildren();
            rows.replaceChildren(placeholder(offset ? "На этой странице запросов нет."
                : selectedRequestId || relation ? "Под этот фильтр ничего не подошло." : "Запросов пока нет. Они появятся, когда прогон начнёт работу."));
            return;
        }

        const result = stepSummary(items);
        summary.textContent = plural(result.total, "запрос", "запроса", "запросов") + ", в среднем " + result.averageMillis + " мс";
        legend.replaceChildren(...stepClasses.filter(([key]) => result.classes[key]).map(([key, label]) =>
            el("li", null, el("i", {class: "strip-sign " + key}), label, " ", el("span", {class: "numbers"}, result.classes[key]))));
        strip.replaceChildren(...items.map(step => {
            const bar = el("button", {type: "button", class: "strip-bar " + modeClass[step.mode] + " " + stepClass(step),
                "data-step": step.requestId, "aria-label": stepAction(step) + ", " + modeNames[step.mode] + ", " + statusText(step),
                onclick: () => pick(step, true)}, el("i", {style: "height:" + stepHeight(step) + "%"}));
            return withTip(bar, () => [el("strong", null, stepAction(step)), el("span", null, modeNames[step.mode] + ", " + statusText(step)),
                el("span", null, step.durationMillis + " мс")]);
        }));
        rows.replaceChildren(el("table", null, el("caption", {class: "sr-only"}, "Запросы прогона"),
            el("thead", null, el("tr", null, ...["Время", "Запрос", "Ответ", "мс"].map(text => el("th", {scope: "col"}, text)))),
            el("tbody", null, ...items.map(stepRow))));
        const kept = items.find(step => step.requestId === picked?.requestId);
        pick(kept ?? items[0], false);
        if (focusInRows) rows.querySelector('[aria-pressed="true"]')?.focus({preventScroll: true});
        if (focusInStrip) strip.querySelector('[aria-pressed="true"]')?.focus({preventScroll: true});
    }

    function stepRow(step) {
        const row = el("tr", {class: modeClass[step.mode], onclick: () => pick(step, false)},
            el("td", null, el("span", {class: "swatch", title: modeNames[step.mode]}), clock(step.startedAt)),
            el("td", null, el("button", {type: "button", class: "step-name", "data-step": step.requestId}, stepAction(step)),
                el("code", null, step.method + " " + step.route)),
            el("td", null, el("span", {class: "step-answer " + stepClass(step)}, step.status ?? outcomeLabel(step.outcome))),
            el("td", {class: "numbers"}, step.durationMillis));
        return row;
    }

    function pick(step, reveal) {
        picked = step;
        for (const mark of [...strip.children, ...rows.querySelectorAll("[data-step]")]) {
            mark.setAttribute("aria-pressed", String(mark.dataset.step === step.requestId));
            mark.tabIndex = mark.dataset.step === step.requestId ? 0 : -1;
        }
        const bar = strip.querySelector('[aria-pressed="true"]');
        if (bar) strip.scrollLeft = bar.offsetLeft - strip.offsetLeft - strip.clientWidth / 2;
        for (const row of rows.querySelectorAll("tbody tr")) {
            row.classList.toggle("picked", row.querySelector("[data-step]").dataset.step === step.requestId);
        }
        const identifier = el("code", null, step.requestId);
        const copy = button("Скопировать", () => copyId(step.requestId, identifier), "quiet");
        copy.prepend(icon("copy"));
        detail.className = "step-detail " + modeClass[step.mode];
        detail.replaceChildren(modeTag(step.mode), el("h3", null, stepAction(step)),
            el("p", {class: "step-line"}, el("code", null, step.method + " " + step.route)),
            el("p", {class: "step-result"}, el("strong", {class: "numbers"}, step.status ?? "Нет ответа"), " ",
                el("span", null, outcomeLabel(step.outcome))),
            el("p", null, explainStep(step)),
            el("dl", {class: "facts"}, fact("Начало", fullTime(step.startedAt)), fact("Длительность", step.durationMillis + " мс"),
                fact("Код итога", el("code", null, step.outcome)), fact("Прогон", el("code", null, step.runId)), fact("Request ID", identifier)), copy);
        if (reveal) scrollRow(step);
    }

    function scrollRow(step) {
        const row = rows.querySelector('[data-step="' + CSS.escape(step.requestId) + '"]')?.closest("tr");
        if (!row) return;
        const top = row.offsetTop - rows.clientHeight / 2;
        rows.scrollTo({top: Math.max(0, top)});
    }

    function walk(event) {
        const move = {ArrowDown: 1, ArrowRight: 1, ArrowUp: -1, ArrowLeft: -1}[event.key];
        if (!move || !picked) return;
        const next = items[items.findIndex(step => step.requestId === picked.requestId) + move];
        if (!next) return;
        event.preventDefault();
        stopPlay();
        const box = event.currentTarget;
        pick(next, true);
        box.querySelector('[data-step="' + CSS.escape(next.requestId) + '"]')?.focus({preventScroll: box === rows});
    }

    function togglePlay() {
        if (playing) {
            stopPlay();
            return;
        }
        const last = items.findIndex(step => step.requestId === picked?.requestId) === items.length - 1;
        if (last) pick(items[0], true);
        player.replaceChildren(icon("pause"), el("span", null, "Пауза"));
        playing = setInterval(() => {
            const next = items[items.findIndex(step => step.requestId === picked?.requestId) + 1];
            if (next) pick(next, true);
            else stopPlay();
        }, playDelay);
    }

    function stopPlay() {
        clearInterval(playing);
        playing = null;
        player.replaceChildren(icon("play"), el("span", null, "Проиграть"));
    }

    async function copyId(value, identifier) {
        try {
            await navigator.clipboard.writeText(value);
            if (!signal.aborted) notify("Request ID скопирован");
        } catch {
            if (signal.aborted) return;
            const selection = window.getSelection();
            const range = document.createRange();
            range.selectNodeContents(identifier);
            selection?.removeAllRanges();
            selection?.addRange(range);
            notify("Request ID выделен, скопируйте его с клавиатуры");
        }
    }

    return {element, refresh: () => load(true)};
}

function fact(label, value) {
    return el("div", null, el("dt", null, label), el("dd", null, value));
}
